package app.fynlo.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.Account
import app.fynlo.data.model.AuditEvent
import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment
import app.fynlo.data.model.Investment
import app.fynlo.data.model.Payment
import app.fynlo.data.model.Transaction
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import app.fynlo.logic.InterestEngine
import app.fynlo.logic.InterestPolicy
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MoneyActionIdempotencyDataIntegrityTest {

    private lateinit var db: FynloDatabase
    private lateinit var repository: FinanceRepository

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        runCatching { FirebaseApp.getInstance() }
            .getOrElse { FirebaseApp.initializeApp(ctx) }
        db = Room.inMemoryDatabaseBuilder(ctx, FynloDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = FinanceRepository(
            dao = db.dao(),
            db = db,
            firestore = FirestoreRepository(""),
            syncManager = SyncManager("", db.dao()),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test fun `linking a guest with only a budget still requires a local records prompt`() = runBlocking {
        db.dao().insertBudget(app.fynlo.data.model.Budget("Food", 150.0))
        assertTrue(db.dao().localLedgerSummary().hasUserData)
    }

    private val cash = Account("cash", "Cash", "Cash", 1000.0)
    private val fund = Investment("fund", "Fund", "Equity", invested = 100.0, currentVal = 120.0, date = "2025-01-01")
    private val loan = Borrower("loan", "Borrower", amount = 1000.0, rate = 12.0, date = "2025-01-01")

    @Test fun `stale or unreadable conflict cannot overwrite a newer balance or be marked solved`() = runBlocking {
        val original = cash.copy(updatedAt = 100)
        val incoming = original.copy(updatedAt = 200, balance = 950.0)
        val issue = app.fynlo.data.model.SyncConflict("id", "accounts", cash.id, "Changed",
            Json.encodeToString(original), Json.encodeToString(incoming))
        db.dao().insertAccount(cash.copy(updatedAt = 300))
        db.dao().insertSyncConflict(issue)
        assertTrue(runCatching { repository.resolveSyncConflict("id", "KeepCloud") }.isFailure)
        assertEquals("Open", db.dao().getSyncConflictById("id")!!.resolution)
        assertEquals(1000.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        db.dao().insertAccount(incoming)
        db.dao().insertSyncConflict(issue.copy(localJson = "{"))
        assertTrue(runCatching { repository.resolveSyncConflict("id", "KeepPhone") }.isFailure)
        assertEquals("Open", db.dao().getSyncConflictById("id")!!.resolution)
        db.dao().insertSyncConflict(issue)
        repository.resolveSyncConflict("id", "KeepPhone")
        assertEquals(1000.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        assertEquals("Kept phone copy", db.dao().getSyncConflictById("id")!!.resolution)
    }

    @Test fun `balance repair respects project and account ids before historical names`() = runBlocking {
        val dao = db.dao()
        dao.insertAccount(cash)
        dao.insertAccount(cash.copy(id = "other", projectId = "work"))
        dao.insertAccount(cash.copy(id = "renamed", name = "Bank"))
        dao.insertAuditEvent(AuditEvent("a", 1, "CREATE", "account", "cash", "Cash", amountDelta = 1000.0, accountName = "Cash"))
        dao.insertAuditEvent(AuditEvent("b", 2, "CREATE", "account", "renamed", "Cash", amountDelta = 1000.0, accountName = "Cash"))
        dao.insertTransaction(Transaction("t", fund.date, "Expense", 80.0, fromAcct = "Cash", fromAcctId = "renamed", category = "Food"))
        dao.insertTransaction(Transaction("w", fund.date, "Expense", 20.0, fromAcct = "Cash", category = "Food", projectId = "work"))
        assertEquals(1, repository.repairAccountBalanceDriftFromLedger())
        assertEquals(920.0, dao.getAccountById("renamed")!!.balance, 0.001)
        assertEquals(1000.0, dao.getAccountById("cash")!!.balance, 0.001)
        assertEquals(1000.0, dao.getAccountById("other")!!.balance, 0.001)
        assertEquals(0, repository.repairAccountBalanceDriftFromLedger())
    }

    @Test fun `unlinked same-name investment entry cannot refund another purchase`() = runBlocking {
        db.dao().insertAccount(cash)
        db.dao().insertInvestment(fund)
        val entry = Transaction("legacy", fund.date, "Expense", 100.0, fromAcct = "Cash", category = "Investment", desc = "Invested in Fund")
        db.dao().insertTransaction(entry)
        repository.deleteInvestmentAndReverseAccount(fund)
        assertEquals(cash, db.dao().getAccountById("cash"))
        assertEquals(entry, db.dao().getTransactionById("legacy"))
    }

    @Test fun `combined delete refuses used debt and undo clears all deletion markers`() = runBlocking {
        val debt = Debt("d", "Lender", amount = 100.0, rate = 12.0, date = fund.date)
        val holding = fund.copy(sourceType = "new_loan", linkedDebtId = "d")
        val dao = db.dao()
        dao.insertInvestment(holding)
        dao.insertDebt(debt.copy(paid = 1.0))
        assertTrue(runCatching { repository.deleteInvestmentAndLinkedLoan(holding) }.isFailure)
        assertEquals(holding, dao.getInvestmentById(fund.id))
        dao.insertDebt(debt)
        dao.insertInvestment(holding.copy(id = "another", sourceType = "existing_debt"))
        assertTrue(runCatching { repository.deleteInvestmentAndLinkedLoan(holding) }.isFailure)
        dao.deleteInvestment(holding.copy(id = "another"))
        val entry = Transaction("linked", fund.date, "Info", 100.0, category = "Investment", ref = fund.id)
        dao.insertTransaction(entry)
        repository.deleteInvestmentAndLinkedLoan(holding)
        assertTrue(dao.isRemoteDocDeleted("debts", "d"))
        assertTrue(repository.undoLastMoneyAction())
        assertEquals(false, dao.isRemoteDocDeleted("debts", "d"))
        assertEquals(false, dao.isRemoteDocDeleted("investments", fund.id))
        assertEquals(false, dao.isRemoteDocDeleted("transactions", entry.id))
        assertEquals(100.0, dao.getDebtById("d")!!.amount, 0.001)
    }

    @Test fun `two withdrawals use remaining cost and stale requests cannot create cash`() = runBlocking {
        db.dao().insertAccount(cash)
        db.dao().insertInvestment(fund)
        assertTrue(runCatching { repository.withdrawFromInvestment(fund, 121.0, "Cash") }.isFailure)
        assertTrue(runCatching { repository.withdrawFromInvestment(fund, 12.0, "missing") }.isFailure)
        assertEquals(10.0, repository.withdrawFromInvestment(fund, 60.0, "Cash"), 0.001)
        assertTrue(runCatching { repository.withdrawFromInvestment(fund, 60.0, "Cash") }.isFailure)
        val next = db.dao().getInvestmentById(fund.id)!!
        assertEquals(10.0, repository.withdrawFromInvestment(next, 60.0, "Cash"), 0.001)
        val result = db.dao().getInvestmentById(fund.id)!!
        assertEquals(20.0, result.realized, 0.001)
        assertEquals(20.0, result.totalGain, 0.001)
        assertEquals(1120.0, db.dao().getAccountById(cash.id)!!.balance, 0.001)
        assertEquals(2, db.dao().getAllTransactionsList().size)
    }

    @Test fun `old valuation and older backup entries cannot replace a newer investment value`() = runBlocking {
        db.dao().insertInvestment(fund)
        repository.addValuation(app.fynlo.data.model.InvestmentValuation("new", "fund", "2025-02-02", 180.0))
        repository.addValuation(app.fynlo.data.model.InvestmentValuation("old", "fund", "2025-01-05", 110.0))
        assertEquals(180.0, db.dao().getInvestmentById("fund")!!.currentVal, 0.001)
        assertEquals(2, db.dao().getAllValuationsOnce().size)
    }

    @Test fun `backup replaces schedules and preserves valuations and audit events`() = runBlocking {
        db.dao().insertInvestment(fund)
        val value = app.fynlo.data.model.InvestmentValuation("value", "fund", "2025-02-02", 120.0, updatedAt = 17)
        db.dao().insertValuation(value)
        val event = AuditEvent("a", 17, "CREATE", "investment", "fund", "Test")
        db.dao().insertAuditEvent(event)
        val json = repository.getAllDataAsJson()
        db.dao().deleteAllAuditEvents()
        db.dao().deleteAllValuations()
        db.dao().insertRecurringTransaction(app.fynlo.data.model.RecurringTransaction(id = "stale"))
        repository.restoreDataFromJson(json)
        assertEquals(listOf(value), db.dao().getAllValuationsOnce())
        assertTrue(event in db.dao().getAllAuditEventsOnce())
        assertTrue(db.dao().getAllRecurringTransactionsOnce().isEmpty())
        assertTrue(runCatching { repository.restoreDataFromJson("{}") }.isFailure)
        assertEquals(fund, db.dao().getInvestmentById("fund"))
    }

    @Test fun `cloud summary includes investments receivables and debts`() = runBlocking {
        db.dao().insertAccount(cash)
        db.dao().insertInvestment(fund)
        db.dao().insertBorrower(loan.copy(rate = 0.0))
        db.dao().insertDebt(Debt("d", "Debt", amount = 50.0, rate = 0.0, date = "2025-01-01"))
        assertEquals(2070.0, db.dao().dailyBackupSummary("2025-01-02")!!["netWorth"])
    }

    @Test fun `deleting and restoring a debt reverses interest exactly once`() = runBlocking {
        db.dao().insertAccount(cash)
        val debt = Debt("d", "Debt", amount = 100.0, rate = 12.0, date = "2025-01-01")
        repository.insertDebtWithDestination(debt, cash.name)
        repository.insertDebtPaymentWithSource(DebtPayment("p", "d", "Debt", "2025-02-01", "Interest Only", 1.0, interest = 1.0), cash.name)
        assertEquals(1099.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        repository.deleteDebt(debt)
        assertEquals(1000.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        assertTrue(repository.undoLastMoneyAction())
        assertEquals(1099.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        assertTrue(!db.dao().isRemoteDocDeleted("debts", "d"))
        assertTrue(!db.dao().isRemoteDocDeleted("debt_payments", "p"))
    }

    @Test fun `same date equal receipts are never deleted by guesswork`() = runBlocking {
        db.dao().insertAccount(cash)
        db.dao().insertBorrower(loan)
        repeat(2) {
            repository.insertPaymentWithDest(Payment("p$it", "loan", loan.name, "2025-02-01", "Interest Only", 5.0, interest = 5.0), "Cash")
        }
        // Legacy receipts have no payment ID. Even identical dates and amounts cannot identify them.
        db.dao().getAllTransactionsList().forEachIndexed { index, txn ->
            db.dao().deleteTransaction(txn)
            db.dao().insertTransaction(txn.copy(id = "legacy-$index"))
        }
        val receipt = db.dao().getAllTransactionsList().first()
        assertTrue(runCatching { repository.deleteTransaction(receipt) }.isFailure)
        assertEquals(2, db.dao().getPaymentsForLoanOnce("loan").size)
        assertEquals(1010.0, db.dao().getAccountById("cash")!!.balance, 0.001)
    }

    @Test fun `payments stay within their ledger and cannot go to nonexistent parents`() = runBlocking {
        db.dao().insertAccount(cash)
        db.dao().insertAccount(cash.copy(id = "business", projectId = "other"))
        db.dao().insertBorrower(loan)
        val payment = Payment("p", "loan", loan.name, "2025-02-01", "Interest Only", 5.0, interest = 5.0)
        assertTrue(runCatching { repository.insertPaymentWithDest(payment.copy(loanId = "gone"), "Cash") }.isFailure)
        repository.insertPaymentWithDest(payment, "Cash")
        assertEquals("cash", db.dao().getAllTransactionsList().single().toAcctId)
        assertEquals(1000.0, db.dao().getAccountById("business")!!.balance, 0.001)
        assertEquals(1005.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        assertTrue(db.dao().getAccountById("cash")!!.updatedAt > 0)
    }

    @Test fun `transfer with a missing or identical destination has no effect`() = runBlocking {
        db.dao().insertAccount(cash)
        for (to in listOf("Cash", "unknown")) {
            val transfer = Transaction("t", "2025-01-01", "Transfer", 50.0, "Cash", to, category = "Transfer")
            assertTrue(runCatching { repository.insertTransaction(transfer) }.isFailure)
        }
        assertEquals(1000.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        assertTrue(db.dao().getAllTransactionsList().isEmpty())
    }

    @Test fun `stale transaction edit and balance correction are refused`() = runBlocking {
        db.dao().insertAccount(cash)
        val expense = Transaction("e", "2025-01-01", "Expense", 50.0, "Cash", category = "Food")
        repository.insertTransaction(expense)
        val old = db.dao().getTransactionById("e")!!
        repository.editTransaction(old, old.copy(amount = 70.0))
        assertTrue(runCatching { repository.editTransaction(old, old.copy(amount = 80.0)) }.isFailure)
        assertTrue(runCatching { repository.quickEditBalance("Cash", 1000.0, 950.0, "cash") }.isFailure)
        assertEquals(930.0, db.dao().getAccountById("cash")!!.balance, 0.001)
    }

    @Test fun `recurring retry and zero amount prompt do not double post`() = runBlocking {
        db.dao().insertAccount(cash)
        val schedule = app.fynlo.data.model.RecurringTransaction(id = "s", name = "Rent", fromAcct = "Cash", amount = 10.0)
        db.dao().insertRecurringTransaction(schedule)
        assertTrue(repository.postScheduledEntry(schedule, "2025-01-01"))
        assertTrue(!repository.postScheduledEntry(schedule, "2025-01-01"))
        assertTrue(!repository.postScheduledEntry(db.dao().recurringById("s")!!, "2025-01-01"))
        val zero = schedule.copy(id = "zero", amount = 0.0)
        db.dao().insertRecurringTransaction(zero)
        assertTrue(!repository.postScheduledEntry(zero, "2025-01-01"))
        assertEquals(990.0, db.dao().getAccountById("cash")!!.balance, 0.001)
        assertEquals(1, db.dao().getAllTransactionsList().size)
    }

    @Test fun `duplicate write off creates one journal and no cash movement`() = runBlocking {
        db.dao().insertAccount(cash)
        db.dao().insertBorrower(loan)
        repeat(2) { repository.writeOffBorrower(loan) }
        assertEquals(1, db.dao().getTransactionsByRef("loan").size)
        assertEquals(1000.0, db.dao().getAccountById("cash")!!.balance, 0.001)
    }

    @Test
    fun `deleting the same expense transaction twice reverses account balance only once`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 900.0))
        val transaction = Transaction(
            id = "txn-1",
            date = "2026-06-15",
            type = "Expense",
            amount = 100.0,
            fromAcct = "Personal Cash",
            fromAcctId = "acc-1",
            category = "Food",
            desc = "Lunch",
        )
        db.dao().insertTransaction(transaction)

        repository.deleteTransaction(transaction)
        repository.deleteTransaction(transaction)

        assertEquals(1000.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertNull(db.dao().getTransactionById("txn-1"))
    }

    @Test
    fun `funding investment from account deducts selected account by id`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        val investment = Investment(
            id = "inv-1",
            name = "Test Fund",
            type = "Mutual Funds",
            invested = 100.0,
            currentVal = 100.0,
            date = "2026-06-15",
        )

        repository.insertInvestmentFundedByAccount(
            investment = investment,
            accountName = "Personal Cash",
            projectId = "personal",
            accountId = "acc-1",
        )

        val fundingTransaction = db.dao().getTransactionsByRef("inv-1").single()
        assertEquals(900.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals("acc-1", fundingTransaction.fromAcctId)
    }

    @Test
    fun `loan deposit is consumed once and partial funding preserves net worth through edits and repair`() = runBlocking {
        val dao = db.dao()
        dao.insertAccount(Account(id = "cash", name = "Bank", type = "Bank", balance = 100.0))
        val debt = Debt(id = "loan", name = "Lender", amount = 500.0, rate = 0.0, date = "2026-01-01")
        val holding = Investment(id = "site", name = "Site", type = "Business",
            invested = 300.0, currentVal = 300.0, date = debt.date)
        repository.insertDebtWithDestination(debt, "Bank")
        suspend fun verify(cash: Double) {
            val totals = app.fynlo.logic.NetWorthTotals.calculate(dao.getAllAccountsList(),
                dao.getSnapshotInvestments(), emptyList(), dao.getSnapshotDebts(),
                emptyList(), emptyList(), debt.date)
            assertEquals(cash, totals.totalCash, 0.001)
            assertEquals(100.0, totals.netWorth, 0.001)
            assertEquals(500.0, totals.totalDebtPrincipal, 0.001)
        }
        verify(600.0)
        repeat(2) { repository.insertInvestmentFundedByExistingDebt(holding, debt) }
        verify(300.0)
        val posting = dao.getTransactionsByRef(holding.id).single()
        assertEquals("cash", posting.fromAcctId)
        assertEquals("Expense", posting.type)
        assertEquals("Investment", posting.category)
        assertEquals(0, repository.repairDebtFundedInvestmentJournalTraceRefs())
        val report = app.fynlo.logic.LedgerAccountability.inspect(
            dao.getAllAccountsList(), dao.getAllTransactionsList(), emptyList(), dao.getSnapshotDebts(),
            dao.getSnapshotInvestments(), emptyList(), emptyList(), SyncStatus.Synced)
        assertTrue(report.issues.none { it.recordId == holding.id })
        val edited = holding.copy(invested = 400.0, currentVal = 400.0)
        repeat(2) { repository.updateInvestmentFundedByExistingDebt(edited, debt) }
        verify(200.0)
        assertEquals(posting.id, dao.getTransactionsByRef(holding.id).single().id)
        val second = holding.copy(id = "second")
        assertTrue(runCatching { repository.insertInvestmentFundedByExistingDebt(second, debt) }.isFailure)
        assertNull(dao.getInvestmentById(second.id))
        verify(200.0)
        repository.insertInvestmentFundedByExistingDebt(second.copy(invested = 100.0, currentVal = 100.0), debt)
        verify(100.0)
        assertTrue(repository.undoLastMoneyAction())
        verify(200.0)
        repository.deleteInvestmentAndReverseAccount(dao.getInvestmentById(holding.id)!!)
        verify(600.0)
    }

    @Test
    fun `editing a legacy journal with a loan receipt does not retroactively debit cash`() = runBlocking {
        val dao = db.dao()
        dao.insertAccount(Account(id = "cash", name = "Bank", type = "Bank", balance = 0.0))
        val debt = Debt(id = "loan", name = "Lender", amount = 500.0, rate = 0.0, date = "2026-01-01")
        repository.insertDebtWithDestination(debt, "Bank")
        val holding = Investment(id = "site", name = "Site", type = "Business",
            invested = 500.0, currentVal = 500.0, date = debt.date,
            sourceType = "existing_debt", linkedDebtId = debt.id, fundingSource = debt.name)
        dao.insertInvestment(holding)
        dao.insertTransaction(Transaction(id = "history", date = debt.date, type = "Info",
            amount = 500.0, category = "Investment", ref = holding.id, tags = "journal_only"))
        repository.updateInvestmentFundedByExistingDebt(holding.copy(notes = "Reviewed"), debt)
        assertEquals(500.0, dao.getAccountById("cash")!!.balance, 0.001)
        assertEquals("Info", dao.getTransactionsByRef(holding.id).single().type)
    }

    @Test
    fun `funding investment from existing debt creates journal trace without moving accounts`() = runBlocking {
        db.dao().insertAccount(Account(id = "business", name = "Business Investment", type = "Bank", balance = 1725000.0))
        db.dao().insertAccount(Account(id = "family", name = "Family Cash", type = "Cash", balance = 2990000.0))
        val debt = Debt(
            id = "debt-1",
            name = "Sudhakar Sabbella",
            amount = 200000.0,
            rate = 0.0,
            date = "2025-11-15",
        )
        val investment = Investment(
            id = "inv-1",
            name = "BBS",
            type = "Business",
            invested = 200000.0,
            currentVal = 200000.0,
            date = "2025-10-30",
        )
        db.dao().insertDebt(debt)

        repository.insertInvestmentFundedByExistingDebt(investment, debt)

        val trace = db.dao().getTransactionsByRef("inv-1").single()
        assertEquals("Info", trace.type)
        assertEquals("journal_only", trace.tags)
        assertEquals("", trace.fromAcct)
        assertEquals("", trace.toAcct)
        assertEquals(1725000.0, db.dao().getAccountById("business")!!.balance, 0.0001)
        assertEquals(2990000.0, db.dao().getAccountById("family")!!.balance, 0.0001)
    }

    @Test
    fun `legacy debt funded investment transfer is neutralized once`() = runBlocking {
        db.dao().insertAccount(Account(id = "business", name = "Business Investment", type = "Bank", balance = 1725000.0))
        db.dao().insertAccount(Account(id = "family", name = "Family Cash", type = "Cash", balance = 2990000.0))
        val debt = Debt(
            id = "debt-1",
            name = "Sudhakar Sabbella",
            amount = 200000.0,
            rate = 0.0,
            date = "2025-11-15",
        )
        val investment = Investment(
            id = "inv-1",
            name = "BBS",
            type = "Business",
            invested = 200000.0,
            currentVal = 200000.0,
            date = "2025-10-30",
            fundingSource = debt.name,
            sourceType = "existing_debt",
            linkedDebtId = debt.id,
        )
        db.dao().insertDebt(debt)
        db.dao().insertInvestment(investment)
        db.dao().insertTransaction(
            Transaction(
                id = "bad-trace",
                date = "2025-10-30",
                type = "Transfer",
                amount = 200000.0,
                fromAcct = "Business Investment",
                fromAcctId = "business",
                toAcct = "Family Cash",
                toAcctId = "family",
                category = "Investment",
                desc = "Invested in BBS using Sudhakar Sabbella loan funds",
            )
        )

        assertEquals(1, repository.repairDebtFundedInvestmentTransferTraces())
        assertEquals(0, repository.repairDebtFundedInvestmentTransferTraces())

        val repaired = db.dao().getTransactionById("bad-trace")!!
        assertEquals("Info", repaired.type)
        assertEquals("inv-1", repaired.ref)
        assertEquals("journal_only", repaired.tags)
        assertEquals("", repaired.fromAcct)
        assertEquals("", repaired.toAcct)
        assertEquals(1925000.0, db.dao().getAccountById("business")!!.balance, 0.0001)
        assertEquals(2790000.0, db.dao().getAccountById("family")!!.balance, 0.0001)
    }

    @Test
    fun `debt funded investment journal traces are relinked to matching investment amounts`() = runBlocking {
        val debt = Debt(
            id = "debt-kalyani",
            name = "Kalyani Ammamma",
            amount = 325000.0,
            rate = 0.0,
            date = "2025-06-06",
        )
        val largeBza = Investment(
            id = "inv-bza-250",
            name = "BZA",
            type = "Business",
            invested = 250000.0,
            currentVal = 250000.0,
            date = "2025-06-06",
            fundingSource = debt.name,
            sourceType = "existing_debt",
            linkedDebtId = debt.id,
        )
        val smallBza = largeBza.copy(
            id = "inv-bza-75",
            invested = 75000.0,
            currentVal = 75000.0,
            date = "2025-07-11",
        )
        db.dao().insertDebt(debt)
        db.dao().insertInvestment(largeBza)
        db.dao().insertInvestment(smallBza)
        db.dao().insertTransaction(
            Transaction(
                id = "trace-250",
                date = "2025-06-06",
                type = "Info",
                amount = 250000.0,
                category = "Investment",
                desc = "Invested in BZA using Kalyani Ammamma loan funds",
                ref = "inv-bza-250",
                tags = "journal_only",
            )
        )
        db.dao().insertTransaction(
            Transaction(
                id = "trace-75-wrong-ref",
                date = "2025-07-11",
                type = "Info",
                amount = 75000.0,
                category = "Investment",
                desc = "Invested in BZA using Kalyani Ammamma loan funds",
                ref = "inv-bza-250",
                tags = "journal_only",
            )
        )

        assertEquals(1, repository.repairDebtFundedInvestmentJournalTraceRefs())
        assertEquals(0, repository.repairDebtFundedInvestmentJournalTraceRefs())

        val largeTraces = db.dao().getTransactionsByRef("inv-bza-250")
            .filter { it.category == "Investment" }
        val smallTraces = db.dao().getTransactionsByRef("inv-bza-75")
            .filter { it.category == "Investment" }
        assertEquals(1, largeTraces.size)
        assertEquals(250000.0, largeTraces.single().amount, 0.0001)
        assertEquals(1, smallTraces.size)
        assertEquals("trace-75-wrong-ref", smallTraces.single().id)
        assertEquals(75000.0, smallTraces.single().amount, 0.0001)
    }

    @Test
    fun `waiving borrower interest reduces receivable without moving cash or paid totals`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 10000.0))
        val borrower = Borrower(
            id = "loan-waive",
            name = "Grace Borrower",
            amount = 36500.0,
            rate = 10.0,
            date = "2025-06-29",
            due = "2026-06-29",
            intType = "Simple Interest",
            sourceAccount = "Personal Cash",
        )
        db.dao().insertBorrower(borrower)

        repository.waiveBorrowerInterest(borrower, 500.0, "Five day grace")

        val updated = db.dao().getBorrowerById("loan-waive")!!
        assertEquals(500.0, updated.interestWaived, 0.0001)
        assertEquals(0.0, updated.paid, 0.0001)
        assertEquals(0.0, updated.paidInterest, 0.0001)
        assertEquals(10000.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getAllAuditEventsOnce().count { it.action == "WAIVE_INTEREST" && it.entityId == "loan-waive" })
    }

    @Test
    fun `waiving debt interest reduces liability without creating payment rows`() = runBlocking {
        val debt = Debt(
            id = "debt-waive",
            name = "Grace Creditor",
            amount = 36500.0,
            rate = 10.0,
            date = "2025-06-29",
            due = "2026-06-29",
            intType = "Simple Interest",
        )
        db.dao().insertDebt(debt)

        repository.waiveDebtInterest(debt, 700.0, "Creditor grace")

        val updated = db.dao().getDebtById("debt-waive")!!
        assertEquals(700.0, updated.interestWaived, 0.0001)
        assertEquals(0.0, updated.paid, 0.0001)
        assertEquals(0, db.dao().getDebtPaymentsForDebtOnce("debt-waive").size)
        assertEquals(1, db.dao().getAllAuditEventsOnce().count { it.action == "WAIVE_INTEREST" && it.entityId == "debt-waive" })
    }

    @Test
    fun `retrying same expense transaction does not debit account twice`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        val transaction = Transaction(
            id = "txn-1",
            date = "2026-06-15",
            type = "Expense",
            amount = 100.0,
            fromAcct = "Personal Cash",
            fromAcctId = "acc-1",
            category = "Food",
            desc = "Lunch",
        )

        repeat(2) { repository.insertTransaction(transaction) }

        assertEquals(900.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(transaction.id, db.dao().getTransactionById("txn-1")!!.id)
    }

    @Test
    fun `account transfer debits source credits destination and preserves total cash`() = runBlocking {
        db.dao().insertAccount(Account(id = "cash", name = "Personal Cash", type = "Cash", balance = 1000.0))
        db.dao().insertAccount(Account(id = "bank", name = "HDFC Bank", type = "Bank", balance = 500.0))
        val transfer = Transaction(
            id = "transfer-1",
            date = "2026-06-15",
            type = "Transfer",
            amount = 250.0,
            fromAcct = "Personal Cash",
            fromAcctId = "cash",
            toAcct = "HDFC Bank",
            toAcctId = "bank",
            category = "Transfer",
            desc = "Move cash to bank",
        )

        repository.insertTransaction(transfer)

        val cash = db.dao().getAccountById("cash")!!
        val bank = db.dao().getAccountById("bank")!!
        val saved = db.dao().getTransactionById("transfer-1")!!
        assertEquals(750.0, cash.balance, 0.0001)
        assertEquals(750.0, bank.balance, 0.0001)
        assertEquals(1500.0, cash.balance + bank.balance, 0.0001)
        assertEquals(Categories.ACCOUNT_TRANSFER, saved.category)
    }

    @Test
    fun `retrying same borrower disbursal does not debit source account twice`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        val borrower = Borrower(
            id = "loan-1",
            name = "Ravi",
            amount = 100.0,
            rate = 0.0,
            date = "2026-06-15",
        )

        repeat(2) { repository.insertBorrowerWithSource(borrower, "Personal Cash", "personal") }

        assertEquals(900.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getTransactionsByRef("loan-1").count { it.category == "Lending" })
    }

    @Test
    fun `retrying same debt received does not credit destination account twice`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        val debt = Debt(
            id = "debt-1",
            name = "Lender",
            amount = 100.0,
            rate = 0.0,
            date = "2026-06-15",
        )

        repeat(2) { repository.insertDebtWithDestination(debt, "Personal Cash", "personal") }

        assertEquals(1100.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getTransactionsByRef("debt-1").count { it.category == "Debt Received" })
    }

    @Test
    fun `editing debt amount applies only principal delta to original destination account`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Business Investment", type = "Bank", balance = 1000.0))
        val debt = Debt(
            id = "debt-1",
            name = "Lender",
            amount = 100.0,
            rate = 0.0,
            date = "2026-06-15",
        )

        repository.insertDebtWithDestination(debt, "Business Investment", "personal")
        repository.updateDebt(debt.copy(amount = 675.0))

        val fundingTransaction = db.dao().getTransactionsByRef("debt-1")
            .single { it.category == "Debt Received" }
        assertEquals(1675.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(675.0, fundingTransaction.amount, 0.0001)
        assertEquals("acc-1", fundingTransaction.toAcctId)
    }

    @Test
    fun `repairing debt receipt mismatch applies only missing principal delta once`() = runBlocking {
        db.dao().insertAccount(Account(id = "business", name = "Business Investment", type = "Cash", balance = 100000.0))
        db.dao().insertDebt(
            Debt(
                id = "debt-kalyani",
                name = "Kalyani Mohamad towards KK",
                amount = 675000.0,
                rate = 0.0,
                date = "2025-10-01",
            )
        )
        db.dao().insertTransaction(
            Transaction(
                id = "receipt-kalyani",
                date = "2025-10-01",
                type = "Income",
                amount = 100000.0,
                toAcct = "Business Investment",
                toAcctId = "business",
                category = "Debt Received",
                desc = "Debt received from Kalyani Mohamad towards KK",
                ref = "debt-kalyani",
            )
        )

        assertEquals(1, repository.repairDebtReceiptAmountMismatches())
        assertEquals(0, repository.repairDebtReceiptAmountMismatches())

        val repairedReceipt = db.dao().getTransactionById("receipt-kalyani")!!
        assertEquals(675000.0, repairedReceipt.amount, 0.0001)
        assertEquals(675000.0, db.dao().getAccountById("business")!!.balance, 0.0001)
    }

    @Test
    fun `repairing stored account drift restores balance from opening audit and ledger`() = runBlocking {
        db.dao().insertAccount(Account(id = "family", name = "Family Cash", type = "Cash", balance = 2990000.0))
        db.dao().insertAuditEvent(
            AuditEvent(
                id = "audit-family-create",
                timestamp = 1L,
                action = "CREATE",
                entityType = "account",
                entityId = "family",
                title = "Account created: Family Cash",
                amountDelta = 11615000.0,
                accountName = "Family Cash",
            )
        )
        db.dao().insertTransaction(
            Transaction(
                id = "family-expense-ledger",
                date = "2026-06-15",
                type = "Expense",
                amount = 8825000.0,
                fromAcct = "Family Cash",
                fromAcctId = "family",
                category = "Ledger correction test",
                desc = "Family Cash outgoing ledger total",
            )
        )

        assertEquals(1, repository.repairAccountBalanceDriftFromLedger())
        assertEquals(0, repository.repairAccountBalanceDriftFromLedger())

        assertEquals(2790000.0, db.dao().getAccountById("family")!!.balance, 0.0001)
    }

    @Test
    fun `repairing legacy transaction account ids does not move account balances`() = runBlocking {
        db.dao().insertAccount(Account(id = "family", name = "Family Cash", type = "Cash", balance = 164500.0))
        db.dao().insertAccount(Account(id = "business", name = "Business Investment", type = "Cash", balance = 2500000.0))
        db.dao().insertTransaction(
            Transaction(
                id = "legacy-family-loan",
                date = "2026-06-20",
                type = "Expense",
                amount = 200000.0,
                fromAcct = "Family Cash",
                fromAcctId = "",
                category = "Lending",
                desc = "Lent to Ashwini",
            )
        )
        db.dao().insertTransaction(
            Transaction(
                id = "legacy-business-receipt",
                date = "2026-06-20",
                type = "Income",
                amount = 675000.0,
                toAcct = "Business Investment",
                toAcctId = "",
                category = "Debt Received",
                desc = "Debt received",
            )
        )

        assertEquals(2, repository.repairTransactionAccountIds())
        assertEquals(0, repository.repairTransactionAccountIds())

        val familyTxn = db.dao().getTransactionById("legacy-family-loan")!!
        val businessTxn = db.dao().getTransactionById("legacy-business-receipt")!!
        assertEquals("family", familyTxn.fromAcctId)
        assertEquals("business", businessTxn.toAcctId)
        assertEquals(164500.0, db.dao().getAccountById("family")!!.balance, 0.0001)
        assertEquals(2500000.0, db.dao().getAccountById("business")!!.balance, 0.0001)
    }

    @Test
    fun `editing borrower source reverses old account and debits corrected account`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 1000.0))
        db.dao().insertAccount(Account(id = "acc-business", name = "Business Investment", type = "Bank", balance = 2000.0))
        val borrower = Borrower(
            id = "loan-1",
            name = "Sudhakar",
            amount = 100.0,
            rate = 0.0,
            date = "2026-06-15",
        )

        repository.insertBorrowerWithSource(borrower, "Family Cash", "personal")
        repository.updateBorrowerWithSource(
            borrower.copy(amount = 675.0, sourceAccount = "Business Investment"),
            "Business Investment",
        )

        val fundingTransaction = db.dao().getTransactionsByRef("loan-1")
            .single { it.category == "Lending" }
        assertEquals(1000.0, db.dao().getAccountById("acc-family")!!.balance, 0.0001)
        assertEquals(1325.0, db.dao().getAccountById("acc-business")!!.balance, 0.0001)
        assertEquals(675.0, fundingTransaction.amount, 0.0001)
        assertEquals("Business Investment", fundingTransaction.fromAcct)
        assertEquals("acc-business", fundingTransaction.fromAcctId)
    }

    @Test
    fun `editing borrower date rebuilds paid interest window and accrues from corrected loan date`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 2_000_000.0))
        val wrongDateLoan = Borrower(
            id = "loan-samanvi-main",
            name = "Samanvi Travels",
            amount = 1_000_000.0,
            rate = 24.0,
            date = "2026-07-01",
            intType = "Simple Interest",
        )
        repository.insertBorrowerWithSource(wrongDateLoan, "Family Cash", "personal")
        db.dao().insertPayment(
            Payment(
                id = "payment-before-wrong-date",
                loanId = wrongDateLoan.id,
                name = wrongDateLoan.name,
                amount = 10_000.0,
                principal = 0.0,
                interest = 10_000.0,
                type = "Interest Only",
                date = "2026-06-30",
            )
        )
        db.dao().rebuildBorrowerPaidFromPayments()
        assertEquals(0.0, db.dao().getBorrowerById(wrongDateLoan.id)!!.paidInterest, 0.0001)

        repository.updateBorrowerWithSource(
            wrongDateLoan.copy(date = "2026-02-01", paid = 999_999.0, paidInterest = 999_999.0),
            "Family Cash",
        )

        val corrected = db.dao().getBorrowerById(wrongDateLoan.id)!!
        assertEquals("2026-02-01", corrected.date)
        assertEquals(1_000_000.0, corrected.amount, 0.0001)
        assertEquals(10_000.0, corrected.paidInterest, 0.0001)
        val rows = db.dao().getPaymentsForLoanOnce(wrongDateLoan.id)
        assertEquals(1, rows.size)
        val breakdown = InterestPolicy.borrowerBreakdown(corrected, rows, asOf = "2026-07-01")
        assertEquals(10_000.0, breakdown.unclearInterest, 0.0001)
        assertEquals(breakdown.accrued, breakdown.due, 0.0001)
        assertEquals(
            99_287.67, // Paise ledger: inclusive Feb 1 to Jul 1, no sub-paise display amount.
            InterestPolicy.accruedForBorrower(corrected, asOf = "2026-07-01"),
            0.0001,
        )
    }

    @Test
    fun `editing second borrower date rebuilds paid interest window from corrected April date`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 500_000.0))
        val wrongDateLoan = Borrower(
            id = "loan-samanvi-second",
            name = "Samanvi Travels",
            amount = 125_500.0,
            rate = 24.0,
            date = "2026-07-01",
            intType = "Simple Interest",
        )
        repository.insertBorrowerWithSource(wrongDateLoan, "Family Cash", "personal")
        db.dao().insertPayment(
            Payment(
                id = "payment-before-wrong-date-second",
                loanId = wrongDateLoan.id,
                name = wrongDateLoan.name,
                amount = 1_000.0,
                principal = 0.0,
                interest = 1_000.0,
                type = "Interest Only",
                date = "2026-06-30",
            )
        )
        db.dao().rebuildBorrowerPaidFromPayments()

        repository.updateBorrowerWithSource(
            wrongDateLoan.copy(date = "2026-04-22", paid = 50_000.0, paidInterest = 50_000.0),
            "Family Cash",
        )

        val corrected = db.dao().getBorrowerById(wrongDateLoan.id)!!
        assertEquals("2026-04-22", corrected.date)
        assertEquals(125_500.0, corrected.amount, 0.0001)
        assertEquals(1_000.0, corrected.paidInterest, 0.0001)
        val rows = db.dao().getPaymentsForLoanOnce(wrongDateLoan.id)
        assertEquals(1, rows.size)
        val breakdown = InterestPolicy.borrowerBreakdown(corrected, rows, asOf = "2026-07-01")
        assertEquals(1_000.0, breakdown.unclearInterest, 0.0001)
        assertEquals(breakdown.accrued, breakdown.due, 0.0001)
        assertEquals(
            5_858.95, // Same paise precision as the snapshot and payment preview.
            InterestPolicy.accruedForBorrower(corrected, asOf = "2026-07-01"),
            0.0001,
        )
    }

    @Test
    fun `editing borrower date marks stale advance interest for review`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 50_000.0))
        val loan = Borrower(
            id = "loan-lakshmi",
            name = "Lakshmi Devi",
            amount = 15_000.0,
            rate = 12.0,
            date = "2026-06-01",
            intType = "Simple Interest",
        )
        repository.insertBorrowerWithSource(loan, "Family Cash", "personal")
        db.dao().insertPayment(
            Payment(
                id = "lakshmi-interest",
                loanId = loan.id,
                name = loan.name,
                amount = 64.0,
                principal = 0.0,
                interest = 64.0,
                type = "Interest Only",
                date = "2026-06-20",
                interestAllocationType = InterestPolicy.ADVANCE_INTEREST,
                interestPeriodStartDate = "2026-06-01",
            )
        )
        db.dao().rebuildBorrowerPaidFromPayments()

        repository.updateBorrowerWithSource(loan.copy(date = "2026-07-01"), "Family Cash")

        val corrected = db.dao().getBorrowerById(loan.id)!!
        val row = db.dao().getPaymentsForLoanOnce(loan.id).single()
        val breakdown = InterestPolicy.borrowerBreakdown(corrected, listOf(row), asOf = "2026-07-03")

        assertEquals(InterestPolicy.UNKNOWN_REVIEW, row.interestAllocationType)
        assertEquals(0.0, breakdown.paid, 0.0001)
        assertEquals(0.0, breakdown.paidAhead, 0.0001)
        assertEquals(64.0, breakdown.unclearInterest, 0.0001)
        assertTrue("Fresh interest must still accrue from the edited loan date", breakdown.accrued > 0.0)
        assertEquals(breakdown.accrued, breakdown.due, 0.0001)
    }

    @Test
    fun `legacy interest review repair labels pre-start interest without changing money`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 1_000_000.0))
        val borrower = Borrower(
            id = "loan-rb",
            name = "RB",
            amount = 1_000_000.0,
            rate = 18.0,
            date = "2026-09-05",
            intType = "Simple Interest",
        )
        db.dao().insertBorrower(borrower)
        db.dao().insertPayment(
            Payment(
                id = "rb-august-interest",
                loanId = borrower.id,
                name = borrower.name,
                date = "2026-09-26",
                type = "Interest Only",
                amount = 15_000.0,
                principal = 0.0,
                interest = 15_000.0,
                interestPeriodStartDate = "2026-08-05",
                interestPeriodEndDate = "2026-09-26",
                interestAllocationType = InterestPolicy.UNKNOWN_REVIEW,
            )
        )

        assertEquals(1, repository.repairLegacyInterestReviewRows())

        val repaired = db.dao().getPaymentById("rb-august-interest")!!
        assertEquals(InterestPolicy.OLD_PERIOD_INTEREST, repaired.interestAllocationType)
        assertEquals("2026-08-05", repaired.interestPeriodStartDate)
        assertEquals("2026-09-04", repaired.interestPeriodEndDate)
        assertEquals(15_000.0, repaired.amount, 0.0001)
        assertEquals(0.0, repaired.principal, 0.0001)
        assertEquals(15_000.0, repaired.interest, 0.0001)
        assertEquals(1_000_000.0, db.dao().getAccountById("acc-family")!!.balance, 0.0001)
    }

    @Test
    fun `legacy interest review repair marks oversized blank-period interest as extra note`() = runBlocking {
        val borrower = Borrower(
            id = "loan-samanvi-large",
            name = "Samanvi Travels",
            amount = 600_000.0,
            rate = 24.0,
            date = "2026-02-01",
            intType = "Simple Interest",
        )
        db.dao().insertBorrower(borrower)
        db.dao().insertPayment(
            Payment(
                id = "large-unknown-interest",
                loanId = borrower.id,
                name = borrower.name,
                date = "2026-06-30",
                type = "Interest Only",
                amount = 216_892.0,
                principal = 0.0,
                interest = 216_892.0,
                interestAllocationType = InterestPolicy.UNKNOWN_REVIEW,
            )
        )

        assertEquals(1, repository.repairLegacyInterestReviewRows())

        val repaired = db.dao().getPaymentById("large-unknown-interest")!!
        assertEquals(InterestPolicy.EXTRA_INTEREST, repaired.interestAllocationType)
        assertEquals("", repaired.interestPeriodStartDate)
        assertEquals("", repaired.interestPeriodEndDate)
        val breakdown = InterestPolicy.borrowerBreakdown(
            db.dao().getBorrowerById(borrower.id)!!,
            db.dao().getPaymentsForLoanOnce(borrower.id),
            asOf = "2026-07-01",
        )
        assertEquals(216_892.0, breakdown.extraInterest, 0.0001)
        assertEquals(0.0, breakdown.unclearInterest, 0.0001)
    }

    @Test
    fun `editing debt destination reverses old account and credits corrected account`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 1000.0))
        db.dao().insertAccount(Account(id = "acc-business", name = "Business Investment", type = "Bank", balance = 2000.0))
        val debt = Debt(
            id = "debt-1",
            name = "Sudhakar",
            amount = 100.0,
            rate = 0.0,
            date = "2026-06-15",
        )

        repository.insertDebtWithDestination(debt, "Family Cash", "personal")
        repository.updateDebtWithDestination(debt.copy(amount = 675.0), "Business Investment")

        val fundingTransaction = db.dao().getTransactionsByRef("debt-1")
            .single { it.category == "Debt Received" }
        assertEquals(1000.0, db.dao().getAccountById("acc-family")!!.balance, 0.0001)
        assertEquals(2675.0, db.dao().getAccountById("acc-business")!!.balance, 0.0001)
        assertEquals(675.0, fundingTransaction.amount, 0.0001)
        assertEquals("Business Investment", fundingTransaction.toAcct)
        assertEquals("acc-business", fundingTransaction.toAcctId)
    }

    @Test
    fun `editing account funded investment source reverses old account and debits corrected account`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 1000.0))
        db.dao().insertAccount(Account(id = "acc-business", name = "Business Investment", type = "Bank", balance = 2000.0))
        val investment = Investment(
            id = "inv-1",
            name = "Gold ETF",
            type = "Gold",
            invested = 100.0,
            currentVal = 125.0,
            date = "2026-06-15",
        )

        repository.insertInvestmentFundedByAccount(investment, "Family Cash", "personal", "acc-family")
        repository.updateInvestmentFundedByAccount(
            investment.copy(invested = 675.0, currentVal = 700.0),
            "Business Investment",
            "personal",
            "acc-business",
        )

        val fundingTransaction = db.dao().getTransactionsByRef("inv-1")
            .single { it.category == "Investment" }
        assertEquals(1000.0, db.dao().getAccountById("acc-family")!!.balance, 0.0001)
        assertEquals(1325.0, db.dao().getAccountById("acc-business")!!.balance, 0.0001)
        assertEquals(675.0, fundingTransaction.amount, 0.0001)
        assertEquals("Business Investment", fundingTransaction.fromAcct)
        assertEquals("acc-business", fundingTransaction.fromAcctId)
    }

    @Test
    fun `editing investment from account funded to debt funded reverses account and writes journal trace`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-family", name = "Family Cash", type = "Cash", balance = 1000.0))
        val debt = Debt(id = "debt-1", name = "Kalyani", amount = 675.0, rate = 0.0, date = "2026-06-15")
        val investment = Investment(
            id = "inv-1",
            name = "BZA",
            type = "Business",
            invested = 100.0,
            currentVal = 100.0,
            date = "2026-06-15",
        )
        db.dao().insertDebt(debt)

        repository.insertInvestmentFundedByAccount(investment, "Family Cash", "personal", "acc-family")
        repository.updateInvestmentFundedByExistingDebt(
            investment.copy(invested = 675.0, currentVal = 675.0),
            debt,
            "personal",
        )

        val updatedInvestment = db.dao().getInvestmentById("inv-1")!!
        val trace = db.dao().getTransactionsByRef("inv-1").single { it.category == "Investment" }
        assertEquals(1000.0, db.dao().getAccountById("acc-family")!!.balance, 0.0001)
        assertEquals("existing_debt", updatedInvestment.sourceType)
        assertEquals("debt-1", updatedInvestment.linkedDebtId)
        assertEquals("Info", trace.type)
        assertEquals(675.0, trace.amount, 0.0001)
        assertEquals("", trace.fromAcct)
        assertEquals("journal_only", trace.tags)
    }

    @Test
    fun `retrying same loan repayment does not credit destination account twice`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        db.dao().insertBorrower(Borrower(id = "loan-1", name = "Ravi", amount = 100.0, rate = 0.0, date = "2026-06-15"))
        val payment = Payment(
            id = "pay-1",
            loanId = "loan-1",
            name = "Ravi",
            date = "2026-06-15",
            type = "Both",
            amount = 100.0,
            principal = 100.0,
        )

        repeat(2) { repository.insertPaymentWithDest(payment, "Personal Cash", "personal") }

        assertEquals(1100.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getPaymentsForLoanOnce("loan-1").size)
        assertEquals(1, db.dao().getTransactionsByRef("loan-1").count { it.category == "Loan Repayment" })
    }

    @Test
    fun `full interest only loan payment keeps accrual start and records paid ahead separately`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        db.dao().insertBorrower(Borrower(id = "loan-1", name = "Ravi", amount = 100000.0, rate = 12.0, date = "2026-01-01"))
        // Paise engine is the posting source of truth (floor to paise): ₹1,019.17.
        val interestDue = InterestEngine.paiseToRupees(
            InterestPolicy.paiseBalancesForBorrower(
                Borrower(id = "x", name = "x", amount = 100000.0, rate = 12.0, date = "2026-01-01"),
                asOf = "2026-02-01",
            ).interestDue
        )
        val payment = Payment(
            id = "pay-interest",
            loanId = "loan-1",
            name = "Ravi",
            date = "2026-02-01",
            type = "Interest Only",
            amount = interestDue,
            interest = interestDue,
            interestAllocationType = InterestPolicy.CURRENT_PERIOD_INTEREST,
            interestPeriodStartDate = "2026-01-01",
            interestPeriodEndDate = "2026-02-01",
        )

        repository.insertPaymentWithDest(payment, "Personal Cash", "personal")

        val updated = db.dao().getBorrowerById("loan-1")!!
        assertEquals("2026-01-01", updated.date)
        assertEquals(interestDue, updated.paidInterest, 0.0001)
        assertEquals(0.0, updated.paidPrincipal, 0.0001)
        assertEquals(1000.0 + interestDue, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getPaymentsForLoanOnce("loan-1").size)
        val rows = db.dao().getPaymentsForLoanOnce("loan-1")
        val later = app.fynlo.logic.InterestPolicy.borrowerBreakdown(updated, rows, asOf = "2026-03-01")
        assertTrue(later.accrued > interestDue)
        assertTrue(later.due > 0.0)
    }

    @Test
    fun `partial interest only loan payment does not roll interest start`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        db.dao().insertBorrower(Borrower(id = "loan-1", name = "Ravi", amount = 100000.0, rate = 12.0, date = "2026-01-01"))
        // Paise engine is the posting source of truth (floor to paise): ₹1,019.17.
        val interestDue = InterestEngine.paiseToRupees(
            InterestPolicy.paiseBalancesForBorrower(
                Borrower(id = "x", name = "x", amount = 100000.0, rate = 12.0, date = "2026-01-01"),
                asOf = "2026-02-01",
            ).interestDue
        )
        val partial = InterestEngine.paiseToRupees(InterestEngine.rupeesToPaise(interestDue) / 2)
        val payment = Payment(
            id = "pay-partial",
            loanId = "loan-1",
            name = "Ravi",
            date = "2026-02-01",
            type = "Interest Only",
            amount = partial,
            interest = partial,
            interestAllocationType = InterestPolicy.CURRENT_PERIOD_INTEREST,
            interestPeriodStartDate = "2026-01-01",
            interestPeriodEndDate = "2026-02-01",
        )

        repository.insertPaymentWithDest(payment, "Personal Cash", "personal")

        val updated = db.dao().getBorrowerById("loan-1")!!
        assertEquals("2026-01-01", updated.date)
        assertEquals(partial, updated.paidInterest, 0.0001)
    }

    @Test
    fun `retrying same debt repayment does not debit source account twice`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        db.dao().insertDebt(Debt(id = "debt-1", name = "Lender", amount = 100.0, rate = 0.0, date = "2026-06-15"))
        val payment = DebtPayment(
            id = "debt-pay-1",
            debtId = "debt-1",
            name = "Lender",
            date = "2026-06-15",
            type = "Both",
            amount = 100.0,
            principal = 100.0,
        )

        repeat(2) { repository.insertDebtPaymentWithSource(payment, "Personal Cash", "personal") }

        assertEquals(900.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getDebtPaymentsForDebtOnce("debt-1").size)
        assertEquals(1, db.dao().getTransactionsByRef("debt-1").count { it.category == "Debt Repayment" })
    }

    @Test
    fun `full interest only debt payment keeps accrual start and records paid ahead separately`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 5000.0))
        db.dao().insertDebt(Debt(id = "debt-1", name = "Lender", amount = 100000.0, rate = 12.0, date = "2026-01-01"))
        // Paise engine is the posting source of truth (floor to paise): ₹1,019.17.
        val interestDue = InterestEngine.paiseToRupees(
            InterestPolicy.paiseBalancesForBorrower(
                Borrower(id = "x", name = "x", amount = 100000.0, rate = 12.0, date = "2026-01-01"),
                asOf = "2026-02-01",
            ).interestDue
        )
        val payment = DebtPayment(
            id = "debt-pay-interest",
            debtId = "debt-1",
            name = "Lender",
            date = "2026-02-01",
            type = "Interest Only",
            amount = interestDue,
            interest = interestDue,
            interestAllocationType = InterestPolicy.CURRENT_PERIOD_INTEREST,
            interestPeriodStartDate = "2026-01-01",
            interestPeriodEndDate = "2026-02-01",
        )

        repository.insertDebtPaymentWithSource(payment, "Personal Cash", "personal")

        val updated = db.dao().getDebtById("debt-1")!!
        assertEquals("2026-01-01", updated.date)
        assertEquals(interestDue, updated.paidInterest, 0.0001)
        assertEquals(0.0, updated.paidPrincipal, 0.0001)
        assertEquals(5000.0 - interestDue, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getDebtPaymentsForDebtOnce("debt-1").size)
        val rows = db.dao().getDebtPaymentsForDebtOnce("debt-1")
        val later = app.fynlo.logic.InterestPolicy.debtBreakdown(updated, rows, asOf = "2026-03-01")
        assertTrue(later.accrued > interestDue)
        assertTrue(later.due > 0.0)
    }

    @Test
    fun `retrying same account funded investment does not create duplicate funding transactions`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        val investment = Investment(
            id = "inv-1",
            name = "Test Fund",
            type = "Mutual Funds",
            invested = 100.0,
            currentVal = 100.0,
            date = "2026-06-15",
        )

        repeat(2) {
            repository.insertInvestmentFundedByAccount(
                investment = investment,
                accountName = "Personal Cash",
                projectId = "personal",
                accountId = "acc-1",
            )
        }

        assertEquals(900.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(1, db.dao().getTransactionsByRef("inv-1").count { it.category == "Investment" })
    }

    @Test
    fun `investment add then delete restore leaves account and assets neutral`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        val investment = Investment(
            id = "inv-1",
            name = "Test Fund",
            type = "Mutual Funds",
            invested = 100.0,
            currentVal = 100.0,
            date = "2026-06-15",
        )

        repository.insertInvestmentFundedByAccount(
            investment = investment,
            accountName = "Personal Cash",
            projectId = "personal",
            accountId = "acc-1",
        )
        repository.deleteInvestmentAndReverseAccount(investment)

        assertEquals(1000.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertEquals(emptyList<Investment>(), db.dao().getAllInvestments().first())
    }

    @Test
    fun `deleting the same investment with restore twice restores cash only once`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 900.0))
        val investment = Investment(
            id = "inv-1",
            name = "Test Fund",
            type = "Mutual Funds",
            invested = 100.0,
            currentVal = 100.0,
            date = "2026-06-15",
            fundingSource = "Personal Cash",
            sourceType = "account",
        )
        db.dao().insertInvestment(investment)
        db.dao().insertTransaction(
            Transaction(
                id = "txn-1",
                date = "2026-06-15",
                type = "Expense",
                amount = 100.0,
                fromAcct = "Personal Cash",
                fromAcctId = "acc-1",
                category = "Investment",
                desc = "Invested in Test Fund",
                ref = "inv-1",
            )
        )

        repository.deleteInvestmentAndReverseAccount(investment)
        repository.deleteInvestmentAndReverseAccount(investment)

        assertEquals(1000.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertNull(db.dao().getInvestmentById("inv-1"))
        assertNull(db.dao().getTransactionById("txn-1"))
        assertEquals(true, db.dao().isRemoteDocDeleted("investments", "inv-1"))
        assertEquals(true, db.dao().isRemoteDocDeleted("transactions", "txn-1"))
    }

    @Test
    fun `stale investment delete does not restore cash when original funding transaction is already gone`() = runBlocking {
        db.dao().insertAccount(Account(id = "acc-1", name = "Personal Cash", type = "Cash", balance = 1000.0))
        val staleInvestment = Investment(
            id = "inv-1",
            name = "Test Fund",
            type = "Mutual Funds",
            invested = 100.0,
            currentVal = 100.0,
            date = "2026-06-15",
            fundingSource = "Personal Cash",
            sourceType = "account",
        )
        db.dao().insertInvestment(staleInvestment)

        repository.deleteInvestmentAndReverseAccount(staleInvestment)

        assertEquals(1000.0, db.dao().getAccountById("acc-1")!!.balance, 0.0001)
        assertNull(db.dao().getInvestmentById("inv-1"))
    }

    @Test fun lateDuplicateRequiresApprovalAndSeparatePurchasesPostOnce() = runBlocking {
        db.dao().insertAccount(cash)
        val first = Transaction("first", "2026-01-02", "Expense", 100.0,
            fromAcct = cash.name, category = "Shopping")
        val second = first.copy(id = "second", desc = "Sandals")
        repository.insertReviewedTransaction(first, emptySet())
        assertTrue(runCatching { repository.insertReviewedTransaction(second, emptySet()) }.isFailure)
        assertEquals(900.0, db.dao().getAccountById(cash.id)!!.balance, 0.001)
        assertNull(db.dao().getTransactionById(second.id))
        val key = app.fynlo.logic.DuplicatePair(first, second).key
        repeat(2) { repository.insertReviewedTransaction(second, setOf(key)) }
        assertEquals(800.0, db.dao().getAccountById(cash.id)!!.balance, 0.001)
        val saved = db.dao().getAllTransactionsList()
        assertEquals(2, saved.size)
        assertTrue(app.fynlo.logic.DuplicateReview.scan(saved, setOf(key)).isEmpty())
    }
}
