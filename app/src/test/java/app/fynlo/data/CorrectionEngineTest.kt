package app.fynlo.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.Account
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
class CorrectionEngineTest {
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

    @Test fun restoreMissingStandaloneOnlyOnce() = runBlocking {
        val remove = engine.preview("Remove") { deleteTransaction(item) }
        engine.apply(remove,"personal")
        val missing = engine.recoverable(remove.id,"personal").single()
        assertEquals(item,missing)
        val plan = engine.preview("Restore") { previewSingleRestore(missing) }
        assertNull(repo.dao.getTransactionById(item.id))
        assertEquals(account.balance, plan.after.accounts.single().balance, .001)
        engine.apply(plan,"personal")
        assertEquals(1,repo.dao.getAllTransactionsList().size)
        assertTrue(engine.recoverable(remove.id,"personal").isEmpty())
        assertTrue(runCatching { engine.preview("Again") { previewSingleRestore(missing) } }.isFailure)
    }

    @Test fun settlementNoteDoesNotResetInterestOrChangeMoney() = runBlocking {
        val loan = app.fynlo.data.model.Borrower("test","Test",amount=1000.0,rate=0.0,date=item.date)
        val p = app.fynlo.data.model.Payment("p",loan.id,loan.name,item.date,"Interest Only",20.0,interest=20.0)
        repo.dao.insertBorrower(loan)
        repo.dao.insertPayment(p)
        val plan = engine.preview("History") { previewLoanReview(loan,item.date,p,"Receipt") }
        assertEquals(plan.before,plan.after.copy(auditEvents=plan.before.auditEvents))
        assertTrue(plan.entries().isNotEmpty())
        engine.apply(plan,"personal")
        assertEquals(loan,repo.dao.getBorrowerById(loan.id))
        assertEquals(p,repo.dao.getPaymentById(p.id))
        assertTrue(runCatching { engine.preview("Duplicate") { previewLoanReview(loan,item.date,p,"Again") } }.isFailure)
    }

    private suspend fun preview() = engine.preview("Edit transaction") {
        editTransaction(item, item.copy(category = "Balance Correction"))
    }

    @Test fun settlementChangesOnlyConfirmedLiabilitiesAndCanBeRecovered() = runBlocking {
        val date = java.time.LocalDate.now().toString()
        val debt = app.fynlo.data.model.Debt("debt", "Test", amount = 500000.0, rate = 0.0, date = date)
        repo.dao.insertDebt(debt)
        for (mode in listOf(SettlementMode.UNCONFIRMED, SettlementMode.OTHER_LEDGER, SettlementMode.OUTSIDE)) {
            val owed = mode == SettlementMode.OTHER_LEDGER
            val plan = engine.preview("Settle") {
                previewSettlement(debt, mode, 15000.0, date, "Business", false, owed)
            }
            assertEquals(plan.before.accounts, plan.after.accounts)
            assertEquals(plan.before.transactions, plan.after.transactions)
            val change = plan.after.totals("personal", date).netWorth - plan.before.totals("personal", date).netWorth
            assertEquals(if (mode == SettlementMode.OUTSIDE) 15000.0 else 0.0, change, 0.001)
            assertEquals(if (mode.paid) 1 else 0, plan.after.debtPayments.size)
            assertEquals(debt, repo.dao.getDebtById(debt.id))
            if (owed) {
                engine.apply(plan, "personal")
                assertEquals(2, repo.dao.getSnapshotDebts().size)
                engine.apply(engine.recovery(), "personal")
                assertEquals(1, repo.dao.getSnapshotDebts().size)
                assertTrue(repo.dao.getSnapshotDebtPayments().isEmpty())
                repo.dao.insertDebt(debt)
            }
        }
    }

    @Test fun waiverAndOutsideInterestNeverTouchCashOrPrincipal() = runBlocking {
        val today = java.time.LocalDate.now()
        val debt = app.fynlo.data.model.Debt("interest", "Test", amount = 100000.0, rate = 12.0,
            date = today.minusYears(1).toString())
        repo.dao.insertDebt(debt)
        for (mode in listOf(SettlementMode.WAIVER, SettlementMode.OUTSIDE)) {
            val plan = engine.preview("Interest") {
                previewSettlement(debt, mode, 100.0, today.toString(), "Test", true, false)
            }
            assertEquals(plan.before.accounts, plan.after.accounts)
            assertEquals(plan.before.transactions, plan.after.transactions)
            assertEquals(if (mode.paid) 1 else 0, plan.after.debtPayments.size)
            val after = plan.after.totals("personal", plan.date)
            assertEquals(100000.0, after.totalDebtPrincipal, 0.001)
            assertEquals(100.0, after.netWorth - plan.before.totals("personal", plan.date).netWorth, 0.001)
        }
    }

