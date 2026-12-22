package app.fynlo.logic

import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Payment
import java.time.LocalDate

/** Cash received for one loan. The current period is part of the lifetime total.
 * Payment dates determine inclusion even when the allocation refers to an older period.
 * Never use these reporting totals to rebuild principal or interest.
 */
data class LoanCollections(val lifetime: Double, val currentPeriod: Double) {
    companion object {
        // This is a local report filter. Never copy it into Borrower.date or a payment allocation.
        fun preferenceKey(loan: Borrower): String {
            val project = loan.projectId.ifBlank { "personal" }
            return "${project.length}:$project:${loan.id}"
        }

        fun validStart(value: String, today: LocalDate): Boolean =
            runCatching { LocalDate.parse(value) <= today }.getOrDefault(false)

        fun startFor(loan: Borrower, starts: Map<String, String>, today: LocalDate): String =
            starts[preferenceKey(loan)]?.takeIf { validStart(it, today) } ?: loan.date

        fun calculate(
            loan: Borrower,
            payments: List<Payment>,
            asOf: String = LocalDate.now().toString(),
            periodStart: String = loan.date,
        ): LoanCollections {
            var lifetime = 0.0
            var current = 0.0
            for (payment in payments) {
                if (payment.loanId != loan.id || payment.date > asOf) continue
                lifetime += payment.amount
                if (payment.date >= periodStart) current += payment.amount
            }
            return LoanCollections(lifetime, current)
        }
    }
}
