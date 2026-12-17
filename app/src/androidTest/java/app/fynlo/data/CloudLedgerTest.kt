package app.fynlo.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.fynlo.data.local.FynloDatabase
import app.fynlo.data.model.*
import app.fynlo.data.remote.FirestoreRepository
import app.fynlo.data.remote.SyncManager
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class CloudLedgerTest {
    private val today = LocalDate.now().toString()
    private val cash = "QA Cash"
    private fun scenario(block: suspend FinanceRepository.() -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, FynloDatabase::class.java).build()
        try {
            val repo = FinanceRepository(db.dao(), db, FirestoreRepository(""), SyncManager("", db.dao()))
            repo.insertAccount(Account("a", cash, "Cash", 0.0))
            repo.insertTransaction(Transaction("initial", today, "Income", 1000.0, toAcct=cash, category="Salary"))
            repo.balance(1000.0)
            repo.block()
        } finally { db.close() }
    }

    private suspend fun FinanceRepository.balance(expected: Double, id: String = "a") {
        assertEquals(expected, dao.getAccountById(id)!!.balance, 0.00001)
    }

    @Test fun expenseTransferAndReversal() = scenario {
        val expense = Transaction("e", today, "Expense", 125.0, fromAcct=cash, category="Food")
        insertTransaction(expense)
        balance(875.0)
        insertAccount(Account("b","QA Bank","Bank",0.0))
        insertTransaction(Transaction("x",today,"Transfer",100.25,fromAcct=cash,toAcct="QA Bank",category="Transfer"))
        balance(774.75)
        balance(100.25,"b")
        deleteTransaction(dao.getTransactionById("e")!!)
        balance(899.75)
        deleteTransaction(dao.getTransactionById("x")!!)
        balance(1000.0)
        balance(0.0,"b")
    }

    @Test fun repaymentReplayAndRecalculation() = scenario {
        insertBorrowerWithSource(Borrower("l","QA Loan",amount=400.0,rate=0.0,date=today), cash)
        balance(600.0)
        val p = Payment("p","l","QA Loan",today,"Principal Only",150.0,principal=150.0)
        repeat(2) { insertPaymentWithDest(p,cash) }
        balance(750.0)
        assertEquals(150.0, dao.getBorrowerById("l")!!.paidPrincipal, 0.001)
        recalculateAllBalances()
        balance(750.0)
        assertEquals(150.0, dao.getBorrowerById("l")!!.paid, 0.001)
    }

    @Test fun borrowedDebtAndRepayment() = scenario {
        insertDebtWithDestination(Debt("d","QA Debt",amount=300.0,rate=0.0,date=today),cash)
        balance(1300.0)
        val p = DebtPayment("dp","d","QA Debt",today,"Principal Only",100.0,principal=100.0)
        repeat(2) { insertDebtPaymentWithSource(p,cash) }
        balance(1200.0)
        assertEquals(100.0,dao.getDebtById("d")!!.paidPrincipal,0.001)
    }

    private fun holding() = Investment("i","QA Fund","Gold",invested=400.0,currentVal=400.0,date=today)

    @Test fun valuationAndPartialWithdrawal() = scenario {
        insertInvestmentFundedByAccount(holding(),cash)
        balance(600.0)
        addValuation(InvestmentValuation("v","i",today,500.0))
        val current = dao.getInvestmentById("i")!!
        assertEquals(500.0,current.currentVal,0.001)
        withdrawFromInvestment(current,125.0,cash)
        balance(725.0)
        val remaining = dao.getInvestmentById("i")!!
        assertEquals(375.0,remaining.currentVal,0.001)
        assertEquals(25.0,remaining.realized,0.001)
        assertEquals(100.0,remaining.totalGain,0.001)
        assertTrue(runCatching { withdrawFromInvestment(remaining,376.0,cash) }.isFailure)
        balance(725.0)
    }

    @Test fun negativeInvestmentMustNotCreditCash() = scenario {
        val invalid = holding().copy(invested = -400.0)
        val result = runCatching { insertInvestmentFundedByAccount(invalid,cash) }
        balance(1000.0)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertNull(dao.getInvestmentById("i"))
    }

    @Test fun negativeLoanMustNotCreditCash() = scenario {
        val result = runCatching { insertBorrowerWithSource(Borrower("l","QA",amount=-50.0,rate=0.0,date=today),cash) }
        balance(1000.0)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertNull(dao.getBorrowerById("l"))
    }

    @Test fun negativeDebtMustNotDebitCash() = scenario {
        val result = runCatching { insertDebtWithDestination(Debt("d","QA",amount=-50.0,rate=0.0,date=today),cash) }
        balance(1000.0)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertNull(dao.getDebtById("d"))
    }
    @Test fun recurringEntryCannotUseAnotherLedgerAndRunsOnce() = scenario {
        insertAccount(Account("other",cash,"Cash",500.0,projectId="shop"))
        insertRecurringTransaction(RecurringTransaction("r","Rent",frequency="Daily",amount=25.0,category="Rent",fromAcct=cash,projectId="shop"))
        val template = dao.getAllRecurringTransactionsOnce().single()
        assertEquals("other",template.fromAcctId)
        assertTrue(postScheduledEntry(template,today))
        assertFalse(postScheduledEntry(template,today))
        balance(475.0,"other")
        balance(1000.0)
    }

    @Test fun budgetsGoalsAndPeopleRoundTrip() = scenario {
        insertBudget(Budget("Food",500.0))
        insertGoal(Goal("g","Reserve",2000.0,savedAmount=200.0))
        insertPerson(Person("person","QA Contact"))
        val b = dao.getAllBudgets().first().single()
        val g = dao.getAllGoals().first().single()
        val person = dao.getAllPeople().first().single()
        assertEquals(500.0,b.limitAmount,0.001)
        assertEquals(200.0,g.savedAmount,0.001)
        assertEquals("QA Contact",person.name)
        deleteBudget(b)
        deleteGoal(g)
        deletePerson(person)
        assertTrue(dao.getAllBudgets().first().isEmpty())
        assertTrue(dao.getAllGoals().first().isEmpty())
        assertTrue(dao.getAllPeople().first().isEmpty())
        balance(1000.0)
    }

    @Test fun netWorthExcludesOtherProjectsAndCountsLoanOnce() = scenario {
        insertAccount(Account("other","Foreign","Cash",500.0,projectId="shop"))
        insertBorrowerWithSource(Borrower("l","QA Loan",amount=100.0,rate=0.0,date=today),cash)
        insertDebtWithDestination(Debt("d","QA Debt",amount=300.0,rate=0.0,date=today),cash)
        insertInvestmentFundedByAccount(holding(),cash)
        addValuation(InvestmentValuation("v","i",today,500.0))
        balance(800.0)
        assertEquals(1100.0,captureNetWorthSnapshot("personal",today).netWorth,0.001)
    }
}
