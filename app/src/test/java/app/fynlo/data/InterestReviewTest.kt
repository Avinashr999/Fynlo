package app.fynlo.data

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.*
import app.fynlo.logic.InterestPolicy as P
import java.time.LocalDate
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
class InterestReviewTest {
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

    private val now = LocalDate.now()
    private val start = now.minusDays(14).toString()
    private val date = now.minusDays(3).toString()
    private val last = LocalDate.parse(start).withDayOfMonth(1).minusDays(1)
    private val first = last.withDayOfMonth(1)
    private val loan = Borrower("b", "Mira", amount=20000.0, rate=12.0, date=start)
    private val received = Payment("p",loan.id,loan.name,date,"Interest Only",50.0,interest=50.0)
    private val debt = Debt("d", "Ravi", amount=12000.0, rate=12.0, date=start)
    private val repaid = DebtPayment("q",debt.id,debt.name,date,"Interest Only",240.0,interest=240.0)
    private suspend fun seed() {
        repo.insertBorrowerWithSource(loan,"Cash")
        repo.insertDebtWithDestination(debt,"Cash")
        repo.insertPaymentWithDest(received,"Cash")
        repo.insertDebtPaymentWithSource(repaid,"Cash")
    }
    private suspend fun decide(debit: Boolean, choice: InterestChoice): CorrectionPlan {
        val p = repo.dao.getPaymentById(received.id)!!
        val q = repo.dao.getDebtPaymentById(repaid.id)!!
        return engine.preview(choice.label) {
            reviewInterest("personal", if (debit) debt.id else loan.id, start, p.takeUnless { debit },
                q.takeIf { debit }, choice, first.toString(),last.toString())
        }
    }

