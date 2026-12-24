package app.fynlo.data.remote

import app.fynlo.data.BackupIntegrity
import app.fynlo.data.model.Account
import app.fynlo.data.model.BackupData
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PhaseTwoSyncTest {
    private val tokens = mapOf("a" to "+old", "b" to "+same")
    private val cached = mapOf("a" to "1", "b" to "2")
    private val checkpoint = ChangeCheckpoint(100L, tokens, cached)

    @Test fun unchangedReconnectNeedsNoLedgerReads() {
        assertTrue(checkpoint.reusable(101, tokens))
        assertTrue(checkpoint.changed(tokens, cached).isEmpty())
    }

    @Test fun changedAndDeletedIdsAreCheckedEvenWithOldDates() {
        assertEquals(setOf("a", "c"), checkpoint.changed(tokens + mapOf("a" to "-new", "c" to "+new"), cached))
    }

    @Test fun deletionNeedsNewTombstoneKnownRowAndConfirmedAbsence() {
        assertTrue(checkpoint.confirmsDelete("a", "-new", false))
        assertFalse(checkpoint.confirmsDelete("a", "-new", true))
        assertFalse(checkpoint.confirmsDelete("a", "+new", false))
        assertFalse(checkpoint.confirmsDelete("unknown", "-new", false))
        val alreadySeen = checkpoint.copy(tokens = tokens + ("a" to "-new"))
        assertFalse(alreadySeen.confirmsDelete("a", "-new", false))
    }

    @Test fun cacheEvictionDoesNotImplyDeletion() {
        assertEquals(setOf("a", "b", "c"), checkpoint.changed(tokens, mapOf("a" to "wrong", "c" to "extra")))
    }

    @Test fun expiredClockRollbackAndMissingMarkerForceFullRead() {
        assertFalse(checkpoint.reusable(99, tokens))
        assertFalse(checkpoint.reusable(86_400_100, tokens))
        assertFalse(checkpoint.reusable(105, tokens - "a"))
    }

    @Test fun listenerReplacementAndRepeatedStopReleaseExactlyOnce() {
        val registry = ListenerRegistry()
        var count = 0
        registry.register("x") { count++ }
        registry.register("y") { count++ }
        registry.register("x") { count++ }
        assertEquals(1, count)
        registry.clear()
        registry.clear()
        assertEquals(3, count)
    }

    private fun backup(balance: Double): String {
        val data = BackupData(schemaVersion = BackupIntegrity.CURRENT_SCHEMA_VERSION, userId = "synthetic",
            accounts = listOf(Account("test", "test", "Cash", balance)))
        return BackupIntegrity.exportJson.encodeToString(data.copy(contentHash = BackupIntegrity.computeHash(data)))
    }

    @Test fun onlyChangedCollectionsUploadAndRestorePreservesExactData() {
        val (first, _) = BackupManifest.split(backup(10.0))
        val (next, blocks) = BackupManifest.split(backup(10.01))
        assertTrue(first.changed(first).isEmpty())
        assertEquals(setOf("accounts"), next.changed(first))
        assertEquals(Json.parseToJsonElement(backup(10.01)), Json.parseToJsonElement(next.restore(blocks, "synthetic")))
        assertTrue(runCatching { next.restore(blocks, "other") }.isFailure)
        val encrypted = sealBlock(Json.encodeToString(next), "synthetic password")
        val decoded = Json.decodeFromString<BackupManifest>(openBlock(encrypted, "synthetic password"))
        assertEquals(next, decoded)
        assertTrue(runCatching { next.restore(emptyMap(), "synthetic") }.isFailure)
        assertTrue(runCatching { next.restore(blocks + ("accounts" to "[]"), "synthetic") }.isFailure)
    }

    @Test fun encryptedBlockRejectsWrongPasswordAndCorruption() {
        val json = backup(123.45)
        val bytes = sealBlock(json, "example password")
        assertEquals(json, openBlock(bytes, "example password"))
        assertTrue(runCatching { openBlock(bytes, "other password") }.isFailure)
        bytes[bytes.lastIndex] = 0
        assertTrue(runCatching { openBlock(bytes.copyOf(bytes.size - 1), "example password") }.isFailure)
    }
}
