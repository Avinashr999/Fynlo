package app.fynlo.logic

import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Payment
import org.junit.Assert.assertEquals
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class LoanCollectionsTest {
    private val loan = Borrower("one", "Example", amount = 1000000.0, rate = 18.0, date = "2026-11-05")
    private fun receipt(date: String, amount: Double) =
        Payment(date, loan.id, loan.name, date, "Interest Only", amount,
            interestAllocationType = "OLD_PERIOD_INTEREST")

    @Test fun statementStatusUsesOutstandingEvenWhenInterestMatchesPrincipal() {
        val b = loan.copy(amount = 60000.0, paid = 60000.0)
        val rows = listOf("2026-08-19", "2026-09-26", "2026-10-14", "2026-11-20").map { receipt(it, 15000.0) }
        val history = StatementHistory(rows, today = java.time.LocalDate.parse("2026-12-01"))
        val t = history.totals(b)
        assertEquals(60000.0, t.lifetime, 0.001)
        assertEquals(15000.0, t.period, 0.001)
        assertEquals(0.0, t.principal, 0.001)
        assertEquals(60000.0, t.interest, 0.001)
        assertEquals("Active", t.status)
        org.junit.Assert.assertTrue(ExportUtility.generateCSV(emptyList(), listOf(b), emptyList(), history).contains(t.csv()))
    }

    @Test fun rolloverKeepsEarlierReceiptsAndIgnoresOtherLoansAndFuturePayments() {
        val rows = listOf("2026-08-19", "2026-09-26", "2026-10-14", "2026-11-20")
            .map { receipt(it, 15000.0) }.toMutableList()
        rows[0] = rows[0].copy(type = "Both", principal = 8095.90, interest = 6904.10)
        rows += receipt("2026-11-21", 900.0).copy(loanId = "another")
        rows += receipt("2027-01-01", 100.0)
        val original = rows.toList()
        assertEquals(LoanCollections(60000.0, 15000.0), LoanCollections.calculate(loan, rows, "2026-12-18"))
        assertEquals(original, rows)
    }

    @Test fun receiptOnStartDateCountsOnceEvenForPreviousAllocation() {
        val rows = listOf(receipt("2026-06-30", 137162.0), receipt("2026-08-03", 30378.0),
            receipt("2026-09-03", 30378.0), receipt("2026-10-04", 29000.0),
            receipt("2026-11-09", 28000.0), receipt("2026-12-01", 28000.0))
        assertEquals(LoanCollections(282918.0, 28000.0),
            LoanCollections.calculate(loan.copy(date = "2026-12-01"), rows, "2026-12-01"))
        assertEquals(LoanCollections(282918.0, 0.0),
            LoanCollections.calculate(loan.copy(date = "2026-12-02"), rows, "2026-12-18"))
    }

    @Test fun noReceiptsMeansZeroEvenIfCachedPaidIsStale() {
        assertEquals(LoanCollections(0.0, 0.0),
            LoanCollections.calculate(loan.copy(paid = 99.0), emptyList(), "2026-12-18"))
    }

    @Test fun reportingCutoffIsReversibleAndCannotMoveInterestOrPrincipal() {
        val date = "2026-12-21"
        val payments = listOf(
            receipt("2026-10-14", 15000.0),
            receipt("2026-11-20", 15000.0).copy(type = "Both", principal = 10000.0, interest = 5000.0),
            receipt("2026-12-18", 15000.0).copy(interestPeriodStartDate = "2026-11-05",
                interestPeriodEndDate = "2026-12-04", interest = 15000.0)
        )
        val original = payments.map { it.copy() }
        val before = InterestPolicy.borrowerSnapshot(loan, payments, date)
        val first = LoanCollections.calculate(loan, payments, date)
        assertEquals(LoanCollections(45000.0, 30000.0), first)
        assertEquals(LoanCollections(45000.0, 15000.0),
            LoanCollections.calculate(loan, payments, date, "2026-12-18"))
        assertEquals(LoanCollections(45000.0, 0.0),
            LoanCollections.calculate(loan, payments, date, "2026-12-19"))
        assertEquals(LoanCollections(45000.0, 45000.0),
            LoanCollections.calculate(loan, payments, date, "2026-10-01"))
        assertEquals(first, LoanCollections.calculate(loan, payments, date, loan.date))
        assertEquals("2026-11-05", loan.date)
        assertEquals(original, payments)
        assertEquals(before, InterestPolicy.borrowerSnapshot(loan, payments, date))
    }

    @Test fun onlyTheSelectedLoanInTheSelectedProjectChanges() {
        val today = java.time.LocalDate.parse("2026-12-21")
        val saved = mapOf(LoanCollections.preferenceKey(loan) to "2026-12-01")
        assertEquals("2026-12-01", LoanCollections.startFor(loan, saved, today))
        assertEquals(loan.date, LoanCollections.startFor(loan.copy(id = "second"), saved, today))
        assertEquals(loan.date, LoanCollections.startFor(loan.copy(projectId = "family"), saved, today))
        assertEquals(loan.date, LoanCollections.startFor(loan, emptyMap(), today))
    }

    @Test fun invalidCutoffsNeverReplaceUncertainLoanDates() {
        val today = java.time.LocalDate.parse("2026-12-21")
        val legacy = loan.copy(date = "unknown")
        for (value in listOf("2026-02-30", "2026-12-22", "", "not a date")) {
            val saved = mapOf(LoanCollections.preferenceKey(legacy) to value)
            assertEquals("unknown", LoanCollections.startFor(legacy, saved, today))
        }
    }
}