    @Test fun splitReceiptRequiresExactTotalAndCommitsTogether() = runBlocking {
        val date = java.time.LocalDate.now().toString()
        val loan = app.fynlo.data.model.Borrower("one", "Example", amount = 100000.0, rate = 0.0, date = date)
        repo.dao.insertBorrower(loan)
        repo.dao.insertBorrower(loan.copy(id = "two"))
        val first = app.fynlo.data.model.Payment("a", loan.id, loan.name, date, "Principal Only", 10.0, principal = 10.0)
        val second = first.copy(id = "b", loanId = "two")
        suspend fun split(total: Double) = engine.preview("Split") { previewSplitReceipt(first, second, "Cash", total) }
        assertTrue(runCatching { split(19.0) }.isFailure)
        val plan = split(20.0)
        assertEquals(account, repo.dao.getAccountById(account.id))
        assertEquals(2, plan.after.payments.size)
        assertEquals(1, plan.after.payments.map { it.notes }.distinct().size)
        engine.apply(plan, "personal")
        assertEquals(400020.0, repo.dao.getAccountById(account.id)!!.balance, 0.001)
        engine.apply(engine.recovery(), "personal")
        assertEquals(account.balance, repo.dao.getAccountById(account.id)!!.balance, 0.001)
    }

    @Test fun identicalReceiptsReverseByIdOnly() = runBlocking {
        val date = java.time.LocalDate.now().toString()
        val loan = app.fynlo.data.model.Borrower("loan", "Example", amount = 100000.0, rate = 0.0, date = date)
        repo.dao.insertBorrower(loan)
        val plan = engine.preview("Receipts") {
            for (id in listOf("first", "second")) {
                insertPaymentWithDest(app.fynlo.data.model.Payment(id, loan.id, loan.name, date,
                    "Principal Only", 15000.0, principal = 15000.0), account.name)
            }
            deleteTransaction(requireNotNull(dao.getTransactionById("loan-payment-second")))
        }
        assertEquals("first", plan.after.payments.single().id)
        assertEquals(415000.0, plan.after.accounts.single().balance, 0.001)
        assertEquals(account, repo.dao.getAccountById(account.id))
    }

    @Test fun cancelDiscardsAllWrites() = runBlocking {
        val plan = preview()
        assertTrue(plan.entries().isNotEmpty())
        assertEquals(item, repo.dao.getTransactionById(item.id))
        assertEquals(account, repo.dao.getAccountById(account.id))
        assertTrue(repo.dao.getAllAuditEventsOnce().isEmpty())
        assertFalse(File(folder.root, "corrections").exists())
    }

    @Test fun reclassifyOnceAndRecoverAfterRestart() = runBlocking {
        val plan = preview()
        val a = plan.before.totals("personal", plan.date)
        val b = plan.after.totals("personal", plan.date)
        assertEquals(400000.0, a.totalIncome - b.totalIncome, 0.001)
        assertEquals(a.totalCash, b.totalCash, 0.001)
        assertEquals(a.netWorth, b.netWorth, 0.001)
        engine.apply(plan, "personal")
        val restarted = CorrectionEngine(repo, folder.root)
        assertTrue(runCatching { restarted.apply(plan, "personal") }.isFailure)
        assertEquals("Balance Correction", repo.dao.getTransactionById(item.id)?.category)
        restarted.apply(restarted.recovery(), "personal")
        assertEquals(item.category, repo.dao.getTransactionById(item.id)?.category)
        assertEquals(account.balance, repo.dao.getAccountById(account.id)!!.balance, 0.001)
        assertTrue(runCatching { restarted.recovery() }.isFailure)
    }

    @Test fun duplicateCorrectionSurvivesRestartAndRecoveryTwice() = runBlocking {
        val original = item.copy(id = "sandals", type = "Expense", amount = 4695.0,
            fromAcct = "Cash", fromAcctId = "cash", toAcct = "", toAcctId = "", category = "Shopping")
        val duplicate = original.copy(id = "duplicate")
        repo.dao.insertTransaction(original)
        repo.dao.insertTransaction(duplicate)
        repeat(2) {
            val plan = engine.preview("Remove duplicate") { deleteTransaction(requireNotNull(dao.getTransactionById(duplicate.id))) }
            engine.apply(plan, "personal")
            val restarted = CorrectionEngine(repo, folder.root)
            assertTrue(runCatching { restarted.apply(plan, "personal") }.isFailure)
            assertEquals(original, repo.dao.getTransactionById(original.id))
            assertNull(repo.dao.getTransactionById(duplicate.id))
            assertEquals(404695.0, repo.dao.getAccountById(account.id)!!.balance, 0.001)
            assertTrue(repo.dao.isRemoteDocDeleted("transactions", duplicate.id))
            val history = repo.dao.getAllAuditEventsOnce().single { it.entityId == plan.id && it.entityType == "period_review" }
            assertTrue(history.beforeValue.endsWith("9390.00"))
            assertTrue(history.afterValue.endsWith("4695.00"))
            restarted.apply(restarted.recovery(), "personal")
            assertEquals(duplicate.copy(updatedAt = 0L), repo.dao.getTransactionById(duplicate.id)!!.copy(updatedAt = 0L))
            assertFalse(repo.dao.isRemoteDocDeleted("transactions", duplicate.id))
            assertEquals(account.balance, repo.dao.getAccountById(account.id)!!.balance, 0.001)
        }
    }

