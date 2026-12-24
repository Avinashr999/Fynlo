package app.fynlo.logic

import app.fynlo.data.remote.digest
import java.time.LocalDate
import java.time.YearMonth

/** Preferences apply only to this agreement. A new due date starts a new review. */
data class LoanReminder(
    val key: String, val kind: String, val id: String, val name: String, val start: String,
    val principal: Double, val interest: Double, val due: LocalDate?, val invalidDate: Boolean,
    val overdue: Boolean, val recentInterest: List<LocalDate>, val monthly: Boolean,
    val verified: String?, val snoozedUntil: LocalDate?, val followUp: Boolean,
) {
    val needsAttention get() = invalidDate || (overdue && snoozedUntil == null) || followUp
    val noDate get() = due == null && !invalidDate

    companion object {
        const val LONG_TERM = "Verified — Long-term loan"
        const val OPEN_ENDED = "Verified — No fixed due date"

        internal fun create(
            project: String, kind: String, id: String, name: String, start: String, dueText: String,
            status: String, original: Double, rate: Double, principal: Double, interest: Double,
            interestDates: List<String>, day: LocalDate, choices: Map<String,String>,
            agreementDate: String = dueText,
        ): LoanReminder? {
            if (status.lowercase() in setOf("settled","cleared","writtenoff","closed") ||
                (principal < .005 && interest < .005) || start > day.toString()) return null
            val due = runCatching { LocalDate.parse(dueText) }.getOrNull()
            val invalid = due == null && dueText.isNotBlank()
            val late = due != null && due < day
            val key = digest(listOf(project,kind,id,start,agreementDate,original,rate).joinToString { it.toString().length.toString() + ":" + it })
            val choice = choices[key]
            val verified = choice?.substringBefore("|")?.takeIf { !invalid && (it == LONG_TERM || (it == OPEN_ENDED && due == null)) }
            val reminder = choice?.substringAfterLast("|")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val dates = interestDates.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
                .filter { it <= day }.sortedDescending()
            val months = dates.map { YearMonth.from(it) }.toSet()
            val month = YearMonth.from(day)
            val last = if (month in months) month else month.minusMonths(1)
            val monthly = (0L..2L).all { last.minusMonths(it) in months }
            return LoanReminder(key,kind,id,name,start,principal,interest,due,invalid,late,dates,monthly,
                verified,reminder?.takeIf { it > day },reminder != null && reminder <= day)
        }
    }
}
