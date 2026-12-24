package app.fynlo.data.remote

import app.fynlo.data.SyncStatus
import app.fynlo.ui.cloudStatusPresentation
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SyncProtectionTest {
    @Test fun quotaDoesNotUseOrdinaryRetryLoop() = runBlocking {
        var calls = 0
        val cause = FirebaseFirestoreException("limited", Code.RESOURCE_EXHAUSTED)
        val error = runCatching {
            retryCloudWrite({ fail("Unexpected retry") }) { calls++; throw cause }
        }.exceptionOrNull()
        assertSame(cause, error)
        assertTrue(IllegalStateException(cause).isQuotaFailure())
        assertFalse(FirebaseFirestoreException("offline", Code.UNAVAILABLE).isQuotaFailure())
        assertEquals(1, calls)
    }

    @Test fun oneDeadlineSurvivesRestartAndRetriesAreBounded() = runBlocking {
        var time = 1L
        var saved = 0L to 0
        fun window() = QuotaWindow(saved.first, saved.second, { time }) { d, n -> saved = d to n }
        val first = window()
        repeat(17) { first.block() }
        assertEquals(900001L to 1, saved)
        time += 60_000L
        val restarted = window()
        val waits = mutableListOf<Long>()
        repeat(5) {
            restarted.awaitProbe { waits.add(it); time += it }
            restarted.postpone()
        }
        assertEquals(listOf(14L,30L,60L,120L,120L), waits.map { it / 60_000 })
        restarted.resume()
        restarted.confirmed()
        assertFalse(window().paused)
        assertEquals(0L to 0, saved)
    }

    @Test fun quotaWinsOverOtherStatusesWithoutFalseConfirmation() {
        val stamps = mutableListOf<Long>()
        val p = SyncProgress { stamps.add(it) }
        p.listener("accounts", SyncStatus.Offline)
        p.listener("quota", SyncStatus.Error(QUOTA_MESSAGE))
        p.listener("accounts", null)
        p.begin()
        p.finish(false)
        assertFalse(p.serverReady.value)
        assertEquals("Cloud quota reached", cloudStatusPresentation(p.status.value, true).label)
        assertTrue(stamps.isEmpty())
    }

    @Test fun refreshCooldownAllowsNewEditAndLaterCheck() {
        var t = 0L
        val gate = RefreshGate { t }
        assertTrue(gate.acquire())
        repeat(20) { assertFalse(gate.acquire()) }
        t += 15000
        assertTrue(gate.acquire())
        gate.invalidate()
        assertTrue(gate.acquire())
    }

    @Test fun onlyOutstandingChangesAreCheckedAndNewEditsSurviveLateReplies() {
        val q = ChangedRecords()
        val a = q.record("accounts","x",mapOf("balance" to 30.0))
        val b = q.record("accounts","x",mapOf("balance" to 50.0))
        val c = q.record("transactions","x",null)
        assertTrue(q.confirm(a,mapOf("balance" to 30)))
        assertEquals(listOf(b,c),q.snapshot())
        assertFalse(q.confirm(b,null))
        assertFalse(q.confirm(b,mapOf("balance" to 30)))
        assertTrue(q.confirm(b,mapOf("balance" to 50L)))
        assertFalse(q.confirm(c,mapOf("amount" to 1)))
        assertTrue(q.confirm(c,null))
        assertTrue(q.snapshot().isEmpty())
    }

    @Test fun probeRecoversOnceAndCancellationPreservesDeadline() = runBlocking {
        var now = 100L
        val window = QuotaWindow(now = { now })
        window.block()
        var probes = 0
        window.recover({ now += it }) {
            probes++
            if (probes == 1) throw FirebaseFirestoreException("quota", Code.RESOURCE_EXHAUSTED)
        }
        assertEquals(2, probes)
        assertEquals(100L + 45 * 60_000L, now)
        assertFalse(window.paused)
        window.block()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            window.recover({ awaitCancellation() }) { fail("Cancelled session probed") }
        }
        job.cancelAndJoin()
        assertTrue(window.paused)
    }

    @Test fun identicalWritesShareResultAndNewRevisionSupersedesOld() = runBlocking {
        val checks = ChangedRecords()
        val writes = InFlightWrites(checks)
        val wait = CompletableDeferred<Unit>()
        var requests = 0
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            writes.submit("accounts", "id", mapOf("balance" to 5)) { current ->
                requests++
                wait.await()
                assertFalse(current())
            }
        }
        val same = launch(start = CoroutineStart.UNDISPATCHED) {
            writes.submit("accounts", "id", mapOf("balance" to 5)) { fail("Duplicate sent") }
        }
        assertFalse(same.isCompleted)
        writes.submit("accounts", "id", mapOf("balance" to 6)) { current ->
            assertTrue(current())
            requests++
        }
        wait.complete(Unit)
        joinAll(first, same)
        assertEquals(2,requests)
        assertEquals(6, checks.snapshot().single().fields?.get("balance"))
    }

    @Test fun failedDeleteCanBeRetriedAndIsNeverMistakenForSuccess() = runBlocking {
        val checks = ChangedRecords()
        val writes = InFlightWrites(checks)
        val failure = runCatching { writes.submit("accounts","test",null) { error("failed") } }
        assertTrue(failure.isFailure)
        assertTrue(checks.snapshot().isEmpty())
        writes.submit("accounts","test",null) { assertTrue(it()) }
        assertTrue(checks.confirm(checks.snapshot().single(),null))
    }
}
