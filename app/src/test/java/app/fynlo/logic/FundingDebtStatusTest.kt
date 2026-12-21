package app.fynlo.logic

import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment
import app.fynlo.data.model.Investment
import org.junit.Assert.*
import org.junit.Test

class FundingDebtStatusTest {
    private val debt = Debt("d", "Lender", amount = 10000.0, rate = 18.0, date = "2026-01-01")
    private val holding = Investment("i", "Site", "Business", invested = 10000.0, currentVal = 10000.0,
        date = debt.date, sourceType = "existing_debt", fundingSource = debt.name, linkedDebtId = debt.id)
    private val payment = DebtPayment("p", debt.id, debt.name, "2026-01-15", "Principal", debt.amount, principal = debt.amount)

    private fun status(i: Investment = holding, d: Debt = debt, payments: List<DebtPayment> = emptyList()) =
        MoneyTrail.investment(i, listOf(d.copy(id = "another"), d), emptyList(), emptyMap(), payments, "2026-02-01").fundingDebt

    @Test fun principalOnlyDoesNotClearRecordedInterest() {
        val result = status(d = debt.copy(paidPrincipal = debt.amount), payments = listOf(payment))!!
        assertEquals(debt.id, result.id)
        assertTrue(result.principalRepaid)
        assertTrue(result.balance.interestDue > 0)
        assertFalse(result.cleared)
    }

    @Test fun recordedInterestAloneKeepsFundingOpen() {
        val snapshot = InterestPolicy.debtSnapshot(debt, emptyList(), "2026-02-01")
        val result = FundingDebt(debt.id, snapshot.copy(
            principalOutstanding = 0.0, interestDue = 15041.09, totalPayable = 15041.09,
        ))
        assertTrue(result.principalRepaid)
        assertFalse(result.cleared)
    }

    @Test fun fullyPaidInterestFreeDebtClears() {
        assertTrue(status(holding.copy(sourceType = "new_loan"), debt.copy(rate = 0.0, paidPrincipal = debt.amount), listOf(payment))!!.cleared)
    }

    @Test fun onePaiseRemainsOutstanding() {
        val result = status(d = debt.copy(rate = 0.0, paidPrincipal = 9999.99),
            payments = listOf(payment.copy(amount = 9999.99, principal = 9999.99)))!!
        assertFalse(result.principalRepaid)
        assertFalse(result.cleared)
    }

    @Test fun neverGuessFromLenderName() {
        assertNull(status(holding.copy(linkedDebtId = "")))
        assertNull(status(holding.copy(linkedDebtId = "deleted")))
        assertNull(status(holding.copy(projectId = "other")))
        assertNull(status(holding.copy(sourceType = "account")))
    }

    @Test fun futureAndUnrelatedPaymentsAreExcluded() {
        val result = status(payments = listOf(payment.copy(date = "2026-03-01"), payment.copy(debtId = "another")))!!
        assertEquals(debt.amount, result.balance.principalOutstanding, 0.001)
    }
}
