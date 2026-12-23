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
class OwnershipActionsTest {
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



    private val family = Project("family", "Family")
    private val loan = Borrower("lent", "Example", amount = 50000.0, rate = 0.0, date = "2025-01-01",
        sourceAccount = account.name)

    @Test fun includedLoanReusesPriorDebitAndRecoveryRestoresOwner() = runBlocking {
        repo.dao.insertProject(family)
        repo.dao.insertBorrower(loan)
        repo.dao.insertTransaction(Transaction("original", loan.date, "Expense", loan.amount, category = "Lending",
            ref = loan.id, fromAcct = account.name, fromAcctId = account.id))
        val plan = engine.preview("Support") {
            previewHandover(account, "2025-02-01", 127600.0, "Family", includedLoan = loan, owner = family)
        }
        assertEquals(account, repo.dao.getAccountById(account.id))
        assertEquals(77600.0, account.balance - plan.after.accounts.single().balance, 0.001)
        assertEquals(family.id, plan.after.borrowers.single().projectId)
        assertEquals(127600.0, plan.after.transactions.filter { it.category == "Family support" }.sumOf { it.amount }, 0.001)
        assertEquals(127600.0, plan.before.totals("personal", plan.date).netWorth -
            plan.after.totals("personal", plan.date).netWorth, 0.001)
        assertEquals(50000.0, plan.after.totals(family.id, plan.date).netWorth, 0.001)
        engine.apply(plan, "personal")
        assertEquals(family.id, repo.dao.getBorrowerById(loan.id)!!.projectId)
        engine.apply(engine.recovery(), "personal")
        assertEquals("personal", repo.dao.getBorrowerById(loan.id)!!.projectId)
        assertEquals(account.balance, repo.dao.getAccountById(account.id)!!.balance, 0.001)
    }

    @Test fun cannotGuessAParentOrADebit() = runBlocking {
        repo.dao.insertProject(family)
        repo.dao.insertBorrower(loan)
        assertTrue(runCatching { engine.preview("Family") {
            previewHandover(account, loan.date, 127600.0, "Family", includedLoan = loan, owner = family)
        } }.isFailure)
        assertEquals(account, repo.dao.getAccountById(account.id))
    }

    @Test fun outsideLoanDoesNotChargePersonalCash() = runBlocking {
        repo.dao.insertProject(family)
        val plan = engine.preview("Outside") { previewOutsideLoan(family, loan) }
        assertEquals(plan.before.accounts, plan.after.accounts)
        assertEquals(plan.before.totals("personal", plan.date), plan.after.totals("personal", plan.date))
        assertEquals(family.id, plan.after.borrowers.single().projectId)
    }

    @Test fun previouslyHeldCashAffectsAssetsWithoutEarnings() = runBlocking {
        val plan = engine.preview("Cash") { previewHandover(account, loan.date, 400000.0, "Savings", alreadyOwned = true) }
        val before = plan.before.totals("personal", plan.date)
        val after = plan.after.totals("personal", plan.date)
        assertEquals(400000.0, after.netWorth - before.netWorth, 0.001)
        assertEquals(before.totalIncome, after.totalIncome, 0.001)
    }

    @Test fun manualIncomeCannotImpersonatePaymentOrReturn() = runBlocking {
        for (category in listOf("Loan Repayment", "Investment Returns", "Debt Received", "  loan repayment ")) {
            assertTrue(runCatching { repo.insertReviewedTransaction(item.copy(id = "new", category = category), emptySet()) }.isFailure)
        }
        assertEquals(account, repo.dao.getAccountById(account.id))
    }
}
