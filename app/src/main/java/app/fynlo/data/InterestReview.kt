package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.InterestPolicy as P
import java.time.LocalDate

internal enum class InterestChoice(val code: String, val label: String, val explanation: String) {
    EARLIER(P.OLD_PERIOD_INTEREST, "Earlier period", "Mark interest settled through the end date you choose."),
    CURRENT(P.CURRENT_PERIOD_INTEREST, "Current period", "Reduce outstanding interest. Any surplus carries forward."),
    AHEAD(P.ADVANCE_INTEREST, "Paid ahead", "Cover interest due first. Only the surplus becomes credit."),
    EXTRA(P.EXTRA_INTEREST, "Extra interest", "Record separately. Interest due stays the same.");

    fun dates(start: String, paid: String, from: String, to: String): Pair<String, String> {
        val payment = LocalDate.parse(paid)
        if (this == EARLIER) {
            require(LocalDate.parse(from) <= LocalDate.parse(to) && LocalDate.parse(to) <= payment) {
                "Use a start date on or before the end date. The end date cannot be after payment."
            }
            return from to to
        }
        if (this != EXTRA) require(payment >= LocalDate.parse(start)) { "Payment predates the current period." }
        return P.periodRangeFor(code, start, paid)
    }
}

// CorrectionEngine runs this in its rollback-only preview. On approval it verifies
// the snapshot and the local backup before committing the single changed row.
internal suspend fun FinanceRepository.reviewInterest(
    project: String, owner: String, start: String, loan: Payment?, debt: DebtPayment?,
    choice: InterestChoice, from: String, to: String,
) {
    require((loan == null) != (debt == null))
    val paid = loan?.date ?: requireNotNull(debt).date
    requireOpenPreview(paid, project)
    val (first, last) = choice.dates(start, paid, from, to)
    fun validate(code: String, part: Double, previous: String) {
        require(P.isUnclearInterestPayment(code, part) || P.isStaleCurrentPeriodInterest(code, part, previous, start)) {
            "This interest has already been assigned."
        }
    }
    val stale = "The entry changed. Reopen the payment."
    if (loan != null) {
        val b = requireNotNull(dao.getBorrowerById(owner))
        require(b.projectId == project && loan.projectId == project && loan.loanId == owner &&
            dao.getPaymentById(loan.id) == loan && P.borrowerCurrentInterestStartDate(b, dao.getPaymentsForLoanOnce(owner)) == start) { stale }
        validate(loan.interestAllocationType, P.paymentInterestAmount(loan), loan.interestPeriodStartDate)
        dao.insertPayment(loan.copy(interestAllocationType = choice.code,
            interestPeriodStartDate = first, interestPeriodEndDate = last))
    } else {
        val row = requireNotNull(debt)
        val d = requireNotNull(dao.getDebtById(owner))
        require(d.projectId == project && row.projectId == project && row.debtId == owner &&
            dao.getDebtPaymentById(row.id) == row && P.debtCurrentInterestStartDate(d, dao.getDebtPaymentsForDebtOnce(owner)) == start) { stale }
        validate(row.interestAllocationType, P.debtPaymentInterestAmount(row), row.interestPeriodStartDate)
        dao.insertDebtPayment(row.copy(interestAllocationType = choice.code,
            interestPeriodStartDate = first, interestPeriodEndDate = last))
    }
}
