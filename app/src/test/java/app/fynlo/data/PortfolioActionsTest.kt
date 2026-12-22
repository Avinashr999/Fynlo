package app.fynlo.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.*
import app.fynlo.data.model.Transaction
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PortfolioActionsTest {
    private lateinit var db: FynloDatabase
    private lateinit var repo: FinanceRepository
    private lateinit var engine: CorrectionEngine
    @get:Rule val folder = org.junit.rules.TemporaryFolder()
    private val account = Account("cash", "Cash", "Cash", 400000.0)
    private val item = Transaction("receipt", "2026-01-01", "Income", 400000.0,
        toAcct = "Cash", toAcctId = "cash", category = "Other Income")

    @Before fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        runCatching { FirebaseApp.getInstance() }.getOrElse { FirebaseApp.initializeApp(ctx) }
        db = Room.inMemoryDatabaseBuilder(ctx, FynloDatabase::class.java).allowMainThreadQueries().build()
        repo = FinanceRepository(db.dao(), db, FirestoreRepository(""), SyncManager("", db.dao()))
        engine = CorrectionEngine(repo, folder.root)
        runBlocking {
            db.dao().insertAccount(account)
            db.dao().insertTransaction(item)
        }
    }

    @After fun close() = db.close()


    private val holding = Investment("fund", "Example", "Business", invested = 800000.0,
        currentVal = 1600000.0, date = "2025-01-01")
    private val debt = Debt("d", "Lender", amount = 500000.0, rate = 0.0, date = holding.date)
    private val date = "2025-08-19"

    @Test fun groupedDepositDebitsOnceAndRecoveryRestoresBothLines() = runBlocking {
        repo.insertDebtWithDestination(debt, account.name)
        val loan = requireNotNull(repo.dao.getDebtById(debt.id))
        val plan = engine.preview("Group") {
            previewGroup("Site", "Business", "personal", listOf(
                FundingLine(holding.date, 400000.0, account = account),
                FundingLine(date, 500000.0, loan = loan)))
        }
        assertEquals(900000.0, repo.dao.getAccountById(account.id)!!.balance, 0.001)
        assertEquals(1, plan.after.investments.distinctBy { it.groupId }.size)
        assertEquals(2, plan.after.investments.map { it.date }.distinct().size)
        val totals = plan.after.totals("personal", date)
        assertEquals(900000.0, totals.totalInvestments, 0.001)
        assertEquals(0.0, totals.totalCash, 0.001)
        assertEquals(500000.0, totals.totalDebtPrincipal, 0.001)
        assertEquals(plan.before.totals("personal", date).netWorth, totals.netWorth, 0.001)
        engine.apply(plan, "personal")
        assertEquals(2, repo.dao.getSnapshotInvestments().size)
        engine.apply(engine.recovery(), "personal")
        assertTrue(repo.dao.getSnapshotInvestments().isEmpty())
        assertEquals(900000.0, repo.dao.getAccountById(account.id)!!.balance, 0.001)
    }

    @Test fun directFundingRequiresConfirmationAndRemainderAndCannotExceedLoan() = runBlocking {
        repo.dao.insertDebt(debt)
        suspend fun group(amount: Double, direct: Boolean, note: String) = engine.preview("Group") {
            previewGroup("Site", "Business", "personal", listOf(
                FundingLine(date, 100.0, account = account),
                FundingLine(date, amount, loan = debt, direct = direct, remainder = note)))
        }
        assertTrue(runCatching { group(500000.0, false, "") }.isFailure)
        assertTrue(runCatching { group(400000.0, true, "") }.isFailure)
        assertTrue(runCatching { group(600000.0, true, "") }.isFailure)
        val plan = group(400000.0, true, "Retained by lender")
        assertEquals(399900.0, plan.after.accounts.single().balance, 0.001)
        assertEquals(plan.before.debts, plan.after.debts)
        assertEquals(1, plan.after.transactions.count { it.type == "Info" })
        assertEquals(account, repo.dao.getAccountById(account.id))
    }

    @Test fun newDirectLoanCreatesLiabilityWithoutDeposit() = runBlocking {
        val plan = engine.preview("New loan") {
            previewGroup("Site", "Business", "personal", listOf(
                FundingLine(date, 400000.0, account = account),
                FundingLine(debt.date, debt.amount, direct = true, newLoan = debt)))
        }
        assertEquals(debt.id, plan.after.debts.single().id)
        assertFalse(plan.after.transactions.any { it.category == "Debt Received" })
        val totals = plan.after.totals("personal", date)
        assertEquals(0.0, totals.totalCash, 0.001)
        assertEquals(900000.0, totals.totalInvestments, 0.001)
        assertEquals(400000.0, totals.netWorth, 0.001)
    }

    @Test fun capitalReturnKeepsEntireGainInvested() = runBlocking {
        repo.dao.insertInvestment(holding)
        val plan = engine.preview("Return") {
            previewWithdrawal(holding, 800000.0, account, date, true, "Contract", null)
        }
        val saved = plan.after.investments.single()
        assertEquals(800000.0, saved.currentVal, 0.001)
        assertEquals(800000.0, saved.totalGain - saved.realized, 0.001)
        assertEquals(0.0, saved.realized, 0.001)
        assertEquals(1200000.0, plan.after.accounts.single().balance, 0.001)
        assertEquals(1, plan.after.transactions.count { it.isReturnFor(saved) })
        assertEquals(plan.before.totals("personal", date).netWorth, plan.after.totals("personal", date).netWorth, 0.001)
        assertTrue(runCatching { withdrawalBreakdown(saved, 1.0, true) }.isFailure)
        assertEquals(400000.0, withdrawalBreakdown(holding, 800000.0, false).gain, 0.001)
        assertEquals(-100000.0, withdrawalBreakdown(holding.copy(currentVal = 700000.0), 700000.0, false).gain, 0.001)
    }

    @Test fun existingReceiptNeverCreditsAgainOrLinksTwice() = runBlocking {
        repo.dao.insertInvestment(holding)
        val plan = engine.preview("Link") {
            previewWithdrawal(holding, item.amount, account, item.date, true, "Bank reference", item)
        }
        assertEquals(plan.before.accounts, plan.after.accounts)
        assertEquals(item.id, plan.after.transactions.single().id)
        assertTrue(plan.after.transactions.single().isReturnFor(holding))
        engine.apply(plan, "personal")
        assertTrue(runCatching { engine.preview("Again") {
            previewWithdrawal(plan.after.investments.single(), item.amount, account, item.date, true, "Ref", item)
        } }.isFailure)
        engine.apply(engine.recovery(), "personal")
        assertEquals(item.category, repo.dao.getTransactionById(item.id)!!.category)
        assertEquals(account, repo.dao.getAccountById(account.id))
    }

    @Test fun earlierRepaymentNeedsOtherSourceAndChangesOnlyLink() = runBlocking {
        repo.dao.insertInvestment(holding)
        repo.dao.insertDebt(debt)
        val receipt = item.copy(date = date, category = "Investment Returns", ref = holding.id)
        val payment = Transaction("pay", "2025-08-15", "Expense", item.amount,
            fromAcctId = "business", category = "Debt Repayment", ref = debt.id)
        repo.dao.insertTransaction(receipt)
        repo.dao.insertTransaction(payment)
        suspend fun link(other: Boolean) = engine.preview("Route") {
            previewRoute(holding, receipt, payment, null, other)
        }
        assertTrue(runCatching { link(false) }.isFailure)
        val plan = link(true)
        assertEquals(plan.before.accounts, plan.after.accounts)
        assertEquals(plan.before.debts, plan.after.debts)
        assertEquals(payment, plan.after.transactions.single { it.id == payment.id })
        val linked = plan.after.transactions.single { it.id == receipt.id }
        assertEquals(receipt, linked.copy(tags = ""))
        assertEquals(listOf("pay", "", "other"), linked.route())
        val transfer = Transaction("move", date, "Transfer", item.amount, fromAcctId = account.id,
            toAcctId = "business", category = "Transfer")
        assertFalse(transfer.canBridge(receipt, payment))
        assertTrue(transfer.canBridge(receipt, payment.copy(date = date)))
    }

    @Test fun archiveKeepsReceiptAndFundingHistory() = runBlocking {
        val closed = holding.copy(invested = 500000.0, currentVal = 0.0, withdrawn = 500000.0)
        repo.dao.insertInvestment(closed)
        repo.dao.insertDebt(debt)
        repo.dao.insertTransaction(item.copy(amount = 500000.0, category = "Investment Returns", ref = closed.id))
        assertFalse(holding.canArchive)
        val plan = engine.preview("Archive") { previewArchive(closed) }
        assertTrue(plan.after.investments.single().archived)
        assertEquals(plan.before.transactions, plan.after.transactions)
        assertEquals(plan.before.accounts, plan.after.accounts)
        assertEquals(plan.before.debts, plan.after.debts)
        assertEquals(0.0, plan.after.totals("personal", date).totalInvestments, 0.001)
        engine.apply(plan, "personal")
        assertTrue(repo.dao.getSnapshotInvestments().single().archived)
        assertEquals(1, repo.dao.getTransactionsByRef(closed.id).size)
    }
}
