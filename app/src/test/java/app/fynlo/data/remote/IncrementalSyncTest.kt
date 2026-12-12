package app.fynlo.data.remote

import app.fynlo.data.SyncStatus
import app.fynlo.ui.cloudStatusPresentation
import app.fynlo.ui.lastSyncLabel
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class IncrementalSyncTest {
    @Test fun onlyMissingNewerAndNormalizedRecordsQualify() {
        val local = CloudRevision(20, "book")
        assertTrue(needsUpload(local, null))
        assertTrue(needsUpload(local, local.copy(modified = 10)))
        assertFalse(needsUpload(local, local))
        assertFalse(needsUpload(local, local.copy(modified = 21)))
        assertFalse(needsUpload(local, local.copy(project = "other")))
        assertTrue(needsUpload(local, local.copy(project = "personal")))
        assertFalse(needsUpload(local.copy(project = "personal"), local))
    }

    @Test fun noSuccessBeforeComparisonPendingWritesAndListenersFinish() {
        val stamps = mutableListOf<Long>()
        val progress = SyncProgress { stamps.add(it) }
        progress.listener("accounts", SyncStatus.Initialising)
        progress.reconciling(true)
        progress.listener("accounts", null)
        assertTrue(progress.serverReady.value)
        assertEquals(SyncStatus.Syncing, progress.status.value)
        progress.begin()
        progress.reconciling(false)
        progress.listener("accounts", SyncStatus.Offline)
        progress.finish(true)
        assertTrue(stamps.isEmpty())
        progress.listener("accounts", null)
        progress.listener("accounts", null)
        assertEquals(1, stamps.size)
        progress.begin()
        progress.finish(false)
        progress.listener("payments", null)
        assertEquals(1, stamps.size)
        assertTrue(progress.status.value is SyncStatus.Error)
    }

    @Test fun temporaryErrorsBackOffButPermanentErrorsAndCancellationStop() = runBlocking {
        val waits = mutableListOf<Long>()
        var attempts = 0
        val result = retryCloudWrite({ waits.add(it) }) {
            if (++attempts < 4) throw FirebaseFirestoreException("offline", Code.UNAVAILABLE)
            "saved"
        }
        assertEquals("saved", result)
        assertEquals(listOf(1000L, 2000L, 4000L), waits)
        for (code in listOf(Code.PERMISSION_DENIED, Code.DEADLINE_EXCEEDED)) {
            var calls = 0
            try {
                retryCloudWrite({}) {
                    calls++
                    throw FirebaseFirestoreException("network", code)
                }
            } catch (e: FirebaseFirestoreException) {
                assertEquals(code, e.code)
            }
            assertEquals(if (code == Code.PERMISSION_DENIED) 1 else 4, calls)
        }
        try {
            retryCloudWrite({ fail("Cancelled session retried") }) { throw CancellationException() }
        } catch (_: CancellationException) {
            // Expected
        }
        Unit
    }

    @Test fun delayedNoticeIsOnlyForSignedInBusyUsers() {
        assertEquals("Sync taking longer", cloudStatusPresentation(SyncStatus.Syncing, true, true).label)
        assertEquals("Local only", cloudStatusPresentation(SyncStatus.Syncing, false, true).label)
        assertEquals("Synced", cloudStatusPresentation(SyncStatus.Synced, true, true).label)
        assertEquals("No confirmed sync yet", lastSyncLabel(0))
        assertTrue(lastSyncLabel(123456789L).startsWith("Last synced: "))
    }
}
