package app.fynlo.logic

import app.fynlo.data.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MoneyFlowReportTest {
    private val accounts = listOf(Account("a", "Business Investment", "Cash", 0.0),
        Account("b", "HDFC", "Bank", 30378.0))
    private val day = "2026-09-03"
    private val borrower = Borrower("loan", "Borrower", amount = 100000.0, rate = 0.0,
        date = "2026-01-01", paid = 60756.0)
    private val receipt = Transaction("r", day, "Income", 30378.0, toAcct = "Previous name",
        toAcctId = "a", category = "Loan Repayment", ref = borrower.id)
    private val transfer = Transaction("t", day, "Transfer", 30378.0, fromAcctId = "a",
        toAcctId = "b", category = "Account Transfer")
    private val payment = Payment("p", borrower.id, borrower.name, day, "Both", 30378.0)

    private fun example() = MoneyFlowReport.build(listOf(receipt, transfer), accounts,
        listOf(borrower), payments = listOf(payment))

    @Test fun receiptThenTransferIsOneInflowEvenIfLoanDateChanges() {
        val report = example()
        assertEquals(listOf(FlowType.LOAN_RECEIPT, FlowType.TRANSFER), report.entries.map { it.flowType })
        assertTrue(report.entries.all { it.date == day && it.review.isEmpty() })
        assertEquals(30378.0, report.totalIn, 0.001)
        assertEquals(0.0, report.totalOut, 0.001)
        assertEquals(30378.0, report.net, 0.001)
        assertEquals(AccountMovement("Business Investment", 30378.0, 30378.0), report.accounts.first())
        assertEquals(AccountMovement("HDFC", 30378.0, 0.0), report.accounts.last())
        val changed = MoneyFlowReport.build(listOf(receipt, transfer), accounts,
            listOf(borrower.copy(date = "2026-12-01")), payments = listOf(payment))
        assertEquals(report, changed)
    }

    @Test fun equalAmountsWithDistinctIdsSurviveAndRepeatedIdsDoNotMultiply() {
        val report = MoneyFlowReport.build(listOf(receipt, receipt, receipt.copy(id = "r2")), accounts,
            listOf(borrower), payments = listOf(payment, payment.copy(id = "p2")))
        assertEquals(2, report.entries.size)
        assertTrue(report.entries.none { it.review.isNotEmpty() })
        assertEquals(60756.0, report.totalIn, 0.001)
    }

    @Test fun missingHistoryIsFlaggedWithoutInventingCash() {
        val report = MoneyFlowReport.build(emptyList(), accounts, listOf(borrower), payments = listOf(payment))
        assertTrue(report.entries.isEmpty())
        assertTrue(report.unlinked.any { day in it })
        assertEquals(0.0, report.net, 0.001)
        val unlinked = MoneyFlowReport.build(listOf(receipt.copy(ref = "")), accounts)
        assertTrue(unlinked.entries.single().review.contains("Unlinked"))
        assertEquals(30378.0, unlinked.totalIn, 0.001)
    }

    @Test fun wrongProjectOrDateDoesNotResolveAReceipt() {
        for (other in listOf(payment.copy(projectId = "other"), payment.copy(date = "2026-08-03"),
            payment.copy(loanId = "other"), payment.copy(amount = 30378.01))) {
            val report = MoneyFlowReport.build(listOf(receipt), accounts, listOf(borrower), payments = listOf(other))
            assertTrue(report.entries.single().review.isNotBlank())
            assertEquals(30378.0, report.totalIn, 0.001)
        }
    }

    @Test fun debtInterestJournalAndCorrectionsDoNotIncreaseOutflow() {
        val debt = Debt("d", "Lender", amount = 50000.0, rate = 12.0, date = "2026-01-01", paid = 30378.0)
        val paid = DebtPayment("dp", debt.id, debt.name, day, "Both", 30378.0)
        val row = Transaction("debit", day, "Expense", paid.amount, fromAcctId = "b",
            category = "Debt Repayment", ref = debt.id)
        val report = MoneyFlowReport.build(listOf(row,
            row.copy(id = "interest", category = "Interest Expense", amount = 378.0, tags = "auto, JOURNAL_ONLY"),
            row.copy(id = "info", type = "Info"), row.copy(id = "adj", category = "Balance Correction")),
            accounts, debts = listOf(debt), debtPayments = listOf(paid))
        assertEquals(listOf(FlowType.DEBT_REPAY, FlowType.CORRECTION), report.entries.map { it.flowType })
        assertEquals(30378.0, report.totalOut, 0.001)
        assertEquals(30378.0, report.accounts.first().outgoing, 0.001)
    }

    @Test fun financingStaysSeparateFromOperatingIncomeAndExpense() {
        val lend = Transaction("l", day, "Expense", 100000.0, fromAcctId = "a",
            category = "Lending", ref = borrower.id)
        val report = MoneyFlowReport.build(listOf(lend, lend.copy(id = "inv", category = "Investment", amount = 250.25),
            receipt.copy(category = "Investment Returns", amount = 50.20)), accounts, listOf(borrower.copy(paid = 0.0)))
        assertEquals(100000.0, report.lentOut, 0.001)
        assertEquals(100250.25, report.totalOut, 0.001)
        assertEquals(-100200.05, report.net, 0.001)
        assertTrue(report.entries.none { it.flowType in setOf(FlowType.INCOME, FlowType.EXPENSE) })
    }

    @Test fun csvUsesTheSameReport() {
        val report = example()
        val csv = ExportUtility.generateMoneyFlowCSV(report)
        assertEquals(1, csv.lines().count { ",LOAN_RECEIPT," in it })
        assertEquals(1, csv.lines().count { ",TRANSFER," in it })
        assertTrue(csv.contains("Total Inflow,30378.00"))
        assertTrue(csv.contains("Total Outflow,0.00"))
        assertTrue(csv.contains("Net Flow,30378.00"))
    }
}
