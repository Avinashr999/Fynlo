package app.fynlo.data.remote

import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.serialization.Serializable
import java.util.UUID

internal val indexedCollections = setOf("transactions", "audit_events", HISTORY)
internal fun indexKind(name: String) = "changes_v1_$name"

internal fun digest(value: String) = java.util.Base64.getUrlEncoder().withoutPadding()
    .encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

// The opaque token changes even when a user backdates a payment. No ledger values here.
internal fun markers(rows: List<Pair<DocumentReference, Boolean>>) =
    rows.filter { it.first.parent.id in indexedCollections }.groupBy { (ref, _) ->
        val shard = ref.id.hashCode() and 15
        ref.parent.parent!!.collection("backup_meta").document(indexKind(ref.parent.id) + "_$shard")
    }.mapValues { (_, group) ->
        mapOf("kind" to indexKind(group.first().first.parent.id), "keys" to group.associate { (ref, deleted) ->
            digest(ref.id) to ((if (deleted) "-" else "+") + UUID.randomUUID() + ":" + ref.id)
        })
    }

internal fun com.google.firebase.firestore.Transaction.mark(rows: List<Pair<DocumentReference, Boolean>>) {
    markers(rows).forEach { (ref, data) -> set(ref, data, SetOptions.merge()) }
}

@Serializable
internal data class ChangeCheckpoint(
    val confirmedAt: Long,
    val tokens: Map<String, String>,
    val fingerprints: Map<String, String>,
) {
    fun reusable(now: Long, live: Map<String, String>) =
        now - confirmedAt in 0 until 86_400_000L && live.keys.containsAll(tokens.keys)

    fun confirmsDelete(id: String, token: String, exists: Boolean) =
        !exists && id in fingerprints && token.startsWith("-") && token != tokens[id]

    fun changed(live: Map<String, String>, cache: Map<String, String>): Set<String> =
        live.keys.filterTo(mutableSetOf()) { tokens[it] != live[it] } +
            fingerprints.keys.filter { cache[it] != fingerprints[it] } +
            (cache.keys - fingerprints.keys)
}

internal class ListenerRegistry {
    private val active = mutableMapOf<String, ListenerRegistration>()
    @Synchronized fun register(name: String, listener: ListenerRegistration) {
        active.put(name, listener)?.remove()
    }
    @Synchronized fun clear() {
        active.values.forEach { it.remove() }
        active.clear()
    }
}