    @Test fun restoringHistoryTwiceLeavesLedgerIntact() = runBlocking {
        val rows = (0..62).map {
            app.fynlo.data.model.NetWorthSnapshot(java.time.LocalDate.now().minusDays(it.toLong()).toString(),
                100.01, 110.01, 10.0, createdAt = 1)
        }
        repeat(2) { repo.dao.mergeHistory(rows) }
        assertEquals(rows.reversed(), repo.dao.getAllNetWorthSnapshotsList())
        // Two incompatible rows for one ledger and timestamp must roll back the entire batch.
        val conflict = rows.last().copy(netWorth = 101.01, totalAssets = 111.01)
        assertTrue(runCatching { repo.dao.mergeHistory(listOf(rows.first().copy(createdAt = 2), conflict)) }.isFailure)
        assertEquals(rows.reversed(), repo.dao.getAllNetWorthSnapshotsList())
        // A different ledger can legitimately have a different total on the same date.
        val other = conflict.copy(projectId = "parents")
        repeat(2) { repo.dao.mergeHistory(listOf(other)) }
        assertEquals(other, repo.dao.getNetWorthSnapshotForDate(other.date, other.projectId))
        assertEquals(rows.last(), repo.dao.getNetWorthSnapshotForDate(other.date, "personal"))
        assertEquals(rows.size + 1, repo.dao.getAllNetWorthSnapshotsList().size)
        assertEquals(listOf(item), repo.dao.getAllTransactionsList())
        assertEquals(listOf(account), repo.dao.getAllAccountsList())
    }

    @Test fun failedBackupDoesNotCommit() = runBlocking {
        val plan = preview()
        File(folder.root, "corrections").writeText("blocked")
        assertTrue(runCatching { engine.apply(plan, "personal") }.isFailure)
        assertEquals(item, repo.dao.getTransactionById(item.id))
        assertTrue(repo.dao.getAllAuditEventsOnce().isEmpty())
    }

    @Test fun stalePreviewCannotOverwriteChanges() = runBlocking {
        val plan = preview()
        repo.dao.insertAccount(account.copy(balance = 42.0))
        assertTrue(runCatching { engine.apply(plan, "personal") }.isFailure)
        assertEquals(42.0, repo.dao.getAccountById(account.id)!!.balance, 0.001)
        assertEquals(item, repo.dao.getTransactionById(item.id))
    }

    @Test fun damagedBackupBlocksRecovery() = runBlocking {
        val plan = engine.preview("Correct account balance") {
            quickEditBalance(account.name, 390000.0, account.balance, account.id)
        }
        assertEquals(account, repo.dao.getAccountById(account.id))
        engine.apply(plan, "personal")
        File(folder.root, "corrections/${plan.id}.fynlo").writeText("damaged")
        assertTrue(runCatching { engine.recovery() }.isFailure)
        assertEquals(390000.0, repo.dao.getAccountById(account.id)!!.balance, 0.001)
    }

    @Test fun fullBookCheckRollsBackThenAppliesOnce() = runBlocking {
        repo.dao.insertAuditEvent(app.fynlo.data.model.AuditEvent(
            id = "opening", action = "CREATE", entityType = "account", entityId = account.id,
            title = "Account created", amountDelta = 100.0, accountName = account.name))
        val plan = engine.preview("Book check") { simulateBookCheck(this) }
        assertEquals(account, repo.dao.getAccountById(account.id))
        assertEquals(400100.0, plan.after.accounts.single().balance, 0.001)
        engine.apply(plan, "personal")
        assertEquals(400100.0, repo.dao.getAccountById(account.id)!!.balance, 0.001)
        val repeated = engine.preview("Book check") { simulateBookCheck(this) }
        assertTrue(repeated.entries().isEmpty())
        assertEquals(item, repo.dao.getTransactionById(item.id))
    }

    @Test fun recoveryRefusesNewerRecords() = runBlocking {
        engine.apply(preview(), "personal")
        repo.dao.insertTransaction(item.copy(id = "new"))
        assertTrue(runCatching { engine.recovery() }.isFailure)
        assertEquals(2, repo.dao.getAllTransactionsList().size)
    }
}
