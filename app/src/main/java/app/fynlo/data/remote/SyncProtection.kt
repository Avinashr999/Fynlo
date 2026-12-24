package app.fynlo.data.remote

import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay

internal const val QUOTA_MESSAGE = "Cloud quota reached. Changes stay on this phone. Fynlo will retry automatically."

internal fun Throwable.isQuotaFailure(): Boolean =
    generateSequence(this) { it.cause }.take(8).any {
        it is FirebaseFirestoreException && it.code == FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED
    }

// Persist per signed-in user. One recovery probe replaces independent listener/refresh retry loops.
internal class QuotaWindow(
    deadline: Long = 0,
    attempt: Int = 0,
    private val now: () -> Long = System::currentTimeMillis,
    private val save: (Long, Int) -> Unit = { _, _ -> },
) {
    private var attempts = attempt.coerceIn(0, 4)
    @Volatile private var until = deadline
    val paused get() = until > 0L

    @Synchronized fun block() {
        if (!paused) postpone()
    }

    @Synchronized fun postpone() {
        until = now() + (15 * 60_000L shl attempts.coerceAtMost(3))
        attempts = (attempts + 1).coerceAtMost(4)
        save(until, attempts)
    }

    @Synchronized fun resume() {
        until = 0
        save(0, attempts)
    }

    @Synchronized fun confirmed() {
        if (!paused && attempts > 0) {
            attempts = 0
            save(0, 0)
        }
    }

    suspend fun recover(
        sleep: suspend (Long) -> Unit = { delay(it) },
        probe: suspend () -> Unit,
    ) {
        while (paused) {
            awaitProbe(sleep)
            currentCoroutineContext().ensureActive()
            try {
                probe()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is FirebaseFirestoreException && !e.isTransient() && !e.isQuotaFailure()) throw e
                postpone()
                continue
            }
            currentCoroutineContext().ensureActive()
            resume()
        }
    }

    suspend fun awaitProbe(sleep: suspend (Long) -> Unit = { delay(it) }) {
        // Bound the delay if the device clock moved backwards.
        val wait = (until - now()).coerceIn(0, 120 * 60_000L)
        if (wait > 0) sleep(wait)
    }
}

internal class RefreshGate(private val elapsed: () -> Long) {
    private var last: Long? = null

    @Synchronized fun acquire(): Boolean {
        val time = elapsed()
        if (last?.let { time - it in 0L until 15_000L } == true) return false
        last = time
        return true
    }
    @Synchronized fun invalidate() { last = null }
}

// A verification ticket is scoped to one session and one revision. A superseded result
// must never clear a newer edit. A null payload is an explicit delete.
internal class ChangedRecords {
    class Ticket(val collection: String, val id: String, val fields: Map<String, Any?>?)
    private val pending = linkedMapOf<Pair<String, String>, Ticket>()

    @Synchronized fun record(collection: String, id: String, fields: Map<String, Any?>?): Ticket {
        val ticket = Ticket(collection, id, fields)
        pending[collection to id] = ticket
        return ticket
    }

    @Synchronized fun discard(ticket: Ticket) {
        pending.remove(ticket.collection to ticket.id, ticket)
    }

    @Synchronized fun snapshot() = pending.values.toList()

    @Synchronized fun confirm(ticket: Ticket, actual: Map<String, Any?>?): Boolean {
        if (pending[ticket.collection to ticket.id] !== ticket) return true
        val expected = ticket.fields
        val same = when {
            actual == null || expected == null -> expected == actual
            else -> expected.all { (key, value) ->
                val remote = actual[key]
                key in actual && when {
                    value == remote -> true
                    value is Number && remote is Number -> {
                        val left = value.toString().toBigDecimalOrNull()
                        val right = remote.toString().toBigDecimalOrNull()
                        left != null && right != null && left.compareTo(right) == 0
                    }
                    else -> false
                }
            }
        }
        // A newer remote version is handled by the regular conflict listener.
        val stamp = if (ticket.collection == "audit_events") "timestamp" else "updatedAt"
        val newer = expected != null && actual != null &&
            (actual[stamp] as? Number)?.toLong()?.let { it > ((expected[stamp] as? Number)?.toLong() ?: Long.MAX_VALUE) } == true
        if (same || newer) discard(ticket)
        return same || newer
    }

    @Synchronized fun current(ticket: Ticket) = pending[ticket.collection to ticket.id] === ticket
}

// Share one result only for identical overlapping writes. A different revision
// supersedes the previous retry even if a later edit restores the original value.
internal class InFlightWrites(private val checks: ChangedRecords) {
    private class Pending(val ticket: ChangedRecords.Ticket) {
        val done = CompletableDeferred<Unit>()
    }
    private val active = mutableMapOf<Pair<String, String>, Pending>()

    suspend fun submit(collection: String, id: String, payload: Map<String, Any?>?,
                       write: suspend (current: () -> Boolean) -> Unit) {
        val key = collection to id
        var owner = false
        val request = synchronized(active) {
            active[key]?.takeIf { it.ticket.fields == payload && !it.done.isCompleted }
                ?: Pending(checks.record(collection, id, payload)).also {
                    active[key] = it
                    owner = true
                }
        }
        if (!owner) return request.done.await()
        try {
            write { synchronized(active) { active[key] === request } }
            request.done.complete(Unit)
        } catch (failure: Throwable) {
            checks.discard(request.ticket)
            request.done.completeExceptionally(failure)
            throw failure
        } finally {
            synchronized(active) { active.remove(key, request) }
        }
    }
}
