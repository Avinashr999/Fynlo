package app.fynlo.logic

import app.fynlo.data.model.NetWorthSnapshot
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class NetWorthTimelineTest {
    private val today = LocalDate.parse("2026-12-12")
    private fun saved(date: String, value: Double) = NetWorthSnapshot(
        date, value, value + 25.0, 25.0, createdAt = 1,
        captureSource = NetWorthHistoryPolicy.LIVE, sourceReference = "Ledger"
    )

    @Test fun `gaps compare actual dates without placeholders or unverified values`() {
        val latest = saved("2026-12-12", 100.08)
        val earlier = saved("2026-12-10", 120.07)
        val partial = saved("2026-12-11", 5000.0).copy(captureSource = "LEGACY")
        val result = NetWorthTimeline.from(listOf(earlier, partial, latest), today)
        assertEquals(listOf(latest, earlier), result.days)
        assertEquals(listOf(partial), result.unverified)
        assertEquals(-19.99, historyDifference(latest.netWorth, earlier.netWorth), 0.0001)
        assertNull(NetWorthHistoryPolicy.change(result.days, today.minusDays(1), today))
    }

    @Test fun `monthly uses last verified save and keeps actual dates across empty months and years`() {
        val first = saved("2025-12-29", 120.0).copy(captureSource = NetWorthHistoryPolicy.RECOVERED)
        val middle = saved("2026-11-28", 125.0)
        val last = saved("2026-12-10", 110.0)
        val invalid = saved("2026-11-30", 900.0).copy(totalAssets = 0.0)
        val result = NetWorthTimeline.from(listOf(
            invalid, last, first, saved("2026-11-03", 50.0), middle, saved("2026-12-15", 45.0)
        ), today)
        assertEquals(listOf(last, middle, first), result.months)
        assertEquals(4, result.days.size)
        assertEquals(listOf(invalid), result.unverified)
    }

    @Test fun `no verified history produces no growth values`() {
        val result = NetWorthTimeline.from(listOf(NetWorthSnapshot(date = "2026-11-01")), today)
        assertTrue(result.days.isEmpty())
        assertTrue(result.months.isEmpty())
        assertEquals(1, result.unverified.size)
    }

    @Test fun `changes agree with displayed paise for negative and sub-paise amounts`() {
        assertEquals(0.01, historyDifference(100.005, 100.004), 0.0001)
        assertEquals(-0.01, historyDifference(-10.005, -10.004), 0.0001)
        assertEquals(0.0, historyDifference(100.00000001, 100.0), 0.0)
    }
}