    private fun checkChoice(debit: Boolean, choice: InterestChoice) = runBlocking {
        seed()
        val plan = decide(debit, choice)
        val p = plan.before.payments.single()
        val q = plan.before.debtPayments.single()
        assertEquals(P.UNKNOWN_REVIEW,p.interestAllocationType)
        assertEquals(P.UNKNOWN_REVIEW,q.interestAllocationType)
        assertEquals(p,repo.dao.getPaymentById(p.id))
        assertEquals(q,repo.dao.getDebtPaymentById(q.id))
        assertEquals(plan.before.transactions, plan.after.transactions)
        assertEquals(plan.before.accounts, plan.after.accounts)
        assertEquals(plan.before.borrowers, plan.after.borrowers)
        assertEquals(plan.before.debts, plan.after.debts)
        val (a,b) = when (choice) {
            InterestChoice.EARLIER -> first.toString() to last.toString()
            InterestChoice.CURRENT -> start to date
            InterestChoice.AHEAD -> start to ""
            InterestChoice.EXTRA -> "" to ""
        }
        engine.apply(plan,"personal")
        val actual = repo.dao.getPaymentById(p.id)!!
        val actualDebt = repo.dao.getDebtPaymentById(q.id)!!
        val wanted = if (debit) p else p.copy(interestAllocationType=choice.code,interestPeriodStartDate=a,interestPeriodEndDate=b)
        val wantedDebt = if (!debit) q else q.copy(interestAllocationType=choice.code,interestPeriodStartDate=a,interestPeriodEndDate=b)
        assertEquals(wanted,actual.copy(updatedAt=p.updatedAt))
        assertEquals(wantedDebt,actualDebt.copy(updatedAt=q.updatedAt))
        assertEquals(plan.before.accounts, repo.dao.getAllAccountsList().sortedBy { it.id })
        assertEquals(plan.before.transactions, repo.dao.getAllTransactionsList().sortedBy { it.id })
        val loanAfter = P.borrowerSnapshot(loan,listOf(actual))
        val debtAfter = P.debtSnapshot(debt,listOf(actualDebt))
        assertEquals(loan.amount,loanAfter.principalOutstanding,0.001)
        assertEquals(debt.amount,debtAfter.principalOutstanding,0.001)
        val total = if (debit) q.amount else p.amount
        val result = if (debit) debtAfter.interestBreakdown else loanAfter.interestBreakdown
        val before = if (debit) P.debtSnapshot(debt,listOf(q)).interestBreakdown else P.borrowerSnapshot(loan,listOf(p)).interestBreakdown
        assertEquals(total,before.unclearInterest,.001)
        assertEquals(0.0,result.unclearInterest,.001)
        assertEquals(total, result.totalInterestPaid,.001)
        assertEquals(if (choice==InterestChoice.EARLIER) total else 0.0,result.oldPeriodInterest,.001)
        assertEquals(if (choice==InterestChoice.EXTRA) total else 0.0,result.extraInterest,.001)
        val applied = if (choice==InterestChoice.CURRENT || choice==InterestChoice.AHEAD) total else 0.0
        assertEquals((before.due-applied).coerceAtLeast(0.0), result.due, .011)
        assertEquals((applied-before.due).coerceAtLeast(0.0),result.paidAhead,.011)
        assertTrue(runCatching { engine.apply(plan,"personal") }.isFailure)
        engine.apply(engine.recovery(),"personal")
        assertEquals(p,repo.dao.getPaymentById(p.id)!!.copy(updatedAt=p.updatedAt))
        assertEquals(q,repo.dao.getDebtPaymentById(q.id)!!.copy(updatedAt=q.updatedAt))
    }
    @Test fun earlierCollection() = checkChoice(false,InterestChoice.EARLIER)
    @Test fun currentCollection() = checkChoice(false,InterestChoice.CURRENT)
    @Test fun advanceCollection() = checkChoice(false,InterestChoice.AHEAD)
    @Test fun extraCollection() = checkChoice(false,InterestChoice.EXTRA)
    @Test fun earlierRepayment() = checkChoice(true,InterestChoice.EARLIER)
    @Test fun currentRepayment() = checkChoice(true,InterestChoice.CURRENT)
    @Test fun advanceRepayment() = checkChoice(true,InterestChoice.AHEAD)
    @Test fun extraRepayment() = checkChoice(true,InterestChoice.EXTRA)
    @Test fun lockedMonthStaysUnchanged() = runBlocking {
        seed()
        repo.closeMonth("personal",date.take(7))
        assertTrue(runCatching { decide(false, InterestChoice.CURRENT) }.isFailure)
        assertTrue(runCatching { decide(true, InterestChoice.AHEAD) }.isFailure)
        assertEquals(P.UNKNOWN_REVIEW,repo.dao.getPaymentById(received.id)!!.interestAllocationType)
    }
    @Test fun invalidDatesAndStaleReceiptsStayUnchanged() = runBlocking {
        seed()
        val row = repo.dao.getPaymentById(received.id)!!
        suspend fun attempt(payment:Payment, project:String, end:String) = engine.preview("Check") {
            reviewInterest(project,loan.id,start,payment,null,InterestChoice.EARLIER,first.toString(),end)
        }
        assertTrue(runCatching { attempt(row, "personal",LocalDate.parse(date).plusDays(1).toString()) }.isFailure)
        assertTrue(runCatching { attempt(row.copy(interest=88.0),"personal",last.toString()) }.isFailure)
        assertTrue(runCatching { attempt(row,"other",last.toString()) }.isFailure)
        assertEquals(row,repo.dao.getPaymentById(row.id))
    }

    @Test fun sameDayEndCanBeSavedAndRecoveredForBothBooks() = runBlocking {
        seed()
        for (debit in listOf(false,true)) {
            val p = repo.dao.getPaymentById(received.id)!!
            val q = repo.dao.getDebtPaymentById(repaid.id)!!
            val plan = engine.preview("Earlier period") {
                reviewInterest("personal", if (debit) debt.id else loan.id, start, p.takeUnless { debit },
                    q.takeIf { debit }, InterestChoice.EARLIER, start, date)
            }
            engine.apply(plan, "personal")
            val end = if (debit) repo.dao.getDebtPaymentById(q.id)!!.interestPeriodEndDate
                else repo.dao.getPaymentById(p.id)!!.interestPeriodEndDate
            assertEquals(date,end)
            assertEquals(plan.before.transactions,plan.after.transactions)
            assertEquals(plan.before.accounts,plan.after.accounts)
            engine.apply(engine.recovery(),"personal")
        }
    }

