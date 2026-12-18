package app.fynlo.logic

import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Payment
import org.junit.Assert.assertEquals
import org.junit.Test

class LoanCollectionsTest {
    private val loan = Borrower("one", "Example", amount = 1000000.0, rate = 18.0, date = "2026-11-05")
    private fun receipt(date: String, amount: Double) =
        Payment(date, loan.id, loan.name, date, "Interest Only", amount,
            interestAllocationType = "OLD_PERIOD_INTEREST")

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
}
