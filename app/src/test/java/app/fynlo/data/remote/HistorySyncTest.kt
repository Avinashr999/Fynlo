package app.fynlo.data.remote

import app.fynlo.data.model.NetWorthSnapshot
import app.fynlo.logic.NetWorthHistoryPolicy
import org.junit.Assert.*
import org.junit.Test

class HistorySyncTest {
    private val row = NetWorthSnapshot("2026-12-23", 100.01, 150.01, 50.0, "personal",
        77L, NetWorthHistoryPolicy.LIVE, "complete", "original")

    @Test fun roundTripPreservesAmountsSourceAndOriginal() {
        val fields = mapOf("date" to row.date, "netWorth" to 100.01, "totalAssets" to 150.01,
            "totalLiabilities" to 50L, "projectId" to "personal", "createdAt" to 77L,
            "captureSource" to row.captureSource, "sourceReference" to "complete",
            "originalSnapshotJson" to "original")
        assertEquals(row, historyDocument(row.date, fields))
        assertThrows(IllegalArgumentException::class.java) { historyDocument("2026-12-22", fields) }
        assertThrows(IllegalArgumentException::class.java) { row.copy(netWorth = Double.NaN).historyKey() }
    }

    @Test fun restoreAndRetryKeepOneRecordPerDay() {
        val rows = (0..62).map { row.copy(date = java.time.LocalDate.parse(row.date).minusDays(it.toLong()).toString()) }
        val server = mutableMapOf<String, NetWorthSnapshot>()
        repeat(3) {
            for (item in rows) server[item.historyKey()] = preferredHistory(server[item.date], item)
            assertEquals(63, server.size)
            assertEquals(rows, server.values.toList())
        }
    }

    @Test fun trustedHistoryWinsInBothDirections() {
        val legacy = row.copy(createdAt = 99, captureSource = "LEGACY")
        val newer = row.copy(createdAt = 88, netWorth = 110.01, totalAssets = 160.01, originalSnapshotJson = "")
        assertEquals(row, preferredHistory(row, legacy))
        assertEquals(row, preferredHistory(legacy, row))
        assertEquals(newer.copy(originalSnapshotJson = "original"), preferredHistory(row, newer))
        assertEquals(preferredHistory(newer, row), preferredHistory(row, newer))
        assertFalse(NetWorthHistoryPolicy.isTrusted(preferredHistory(null, legacy)))
    }

    @Test fun crossLedgerOrAmbiguousReplacementIsBlocked() {
        assertThrows(IllegalStateException::class.java) { preferredHistory(row, row.copy(projectId = "parents")) }
        assertThrows(IllegalStateException::class.java) { preferredHistory(row, row.copy(sourceReference = "other")) }
        assertThrows(IllegalStateException::class.java) { preferredHistory(row, row.copy(originalSnapshotJson = "other")) }
    }
}