    @Test fun originalInterestThresholdAppliesToEachReceiptOnBothBooks() = runBlocking {
        seed()
        val p = repo.dao.getPaymentById(received.id)!!
        val q = repo.dao.getDebtPaymentById(repaid.id)!!
        val baseLoan = P.borrowerSnapshot(loan, emptyList()).interestDue
        val baseDebt = P.debtSnapshot(debt, emptyList()).interestDue
        for (amount in listOf(0.0, 0.01, 0.02, 1.0)) {
            val recognised = amount > 0.01
            val applied = if (recognised) amount else 0.0
            assertEquals(recognised, P.isUnclearInterestPayment(P.UNKNOWN_REVIEW, amount))
            assertEquals(recognised, P.isUnclearInterestPayment("", amount))
            assertEquals(recognised, P.isStaleCurrentPeriodInterest(P.CURRENT_PERIOD_INTEREST, amount, first.toString(), start))
            assertEquals(recognised, P.isCurrentPeriodInterestPayment(P.ADVANCE_INTEREST, amount, start, start))
            val a = p.copy(amount=amount, interest=amount)
            val b = q.copy(amount=amount, interest=amount)
            assertEquals(applied, P.borrowerSnapshot(loan, listOf(a)).interestBreakdown.unclearInterest, .0001)
            assertEquals(applied, P.debtSnapshot(debt, listOf(b)).interestBreakdown.unclearInterest, .0001)
            val pc = a.copy(interestAllocationType=P.CURRENT_PERIOD_INTEREST, interestPeriodStartDate=start)
            val qc = b.copy(interestAllocationType=P.CURRENT_PERIOD_INTEREST, interestPeriodStartDate=start)
            val collection = P.borrowerSnapshot(loan, listOf(pc))
            val repayment = P.debtSnapshot(debt, listOf(qc))
            assertEquals(baseLoan - applied, collection.interestDue, .0001)
            assertEquals(baseDebt - applied, repayment.interestDue, .0001)
            assertEquals(amount, collection.interestBreakdown.totalInterestPaid, .0001)
            assertEquals(amount, repayment.interestBreakdown.totalInterestPaid, .0001)
        }
    }

    @Test fun onePaisaDoesNotMoveTheHistoricalInterestCutoffOnEitherSide() {
        val after = LocalDate.parse(date).plusDays(1).toString()
        for ((amount, expected) in listOf(0.01 to start, 0.02 to after)) {
            val p = received.copy(amount=amount, interest=amount, interestAllocationType=P.OLD_PERIOD_INTEREST,
                interestPeriodStartDate=start, interestPeriodEndDate=date)
            val q = repaid.copy(amount=amount, interest=amount, interestAllocationType=P.OLD_PERIOD_INTEREST,
                interestPeriodStartDate=start, interestPeriodEndDate=date)
            assertEquals(expected, P.borrowerCurrentInterestStartDate(loan, listOf(p)))
            assertEquals(expected, P.debtCurrentInterestStartDate(debt, listOf(q)))
        }
    }

    @Test fun historicalPeriodDatesAndLimits() {
        val choice = InterestChoice.EARLIER
        val same = "2026-04-22"
        assertEquals("2025-04-22" to same,choice.dates(same,same,"2025-04-22",same))
        assertTrue(runCatching { choice.dates(same,same,same,"2026-04-21") }.isFailure)
        assertTrue(runCatching { choice.dates(same,same,same,"2026-04-23") }.isFailure)
        assertTrue(runCatching { InterestChoice.CURRENT.dates(same,"2026-04-21","","") }.isFailure)
    }

