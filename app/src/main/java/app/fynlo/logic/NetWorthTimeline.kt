package app.fynlo.logic

import app.fynlo.data.model.NetWorthSnapshot
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** The monthly view samples the last actual save, never an assumed month end. */
internal data class NetWorthTimeline(
    val days: List<NetWorthSnapshot>,
    val months: List<NetWorthSnapshot>,
    val unverified: List<NetWorthSnapshot>,
) {
    companion object {
        fun from(rows: List<NetWorthSnapshot>, today: LocalDate): NetWorthTimeline {
            val (valid, other) = rows.partition(NetWorthHistoryPolicy::isTrusted)
            val days = valid.filter { it.date <= today.toString() }.sortedByDescending { it.date }
            return NetWorthTimeline(
                days = days,
                months = days.distinctBy { it.date.take(7) },
                unverified = other.sortedByDescending { it.date },
            )
        }
    }
}

// Subtract the amounts visible to the user, including when stored values have sub-paise fractions.
internal fun historyDifference(end: Double, start: Double): Double {
    fun money(value: Double) = BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP)
    return (money(end) - money(start)).toDouble()
}
