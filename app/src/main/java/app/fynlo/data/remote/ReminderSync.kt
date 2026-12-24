package app.fynlo.data.remote

import android.content.SharedPreferences
import app.fynlo.logic.LoanReminder
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

internal object ReminderFields {
    private val key = Regex("[A-Za-z0-9_-]{43}")

    // Only opaque agreement keys and the two labels / ISO dates can be transferred.
    fun valid(id: String, value: String): Boolean {
        if (!key.matches(id)) return false
        if (value.isEmpty()) return true // explicit reset survives a stale device coming online
        val flags = value.split('|')
        val label = flags.first() in setOf(LoanReminder.LONG_TERM, LoanReminder.OPEN_ENDED)
        if (label && flags.size == 1) return true
        if (flags.size != (if (label) 2 else 1)) return false
        return runCatching { LocalDate.parse(flags.last()).toString() == flags.last() }.getOrDefault(false)
    }

    fun read(fields: Map<String, *>): Map<String,String> = fields.mapNotNull { (id, value) ->
        if (value is String && valid(id,value)) id to value else null
    }.toMap()

    fun missing(legacy: Map<String,String>, server: Map<String,*>) = legacy.filterKeys { it !in server }

    fun changes(pending: Map<String,String>, server: Map<String,String>) =
        pending.filter { (id,value) -> server[id] != value }

    fun visible(fields: Map<String,String>) = fields.filterValues { it.isNotEmpty() }
}

/** One document per signed-in account. No Room writes, timers or per-record listeners. */
internal class ReminderSync(
    private val ref: DocumentReference,
    private val cache: SharedPreferences,
    private val legacy: Map<String,String>,
    private val onError: (Exception) -> Unit,
) {
    private val pending = cache.getStringSet("pending",emptySet()).orEmpty().toMutableSet()
    private var local = ReminderFields.read(cache.all)
    val values = MutableStateFlow(ReminderFields.visible(local))
    val status = MutableStateFlow("Reminder sync pending")
    private var generation = 0
    private var server: Map<String,String>? = null
    private var busy = false
    private var failed = false

    init {
        if (!cache.contains("imported") && legacy.isNotEmpty()) {
            values.value = ReminderFields.visible(legacy + local)
        }
    }

    private fun store(next: Map<String,String>) {
        val edit = cache.edit()
        for (id in local.keys - next.keys) edit.remove(id)
        for ((id,value) in next) if (local[id] != value) edit.putString(id,value)
        edit.putStringSet("pending",pending.toSet()).apply()
        local = next
        values.value = ReminderFields.visible(next)
    }

    @Synchronized fun set(id: String, choice: String?) {
        val value = choice.orEmpty()
        require(ReminderFields.valid(id,value))
        if (values.value[id] == choice) return
        pending += id
        store(local + (id to value))
        failed = false
        flush()
    }

    @Synchronized fun pause() {
        generation++
        server = null
        busy = false
        status.value = "Reminder sync pending"
    }

    @Synchronized fun listen(): ListenerRegistration {
        pause()
        failed = false
        val token = generation
        return ref.addSnapshotListener(MetadataChanges.INCLUDE) { snap, error ->
            synchronized(this) {
                if (token != generation) return@synchronized
                if (error != null) {
                    server = null
                    failure(error)
                } else if (snap != null && !snap.metadata.hasPendingWrites()) {
                    if (snap.metadata.isFromCache) {
                        server = null
                        status.value = "Reminder sync pending"
                    } else {
                        server = ReminderFields.read(snap.data.orEmpty())
                        flush()
                    }
                }
            }
        }
    }

    // Wait for a confirmed snapshot before seeding. Recheck missing legacy keys atomically
    // once during upgrade so two devices cannot overwrite each other's saved decisions.
    private fun flush() {
        if (busy || failed) return
        status.value = "Reminder sync pending"
        val confirmed = server ?: return
        val token = generation
        if (!cache.contains("imported")) {
            val seed = ReminderFields.missing(legacy,confirmed).filterKeys { it !in pending }
            if (seed.isNotEmpty()) {
                busy = true
                ref.firestore.runTransaction { tx ->
                    val current = tx.get(ref).data.orEmpty()
                    val missing = ReminderFields.missing(seed,current)
                    if (missing.isNotEmpty()) tx.set(ref,missing,SetOptions.merge())
                    ReminderFields.read(current) + missing
                }.addOnCompleteListener { result ->
                    synchronized(this) {
                        if (token != generation) return@synchronized
                        busy = false
                        if (!result.isSuccessful) return@synchronized failure(result.exception ?: IllegalStateException())
                        cache.edit().putBoolean("imported",true).apply()
                        if (server === confirmed) server = result.result
                        flush()
                    }
                }
                return
            }
            cache.edit().putBoolean("imported",true).apply()
        }

        val edits = ReminderFields.changes(local.filterKeys { it in pending },confirmed)
        pending.retainAll(edits.keys)
        store(confirmed + edits)
        if (edits.isEmpty()) {
            status.value = "Reminder preferences synced"
            return
        }
        busy = true
        ref.set(edits,SetOptions.merge()).addOnCompleteListener { result ->
            synchronized(this) {
                if (token != generation) return@synchronized
                busy = false
                if (!result.isSuccessful) return@synchronized failure(result.exception ?: IllegalStateException())
                if (server === confirmed) server = confirmed + edits
                for ((id,value) in edits) if (local[id] == value) pending.remove(id)
                cache.edit().putStringSet("pending",pending.toSet()).apply()
                flush()
            }
        }
    }

    private fun failure(error: Exception) {
        failed = true
        status.value = "Reminder sync failed. Reconnect to retry."
        onError(error)
    }
}