    @Test fun partialReceiptsAndAdvanceHaveDistinctBalances() {
        val begin = "2026-12-11"
        val day = "2026-12-25"
        val a=loan.copy(date=begin)
        val b=debt.copy(date=begin)
        val p=received.copy(date="2026-12-22",interestAllocationType=P.CURRENT_PERIOD_INTEREST,interestPeriodStartDate=begin)
        val q=repaid.copy(date="2026-12-22",interestAllocationType=P.ADVANCE_INTEREST,interestPeriodStartDate=begin)
        val parts=listOf(p,p.copy(id="second",date=day,amount=30.0,interest=30.0),
            p.copy(id="old",amount=81.0,interest=81.0,interestAllocationType=P.OLD_PERIOD_INTEREST,
                interestPeriodStartDate="2026-11-01",interestPeriodEndDate="2026-11-30"),
            p.copy(id="extra",amount=4.0,interest=4.0,interestAllocationType=P.EXTRA_INTEREST))
        val paid=P.borrowerSnapshot(a,parts,day)
        assertEquals(18.63,paid.interestDue,.0001)
        assertEquals(20000.0,paid.principalOutstanding,.0001)
        assertEquals(81.0,paid.interestBreakdown.oldPeriodInterest,.0001)
        assertEquals(4.0,paid.interestBreakdown.extraInterest,.0001)
        val credit=P.debtSnapshot(b,listOf(q),day)
        assertEquals(12000.0,credit.totalPayable,.0001)
        assertEquals(180.83,credit.interestBreakdown.paidAhead,.0001)
        assertEquals(0.0,credit.interestDue,.0001)
        val tomorrow=P.debtSnapshot(b,listOf(q),"2026-12-26")
        assertTrue(tomorrow.interestBreakdown.paidAhead in 176.86..176.91)
        assertEquals(12000.0,tomorrow.principalOutstanding,.0001)
    }

    @Test fun exactInterestEntryAndEditing() {
        val fmt = app.fynlo.logic.CurrencyFormatter
        assertEquals("98.63", fmt.paymentInput(98.63))
        assertEquals("0.01", fmt.paymentInput(.01))
        assertEquals("59.17", fmt.paymentInput(59.17))
        assertEquals("0.49", fmt.paymentInput(.49))
        for (x in listOf("","0.","98.63","0.01","1300")) assertTrue(fmt.validPaymentText(x))
        for (x in listOf("3.123","2.0.0","-1","NaN")) assertFalse(fmt.validPaymentText(x))
    }

    @Test fun largeOfflineBookRestoresClassificationsAndBalances() = runBlocking {
        seed()
        engine.apply(decide(false,InterestChoice.CURRENT),"personal")
        engine.apply(decide(true,InterestChoice.AHEAD),"personal")
        db.withTransaction {
            repeat(3000) { n ->
                val inflow = n%2 == 0
                repo.dao.insertTransaction(item.copy(id="example-$n",amount=1.0,desc="Example $n",
                    type=if(inflow) "Income" else "Expense",
                    toAcct=if(inflow) "Cash" else "",toAcctId=if(inflow) "cash" else "",
                    fromAcct=if(inflow) "" else "Cash",fromAcctId=if(inflow) "" else "cash"))
            }
        }
        val old = repo.dao.getAllTransactionsList().sortedBy { it.id }
        val accounts = repo.dao.getAllAccountsList()
        val p = repo.dao.getPaymentById(received.id)!!
        val q = repo.dao.getDebtPaymentById(repaid.id)!!
        val json = repo.getAllDataAsJson()
        repo.dao.deleteTransactionById("example-999")
        assertEquals(old.size-1,repo.dao.getAllTransactionsList().size)
        repo.restoreDataFromJson(json)
        assertEquals(old,repo.dao.getAllTransactionsList().sortedBy { it.id })
        assertEquals(accounts,repo.dao.getAllAccountsList())
        assertEquals(p,repo.dao.getPaymentById(p.id))
        assertEquals(q,repo.dao.getDebtPaymentById(q.id))
    }
}
