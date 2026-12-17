package app.fynlo.logic

import app.fynlo.data.model.RecurringTransaction
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.TemporalAdjusters

object RecurringSchedule {
    private val legacy = DateTimeFormatter.ofPattern("dd-MM-uuuu").withResolverStyle(ResolverStyle.STRICT)

    private fun lastDate(raw: String): LocalDate? =
        runCatching { LocalDate.parse(raw) }.getOrNull()
            ?: runCatching { LocalDate.parse(raw, legacy) }.getOrNull()

    fun next(entry: RecurringTransaction, today: LocalDate): LocalDate {
        val last = lastDate(entry.lastRun)
        val start = if (last != null && !last.isBefore(today)) last.plusDays(1) else today
        fun target(month: LocalDate) = month.withDayOfMonth(entry.dayOfMonth.coerceIn(1, month.lengthOfMonth()))
        return when (entry.frequency) {
            "Daily" -> start
            "Weekly" -> start.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
            "Yearly" -> {
                val jan = start.withDayOfYear(1)
                target(jan).takeUnless { it.isBefore(start) } ?: target(jan.plusYears(1))
            }
            else -> target(start).takeUnless { it.isBefore(start) } ?: target(start.plusMonths(1))
        }
    }

    fun due(entry: RecurringTransaction, today: LocalDate): Boolean =
        entry.isActive && entry.amount.isFinite() && entry.amount > 0 &&
            entry.frequency in setOf("Daily", "Weekly", "Monthly", "Yearly") &&
            (entry.lastRun.isBlank() || lastDate(entry.lastRun) != null) && next(entry, today) == today
}
