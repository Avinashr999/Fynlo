package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.*
import java.time.LocalDate

internal suspend fun FinanceRepository.previewSingleRestore(row: Transaction) {
    requireOpenPreview(row.date, row.projectId)
    require(row.restorable() && !row.isLinkedFunding() && dao.getTransactionById(row.id) == null) {
        "Restore a missing standalone entry only. Use the original workflow for linked entries."
    }
    fun invalid(): Nothing = error("The original account is missing or renamed. Review the account first.")
    suspend fun verify(name: String, id: String) {
        if (id.isBlank() || name.isBlank()) invalid()
        val account = dao.requireAccount(name, row.projectId, id)
        if (account.name != name || account.id != id) invalid()
    }
    if (!row.type.equals("Income",true)) verify(row.fromAcct, row.fromAcctId)
    if (!row.type.equals("Expense",true)) verify(row.toAcct, row.toAcctId)
    require(!row.type.equals("Transfer",true) || row.fromAcctId != row.toAcctId)
    insertReviewedTransaction(row, emptySet())
}

// A dated acknowledgement records the user's evidence. It must never post cash,
// reset the accrual date, forgive interest or reopen a closed loan.
internal suspend fun FinanceRepository.previewLoanReview(
    loan: Borrower, date: String, payment: Payment?, reason: String,
) {
    requireOpenPreview(date, loan.projectId)
    require(dao.getBorrowerById(loan.id) == loan && reason.isNotBlank())
    val day = LocalDate.parse(date)
    val renewal = payment == null
    val action = if (renewal) "RENEWAL" else "SETTLED_THROUGH"
    if (payment != null) {
        require(dao.getPaymentById(payment.id) == payment && payment.loanId == loan.id &&
            payment.projectId == loan.projectId && InterestPolicy.paymentInterestAmount(payment) > 0 &&
            !day.isAfter(LocalDate.parse(payment.date))) { "Check the receipt and covered date." }
        val rows = dao.getSnapshotPayments().filter { it.loanId == loan.id && it.projectId == loan.projectId && it.date <= payment.date }
        require(date >= loan.date && InterestPolicy.borrowerSnapshot(loan, rows, payment.date).interestDue < .005) {
            "Recorded interest was still outstanding or this predates the current loan. Review the payment first."
        }
    } else require(date >= loan.date)
    val prior = dao.getAllAuditEventsOnce().filter { it.entityType == "loan_review" && it.entityId == loan.id &&
        it.projectId == loan.projectId && it.action == action }
    require(prior.none { it.afterValue == date || (payment != null && it.beforeValue == payment.id) }) {
        "Already recorded for this date or receipt."
    }
    val title = if (renewal) "Renewal on $date" else "Interest settled through $date"
    dao.insertAuditEvent(AuditEvent(id = Ids.newId(), action = action, entityType = "loan_review",
        entityId = loan.id, title = loan.name + " · " + title, reason = reason.trim(),
        beforeValue = payment?.id.orEmpty(), afterValue = date, projectId = loan.projectId))
}
