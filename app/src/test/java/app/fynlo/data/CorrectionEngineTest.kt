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

    private suspend fun preview() = engine.preview("Edit transaction") {
        editTransaction(item, item.copy(category = "Balance Correction"))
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
