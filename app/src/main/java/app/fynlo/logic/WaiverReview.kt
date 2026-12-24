package app.fynlo.logic

import app.fynlo.data.model.AuditEvent
import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Debt
import app.fynlo.data.remote.digest

// Tie acknowledgement to a specific waiver and its terms, independent of daily accrual.
@ConsistentCopyVisibility
data class WaiverReview private constructor(
    val project: String, val kind: String, val id: String, val name: String,
    val amount: Double, val date: String, val fingerprint: String,
) {
    internal fun matches(event: AuditEvent) =
        event.action == ACTION && event.entityType == kind && event.entityId == id &&
            event.projectId == project && event.afterValue == fingerprint

    internal fun confirmation(): AuditEvent {
        require(amount.isFinite() && amount > 0 && id.isNotBlank())
        return AuditEvent(
            id = Ids.newId(), action = ACTION, entityType = kind, entityId = id,
            projectId = project, title = "Verified — Intentional waiver · " + name.take(70),
            afterValue = fingerprint, reason = "Interest waiver of " + amount.toBigDecimal().toPlainString() +
                " confirmed for " + kind + " dated " + date + ". No balance change.",
        )
    }

    companion object {
        const val ACTION = "VERIFY_INTEREST_WAIVER"
        fun of(row: Borrower) = with(row) {
            WaiverReview(projectId.ifBlank { "personal" }, "loan", id, name, interestWaived, date,
                key(interestWaived, date, interestBoundary, amount, rate, intType, stopsInterest,
                    compoundFrequency, defaultDate, frozenInterest, createdAt))
        }
        fun of(row: Debt) = with(row) {
            WaiverReview(projectId.ifBlank { "personal" }, "debt", id, name, interestWaived, date,
                key(interestWaived, date, due, amount, rate, intType, stopInterestAfterDue,
                    compoundFrequency, createdAt))
        }
        private fun key(vararg fields: Any) = "waiver-v1-" + digest(fields.joinToString { it.toString().length.toString() + ":" + it })
    }
}
