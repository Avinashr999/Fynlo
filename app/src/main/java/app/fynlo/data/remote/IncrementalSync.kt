package app.fynlo.data.remote

import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.delay

data class CloudProgress(val uid: String = "", val lastSuccess: Long = 0L, val delayed: Boolean = false)

internal data class CloudRevision(val modified: Long, val project: String?)
internal data class PendingDocument(
    val collection: String,
    val id: String,
    val expected: CloudRevision?,
    val fields: Map<String, Any?>,
)

internal fun Map<String, Any?>.revision(collection: String): CloudRevision {
    val field = if (collection == "audit_events") "timestamp" else "updatedAt"
    return CloudRevision((get(field) as? Number)?.toLong() ?: 0L, get("projectId") as? String)
}

/** Index only server-confirmed snapshots for the active account. Never infer deletes from absence. */
internal class ServerRevisions {
    private val confirmed = mutableMapOf<String, Map<String, CloudRevision>>()

    @Synchronized fun replace(collection: String, records: Map<String, CloudRevision>) {
        confirmed[collection] = records
    }

    @Synchronized fun snapshot(): Map<String, Map<String, CloudRevision>> = confirmed.toMap()
    @Synchronized fun clear() = confirmed.clear()
}

internal fun needsUpload(local: CloudRevision, server: CloudRevision?): Boolean {
    if (server == null) return true
    if (local.modified != server.modified) return local.modified > server.modified
    // Legacy project normalization does not change the financial record's timestamp.
    return !local.project.isNullOrBlank() && local.project != "personal" &&
        (server.project.isNullOrBlank() || server.project == "personal")
}

internal fun FirebaseFirestoreException.isTransient() = when (code) {
    FirebaseFirestoreException.Code.ABORTED,
    FirebaseFirestoreException.Code.UNAVAILABLE,
    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
    FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> true
    else -> false
}

internal suspend fun <T> retryCloudWrite(
    pause: suspend (Long) -> Unit = { delay(it) },
    write: suspend () -> T,
): T {
    var retries = 0
    while (true) {
        try {
            return write()
        } catch (e: FirebaseFirestoreException) {
            // The SDK already queues offline writes. Retry only completed transient failures.
            if (retries == 3 || !e.isTransient()) throw e
            pause(1_000L shl retries++)
        }
    }
}
