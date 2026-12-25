package app.fynlo.data.remote

import app.fynlo.data.model.NetWorthSnapshot
import app.fynlo.logic.NetWorthHistoryPolicy
import org.junit.Assert.*
import org.junit.Test

class LedgerHistorySyncTest {
    private val p = NetWorthSnapshot("2026-12-23", 100.01, 150.01, 50.0, "personal",
        77L, NetWorthHistoryPolicy.LIVE, "p", "original-p")
    private val b = p.copy(projectId = "business", netWorth = 500.02, totalAssets = 550.02,
        sourceReference = "b", originalSnapshotJson = "original-b")

    @Test fun personalAlreadyOnServerDoesNotSuppressBusiness() {
        for (order in listOf(listOf(b,p),listOf(p,b))) {
            assertEquals(HistoryChanges(emptyList(),listOf(b)), historyChanges(mapOf(p.date to p),order))
            assertEquals(HistoryChanges(emptyList(),listOf(p)), historyChanges(mapOf(b.historyKey() to b),order))
        }
    }

    @Test fun sameDayDownloadAndUploadInOppositeDirections() {
        val fresh = b.copy(createdAt = 105L)
        val remote = p.copy(createdAt = 92L)
        val server = mapOf(b.historyKey() to b, p.date to remote)
        assertEquals(HistoryChanges(listOf(remote),listOf(fresh)),historyChanges(server,listOf(p,fresh)))
        assertEquals(mapOf(b.historyKey() to fresh), historyWrites(server,listOf(fresh)))
    }

    @Test fun occupiedDateNeverOverwrittenByPersonal() {
        val server = mutableMapOf(b.date to b)
        val next = b.copy(createdAt = 88L)
        server.putAll(historyWrites(server,listOf(p,next)))
        assertEquals(mapOf(b.date to next,p.scopedHistoryKey() to p),server)
        assertEquals(HistoryChanges(emptyList(),emptyList()),historyChanges(server,listOf(next,p)))
        assertTrue(historyWrites(server,listOf(p,next)).isEmpty())
        assertEquals(setOf(next,p),historyChanges(server,emptyList()).incoming.toSet())
    }

    @Test fun duplicateLegacyAndScopedRecordsDoNotCreateExtraRoomRows() {
        val newer = b.copy(createdAt = 120L, originalSnapshotJson = "")
        val server = mapOf(b.date to b,b.historyKey() to newer,p.scopedHistoryKey() to p)
        val expected = listOf(b.copy(createdAt = 120L),p)
        assertEquals(expected,historyChanges(server,emptyList()).incoming)
        assertTrue(historyWrites(server,expected).isEmpty())
        assertEquals(HistoryChanges(emptyList(),emptyList()),historyChanges(server,expected))
    }

    @Test fun retryAfterConcurrentWriteKeepsNewerAndOriginal() {
        val concurrent = b.copy(createdAt = 101L)
        val stale = b.copy(createdAt = 90L,originalSnapshotJson = "")
        val server = mapOf(p.date to p,b.historyKey() to concurrent)
        assertTrue(historyWrites(server,listOf(stale)).isEmpty())
        assertEquals(listOf(concurrent), historyChanges(server,listOf(p,stale)).incoming)
    }

    @Test fun logicalAliasesWithAmbiguousAmountsOrOriginalsFailClosed() {
        for (bad in listOf(b.copy(netWorth=1.0,totalAssets=51.0),b.copy(originalSnapshotJson="conflict"))) {
            val duplicate = mapOf(b.date to bad,b.historyKey() to b)
            assertThrows(IllegalStateException::class.java) { historyChanges(duplicate,listOf(p)) }
            assertThrows(IllegalStateException::class.java) { historyWrites(duplicate,listOf(b)) }
        }
    }

    @Test fun legacyBlankPersonalAndExplicitPersonalShareOneKey() {
        val fields = mapOf("date" to p.date, "totalAssets" to p.totalAssets, "netWorth" to p.netWorth,
            "totalLiabilities" to p.totalLiabilities)
        for (data in listOf(fields,fields+("projectId" to " "))) {
            assertEquals("personal",historyDocument(p.date,data).projectId)
            assertEquals("personal",historyDocument(p.scopedHistoryKey(),data).projectId)
        }
        assertThrows(IllegalArgumentException::class.java) { historyDocument(b.historyKey(),fields) }
        assertThrows(IllegalArgumentException::class.java) { historyDocument(p.date,fields+("projectId" to 12)) }
        assertEquals(HistoryChanges(emptyList(),emptyList()),historyChanges(mapOf(p.date to p),listOf(p.copy(projectId=""))))
    }

    @Test fun manyProjectsAndDatesConvergeWithoutRepeatUploads() {
        val rows = (0..62).flatMap { offset ->
            listOf(p,b,b.copy(projectId="A/B"),b.copy(projectId="व्यापार")).map {
                it.copy(date = java.time.LocalDate.parse(p.date).minusDays(offset.toLong()).toString())
            }
        }
        val cloud = mutableMapOf<String,NetWorthSnapshot>()
        for (chunk in historyChanges(cloud,rows.reversed()).pending.chunked(40)) cloud.putAll(historyWrites(cloud,chunk))
        assertEquals(252,cloud.size)
        assertTrue(cloud.keys.none { '/' in it })
        assertEquals(rows.toSet(),historyChanges(cloud,emptyList()).incoming.toSet())
        assertEquals(HistoryChanges(emptyList(),emptyList()),historyChanges(cloud,rows))
    }
}
