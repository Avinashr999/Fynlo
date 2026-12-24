package app.fynlo.data.remote

import app.fynlo.data.SyncStatus
import app.fynlo.data.CorrectionPlan
import app.fynlo.data.CorrectionStore
import kotlinx.coroutines.sync.withLock
import app.fynlo.data.local.FynloDao
import app.fynlo.data.model.*
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.google.firebase.Firebase
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Listens to Firestore snapshot updates for all collections and writes
 * incoming changes back to Room, implementing last-write-wins via updatedAt.
 *
 * This is the ONLY path that writes to Room without going through
 * FinanceRepository, so it never triggers a second Firestore write.
 */
class SyncManager(
    val userId: String,
    private val dao: FynloDao,
    private val preferences: android.content.SharedPreferences? = null,
    private val backupDirectory: java.io.File? = null,
    private val onRecovered: ((SyncManager) -> Unit)? = null,
) {
    private val db     = Firebase.firestore
    internal val remote = FirestoreRepository(userId)
    @Volatile private var scope  = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val listeners = ListenerRegistry()
    internal var reminders: ReminderSync? = null
        private set

    internal fun configureReminders(cache: android.content.SharedPreferences, legacy: Map<String,String>) {
        check(userId.isNotBlank() && !listening)
        reminders = ReminderSync(col("backup_meta").document("loan_reminders_v1"), cache, legacy) { error ->
            scope.launch { handleQuota(error) }
        }
    }

    private val lastKey = "last_confirmed_$userId"
    private val confirmed = MutableStateFlow(preferences?.getLong(lastKey, 0L) ?: 0L)
    val lastSuccessfulSync: StateFlow<Long> = confirmed
    private val slow = MutableStateFlow(false)
    val syncTakingLonger: StateFlow<Boolean> = slow
    private val historyRetry = MutableStateFlow(0L)
    private val serverHistory = MutableStateFlow<Map<String, NetWorthSnapshot>?>(null)
    private val revisions = ServerRevisions()
    @Volatile private var refreshRetry: Job? = null
    private val refreshLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var comparing = false
    private val progress = SyncProgress { now ->
        if (userId.isNotBlank()) {
            confirmed.value = now
            preferences?.edit()?.putLong(lastKey, now)?.apply()
        }
    }
    val status = progress.status

    private val refreshGate = RefreshGate { android.os.SystemClock.elapsedRealtime() }
    private val quota = QuotaWindow(
        preferences?.getLong("quota_until_$userId", 0L) ?: 0L,
        preferences?.getInt("quota_attempt_$userId", 0) ?: 0,
    ) { deadline, attempt ->
        preferences?.edit()?.putLong("quota_until_$userId", deadline)
            ?.putInt("quota_attempt_$userId", attempt)?.apply()
    }
    private var recovery: Job? = null
    @Volatile private var listening = false
    internal val quotaPaused get() = quota.paused
    internal val hasListeners get() = listening

    @Synchronized internal fun handleQuota(error: Throwable): Boolean {
        if (!error.isQuotaFailure()) return false
        if (userId.isNotBlank() && listening) {
            quota.block()
            scheduleRecovery()
            // Avoid separate reconnects. Recovery reattaches all listeners together.
            listeners.clear()
            reminders?.pause()
            serverHistory.value = null
        }
        return true
    }

    @Synchronized private fun scheduleRecovery() {
        progress.listener("quota", SyncStatus.Error(QUOTA_MESSAGE))
        if (recovery?.isActive == true) return
        val session = scope
        recovery = session.launch {
            try {
                quota.recover {
                    withTimeout(12_000) {
                        db.collection("users").document(userId)
                            .get(com.google.firebase.firestore.Source.SERVER).await()
                    }
                }
            } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
                ensureActive()
                quota.resume()
                progress.listener("startup", SyncStatus.Error("Check your cloud account."))
                progress.listener("quota", null)
                return@launch
            }
            ensureActive()
            if (scope !== session || !listening) return@launch
            // A successful probe is not a completed sync. Reconnect under the same user
            // and reconcile before publishing a new confirmed time.
            if (onRecovered != null) onRecovered.invoke(this@SyncManager)
            else {
                stopListening()
                startListening()
            }
        }
    }

    private val correctionLock = kotlinx.coroutines.sync.Mutex()
    internal val pendingCorrections = MutableStateFlow<List<String>>(emptyList())
    private fun receiptKey(id: String) = "verified_${userId}_$id"

    internal fun queueCorrection(plan: CorrectionPlan) {
        if (userId.isBlank() || plan.before.userId != userId) return
        if (quota.paused) {
            pendingCorrections.value = (pendingCorrections.value + plan.id).distinct()
            return
        }
        scope.launch {
            try {
                retryCorrections()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                // Keep the separate correction error visible until its own retry succeeds.
            }
        }
    }

    private suspend fun retryCorrections() = correctionLock.withLock {
        if (quota.paused) return@withLock
        progress.listener("corrections", SyncStatus.Syncing)
        try {
            uploadPendingCorrections()
            progress.listener("corrections", null)
        } catch (e: Exception) {
            handleQuota(e)
            progress.listener("corrections", SyncStatus.Error("Review pending corrections."))
            throw e
        }
    }

    private suspend fun uploadPendingCorrections() {
        val folder = backupDirectory ?: return
        val files = java.io.File(folder, "corrections")
        if (!files.isDirectory) return
        val store = CorrectionStore(files, app.fynlo.data.DeviceCorrections)
        // Only local, committed Phase 5 plans have an identical event and plan ID.
        val ids = dao.getAllAuditEventsOnce().filter {
            it.entityType == "correction" && it.entityId == it.id &&
                it.id.matches(Regex("[A-Za-z0-9_-]+")) &&
                preferences?.contains(receiptKey(it.id)) != true &&
                java.io.File(files, "${it.id}.fynlo").isFile
        }.sortedBy { it.timestamp }.map { it.id }
        pendingCorrections.value = ids
        val job = currentCoroutineContext()
        for (id in ids) {
            if (quota.paused) return
            val plan = withContext(Dispatchers.IO) { store.load(id) }
            if (plan.before.userId == userId) {
                try {
                    withContext(Dispatchers.IO) {
                        FirestoreRepository(userId).commitCorrection(plan) { job.isActive && scope.isActive }
                    }
                } catch (e: IllegalStateException) {
                    job.ensureActive()
                    pendingCorrections.value = listOf("$id · ${plan.title} · " +
                        (e.message?.takeIf { it.startsWith("Competing edit") } ?: "Check cloud access and retry.")) +
                        pendingCorrections.value.drop(1)
                    throw e
                }
                preferences?.edit()?.putLong(receiptKey(id), System.currentTimeMillis())?.apply()
            }
            pendingCorrections.value = pendingCorrections.value - id
        }
    }

    internal suspend fun reconcileStartup(sameSession: () -> Boolean) {
        awaitInitialRead()
        check(comparing && sameSession())
        retryCorrections()
        val snapshot = revisions.snapshot()
        remote.uploadChanges(dao, snapshot) { !quota.paused && comparing && sameSession() }
        quota.confirmed()
        check(comparing && sameSession())
        finishStartup()
    }

    internal fun finishStartup(failed: Boolean = false) {
        if (failed) progress.listener("startup", SyncStatus.Error("Cloud backup needs attention."))
        comparing = false
        revisions.clear()
        progress.reconciling(false)
    }

    private val conflictJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    internal suspend fun trackUpload(full: Boolean = false, block: suspend () -> Unit) {
        if (full) check(!quota.paused) { QUOTA_MESSAGE }
        // Keep ordinary edits submitted to Firestore's durable write queue, even when
        // reads are limited. Do not retry a rejected write in a tight loop.
        refreshGate.invalidate()
        progress.begin()
        var success = false
        try {
            block()
            success = true
        } catch (e: Exception) {
            handleQuota(e)
            throw e
        } finally {
            progress.finish(success, full)
        }
    }

    suspend fun awaitInitialRead() {
        progress.serverReady.first { it }
    }

    suspend fun refresh() {
        if (!listening || userId.isBlank() || quota.paused || refreshRetry?.isActive == true) return
        if (!refreshLock.tryLock()) return
        val sessionScope = scope
        try {
            if (!refreshGate.acquire()) return
            progress.listener("refresh", SyncStatus.Syncing)
            // A navigation change can cancel the spinner, not the session's server check.
            val initial = sessionScope.async { confirmServer() }
            refreshRetry = sessionScope.launch {
                if (initial.await()) return@launch
                var wait = 5_000L
                while (isActive) {
                    delay(wait)
                    if (confirmServer()) break
                    wait = (wait * 2).coerceAtMost(120_000L)
                }
            }
            initial.join()
        } finally {
            refreshLock.unlock()
        }
    }

    private class VerificationMismatch : Exception()

    private suspend fun confirmServer(): Boolean {
        if (quota.paused) return true
        try {
            withTimeout(12_000) {
                db.waitForPendingWrites().await()
                // Listener confirmations normally consume every ticket. For a missed echo
                // check only the changed document, never reload a whole collection.
                val remaining = remote.checks.snapshot()
                if (remaining.isEmpty()) {
                    db.collection("users").document(userId).get(com.google.firebase.firestore.Source.SERVER).await()
                }
                for (ticket in remaining) {
                    ensureActive()
                    if (!remote.checks.current(ticket)) continue
                    if (quota.paused) return@withTimeout
                    val doc = col(ticket.collection).document(ticket.id)
                        .get(com.google.firebase.firestore.Source.SERVER).await()
                    if (doc.metadata.hasPendingWrites() || doc.metadata.isFromCache ||
                        !remote.checks.confirm(ticket, doc.data)) {
                        progress.listener("refresh", SyncStatus.Error("Changed record needs cloud review."))
                        throw VerificationMismatch()
                    }
                }
            }
            try {
                retryCorrections()
            } catch (e: IllegalStateException) {
                currentCoroutineContext().ensureActive()
                progress.listener("refresh", SyncStatus.Error("Review pending corrections."))
                return true
            }
            if (quota.paused) return true
            historyRetry.value++
            progress.listener("refresh", null)
            return true
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (handleQuota(e) || e is VerificationMismatch) return true
            if (e is com.google.firebase.firestore.FirebaseFirestoreException && !e.isTransient()) {
                progress.listener("refresh", SyncStatus.Error("Check your cloud account."))
                return true
            }
            progress.listener("refresh", SyncStatus.Offline)
            return false
        }
    }

    private val historyLock = kotlinx.coroutines.sync.Mutex()
    private var lastHistoryRead = 0L

    fun requestHistory() {
        if (!listening || quota.paused) return
        scope.launch {
            historyLock.withLock {
                if (serverHistory.value == null || quota.paused ||
                    System.currentTimeMillis() - lastHistoryRead in 0..300_000L) return@withLock
                try {
                    progress.listener("history-review", SyncStatus.Syncing)
                    val snapshot = col(HISTORY).get(Source.SERVER).await()
                    ensureActive()
                    if (!quota.paused && !snapshot.metadata.hasPendingWrites()) {
                        acceptHistory(snapshot.documents)
                        lastHistoryRead = System.currentTimeMillis()
                    }
                    progress.listener("history-review", null)
                } catch (e: Exception) {
                    ensureActive()
                    handleQuota(e)
                    progress.listener("history-review", SyncStatus.Error("Unable to refresh history."))
                }
            }
        }
    }

    private fun acceptHistory(docs: Collection<DocumentSnapshot>) {
        val rows = docs.associate { it.id to historyDocument(it.id, requireNotNull(it.data)) }
        if (serverHistory.value != rows) {
            progress.listener("history-upload", SyncStatus.Syncing)
            serverHistory.value = rows
        }
    }

    private fun indexed(name: String, apply: suspend (DocumentSnapshot) -> Unit) {
        progress.listener(name, SyncStatus.Initialising)
        val session = scope
        val lock = if (name == HISTORY) historyLock else kotlinx.coroutines.sync.Mutex()
        var initial = true
        val query = col("backup_meta").whereEqualTo("kind", indexKind(name))
        listeners.register(name, query.addSnapshotListener(MetadataChanges.INCLUDE) { snap, error ->
            if (quota.paused || session !== scope || !session.isActive) return@addSnapshotListener
            if (error != null || snap == null) {
                if (error == null || !handleQuota(error))
                    progress.listener(name, SyncStatus.Error("Unable to read cloud changes."))
                return@addSnapshotListener
            }
            session.launch(start = CoroutineStart.UNDISPATCHED) {
                lock.withLock {
                    if (quota.paused) return@withLock
                    if (snap.metadata.hasPendingWrites() || snap.metadata.isFromCache) {
                        progress.listener(name, if (snap.metadata.isFromCache) SyncStatus.Offline else SyncStatus.Syncing)
                        return@withLock
                    }
                    progress.listener(name, SyncStatus.Syncing)
                    try {
                        withContext(Dispatchers.IO) {
                            val tokens = mutableMapOf<String, String>()
                            for (shard in snap.documents) {
                                for ((key, value) in shard.get("keys") as Map<*, *>) {
                                    val token = value as String
                                    val id = token.substringAfter(':')
                                    check(digest(id) == key && token.first() in "+-" && '/' !in id && id.isNotBlank())
                                    check(tokens.put(id, token) == null)
                                }
                            }
                            pullChanges(name, tokens, initial, apply)
                            initial = false
                        }
                        progress.listener(name, null)
                    } catch (e: Exception) {
                        ensureActive()
                        handleQuota(e)
                        progress.listener(name, SyncStatus.Error("Cloud changes need review."))
                    }
                }
            }
        })
    }

    private suspend fun pullChanges(
        name: String, tokens: Map<String, String>, initial: Boolean, apply: suspend (DocumentSnapshot) -> Unit,
    ) {
        val file = backupDirectory?.let { android.util.AtomicFile(java.io.File(it, "sync-v1-" + digest(userId) + name)) }
        val old = file?.let { runCatching { Json.decodeFromString<ChangeCheckpoint>(it.readFully().decodeToString()) }.getOrNull() }
        val now = System.currentTimeMillis()
        val warm = old != null && old.reusable(now, tokens) && (!initial || comparing)
        fun fingerprint(doc: DocumentSnapshot) = doc.lng("updatedAt").toString() + ":" +
            digest(requireNotNull(doc.data).toSortedMap().toString())
        val docs = mutableMapOf<String, DocumentSnapshot>()
        val fetched = mutableSetOf<String>()
        if (warm) {
            val cached = col(name).get(Source.CACHE).await()
            check(!cached.metadata.hasPendingWrites())
            cached.documents.associateByTo(docs) { it.id }
            val ids = requireNotNull(old).changed(tokens, docs.mapValues { fingerprint(it.value) })
            for (id in ids) {
                currentCoroutineContext().ensureActive()
                check(!quota.paused)
                val doc = col(name).document(id).get(Source.SERVER).await()
                check(!doc.metadata.hasPendingWrites())
                if (doc.exists()) docs[id] = doc else docs.remove(id)
                fetched.add(id)
            }
        } else {
            val full = col(name).get(Source.SERVER).await()
            check(!full.metadata.hasPendingWrites())
            full.documents.associateByTo(docs) { it.id }
            fetched.addAll(docs.keys)
            if (name == HISTORY) lastHistoryRead = now
        }
        currentCoroutineContext().ensureActive()
        check(!quota.paused)
        // Missing documents alone never authorize a deletion. Require a changed tombstone,
        // server confirmation and an unchanged local revision in one conditional SQL write.
        if (name == "transactions" && old != null) {
            for ((id, token) in tokens) {
                if (old.confirmsDelete(id, token, id in docs)) {
                    val version = old.fingerprints[id]?.substringBefore(':')?.toLongOrNull() ?: continue
                    dao.removeSyncedTransaction(id, version)
                    check(dao.getTransactionById(id) == null)
                }
            }
        }
        // A restored Room database may be older than the Firestore disk cache.
        val localVersions = if (!initial || !warm) emptyMap() else when (name) {
            "transactions" -> dao.getAllTransactionsList().associate { it.id to it.updatedAt }
            "audit_events" -> dao.getAllAuditEventsOnce().associate { it.id to it.timestamp }
            else -> emptyMap()
        }
        if (name == HISTORY) {
            acceptHistory(docs.values)
            progress.listener("history-review", null)
        } else {
            for ((id, doc) in docs) {
                currentCoroutineContext().ensureActive()
                val field = if (name == "audit_events") "timestamp" else "updatedAt"
                if (id in fetched || (initial && (localVersions[id] ?: -1L) < doc.lng(field))) apply(doc)
            }
            if (comparing) revisions.replace(name, docs.mapValues { requireNotNull(it.value.data).revision(name) })
        }
        for (ticket in remote.checks.snapshot().filter { it.collection == name && it.id in fetched }) {
            remote.checks.confirm(ticket, docs[ticket.id]?.data)
        }
        val checkpoint = ChangeCheckpoint(if (warm) requireNotNull(old).confirmedAt else now,
            tokens, docs.mapValues { fingerprint(it.value) })
        if (file != null && checkpoint != old) {
            val stream = file.startWrite()
            try {
                stream.write(Json.encodeToString(checkpoint).toByteArray())
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        }
    }

    private fun listen(name: String, apply: suspend (DocumentChange) -> Unit) {
        progress.listener(name, SyncStatus.Initialising)
        val activeScope = scope
        val queue = kotlinx.coroutines.sync.Mutex()
        val failedRecords = mutableSetOf<String>()
        listeners.register(name, col(name).addSnapshotListener(com.google.firebase.firestore.MetadataChanges.INCLUDE) { snap, error ->
            if (quota.paused || !activeScope.isActive || activeScope !== scope) return@addSnapshotListener
            if (error != null && handleQuota(error)) return@addSnapshotListener
            if (error != null || snap == null) {
                progress.listener(name, SyncStatus.Error("Unable to read cloud records."))
                return@addSnapshotListener
            }
            activeScope.launch(start = CoroutineStart.UNDISPATCHED) {
                queue.lock()
                try {
                    withContext(Dispatchers.IO) {
                        if (quota.paused) return@withContext
                        if (!snap.metadata.isFromCache && !snap.metadata.hasPendingWrites()) {
                            val tickets = remote.checks.snapshot().filter { it.collection == name }
                            if (tickets.isNotEmpty()) {
                                val docs = snap.documents.associateBy { it.id }
                                for (ticket in tickets) remote.checks.confirm(ticket, docs[ticket.id]?.data)
                            }
                        }
                        if (comparing && !snap.metadata.isFromCache && !snap.metadata.hasPendingWrites()) {
                            revisions.replace(name, snap.documents.associate { doc ->
                                doc.id to CloudRevision(
                                    doc.lng(if (name == "audit_events") "timestamp" else "updatedAt"),
                                    doc.getString("projectId"),
                                )
                            })
                        }
                        for (change in snap.documentChanges) {
                            ensureActive()
                            try {
                                apply(change)
                                failedRecords.remove(change.document.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failedRecords.add(change.document.id)
                            }
                        }
                    }
                    progress.listener(name, when {
                        failedRecords.isNotEmpty() -> SyncStatus.Error("A cloud record needs attention.")
                        snap.metadata.hasPendingWrites() -> SyncStatus.Syncing
                        snap.metadata.isFromCache -> SyncStatus.Offline
                        else -> null
                    })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    progress.listener(name, SyncStatus.Error("A cloud record needs attention."))
                } finally {
                    queue.unlock()
                }
            }
        })
    }

    private fun col(name: String) =
        db.collection("users").document(userId).collection(name)

    private suspend fun deletedByAudit(entityType: String, entityId: String, remoteUpdatedAt: Long): Boolean {
        val deletedAt = dao.latestDeleteAuditTimestamp(entityType, entityId) ?: return false
        return deletedAt >= remoteUpdatedAt
    }

    private suspend fun rejectDeletedRemoteDoc(collection: String, doc: DocumentSnapshot) {
        dao.insertDeletedRemoteDoc(DeletedRemoteDoc(collection, doc.id))
        runCatching { doc.reference.delete().await() }
    }

    private fun conflictSnapshot(value: Any): String = when (value) {
        is Account -> conflictJson.encodeToString(value)
        is Transaction -> conflictJson.encodeToString(value)
        else -> value.toString()
    }

    private suspend fun recordConflict(
        collection: String,
        entityId: String,
        fieldSummary: String,
        localValue: Any,
        remoteValue: Any,
        projectId: String,
    ) {
        val now = System.currentTimeMillis()
        dao.insertSyncConflict(
            SyncConflict(
                id = "$collection:$entityId:$now",
                collection = collection,
                entityId = entityId,
                fieldSummary = fieldSummary.take(220),
                localJson = conflictSnapshot(localValue),
                remoteJson = conflictSnapshot(remoteValue),
                projectId = projectId.ifBlank { "personal" },
                updatedAt = now,
                createdAt = now,
            )
        )
    }

    /** Start real-time listeners for every collection. */
    @Synchronized fun startListening(compareLocal: Boolean = false) {
        if (userId.isEmpty()) return
        if (scope.coroutineContext[Job]?.isCancelled == true) {
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }
        if (listening) return
        listening = true
        if (quota.paused) {
            scheduleRecovery()
            return
        }

        progress.listener("setup", SyncStatus.Initialising)
        progress.listener("quota", null)
        comparing = compareLocal
        progress.reconciling(compareLocal)
        scope.launch {
            status.map { it == SyncStatus.Initialising || it == SyncStatus.Syncing }
                .distinctUntilChanged().collectLatest { busy ->
                    slow.value = false
                    if (busy) {
                        delay(30_000)
                        slow.value = true
                    }
                }
        }
        reminders?.let { listeners.register("loan_reminders_v1", it.listen()) }
        indexed(HISTORY) { /* History is merged as one confirmed set below. */ }
        // Re-read confirmed data after a cache-only snapshot even when Firestore
        // reports no document changes. Never feed financial entries from history.
        scope.launch {
            combine(serverHistory, dao.observeHistory(), historyRetry) { server, local, _ ->
                server?.let { it to local }
            }.filterNotNull().collect { (server, local) ->
                try {
                    if (quota.paused || serverHistory.value != server) return@collect
                    val byDate = local.associateBy { it.date }
                    val incoming = mutableListOf<NetWorthSnapshot>()
                    val pending = mutableListOf<NetWorthSnapshot>()
                    for ((date, row) in server) {
                        val current = byDate[date]
                        val winner = preferredHistory(current, row)
                        if (winner != current) incoming.add(row)
                        if (winner != row) pending.add(winner)
                    }
                    if (incoming.isNotEmpty()) dao.mergeHistory(incoming)
                    pending.addAll(local.filter { it.date !in server })
                    if (pending.isNotEmpty()) {
                        progress.listener("history-upload", SyncStatus.Syncing)
                        remote.publishHistory(pending)
                    }
                    if (!quota.paused && serverHistory.value == server) progress.listener("history-upload", null)
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    handleQuota(e)
                    progress.listener("history-upload", SyncStatus.Error("Net worth history needs review."))
                }
            }
        }
        listen("borrowers") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) { dao.deleteBorrowerById(doc.id); return@listen }
            if (dao.isRemoteDocDeleted("borrowers", doc.id)) return@listen
            if (deletedByAudit("loan", doc.id, doc.lng("updatedAt"))) {
                dao.deleteBorrowerById(doc.id)
                rejectDeletedRemoteDoc("borrowers", doc)
                return@listen
            }
            val remote = Borrower(
                id        = doc.id,
                name      = doc.str("name"),
                phone     = doc.str("phone"),
                // C03b Stage #3 (3.2.90) — additive Person FK.
                // Legacy docs lack this key; doc.str returns "".
                peopleId  = doc.str("peopleId"),
                address   = doc.str("address"),
                guarantor = doc.str("guarantor"),
                amount    = doc.dbl("amount"),
                rate      = doc.dbl("rate"),
                date      = doc.str("date"),
                due       = doc.str("due"),
                tenure    = doc.int("tenure"),
                // C03b Stage #2 (3.2.85) — Kotlin property renamed
                // to `intType`; Firestore document field stays "type"
                // (matches the @SerialName + @ColumnInfo pinning).
                intType   = doc.str("type"),
                paid      = doc.dbl("paid"),
                paidPrincipal  = doc.dbl("paidPrincipal"),
                paidInterest   = doc.dbl("paidInterest"),
                interestWaived = doc.dbl("interestWaived"),
                status    = doc.str("status"),
                defaultDate    = doc.str("defaultDate"),
                frozenInterest = doc.dbl("frozenInterest"),
                interestStopDate = doc.str("interestStopDate"),
                sourceAccount  = doc.str("sourceAccount"),
                stopInterestAfterDue = doc.bool("stopInterestAfterDue"),
                compoundFrequency = app.fynlo.logic.InterestEngine.normalizeCompoundFrequency(doc.getString("compoundFrequency")),
                notes     = doc.str("notes"),
                projectId = doc.str("projectId"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            )
            // Only overwrite local if remote is newer (last-write-wins)
            val local = dao.getBorrowerById(doc.id)
            if (local == null || remote.updatedAt >= local.updatedAt) {
                // 3.2.73 — audit any `paid` delta caused by sync.
                // Borrower.paid feeds into net worth via
                // "outstanding = amount - paid" so a sync rewrite
                // here shifts the hero number with no visible
                // transaction. Threshold filters out exact-equal
                // overwrites that are net no-ops.
                val oldPaid = local?.paid ?: 0.0
                val paidDelta = remote.paid - oldPaid
                if (kotlin.math.abs(paidDelta) > 0.005) {
                    app.fynlo.logic.BalanceAuditLog.record(
                        source  = app.fynlo.logic.BalanceAuditLog.Source.SYNC_PULL_BORROWER,
                        account = "Loan: ${remote.name}",
                        delta   = paidDelta,
                        note    = if (local == null) "First sync of new borrower"
                                  else "Firestore overwrote local borrower.paid (${oldPaid} → ${remote.paid})",
                    )
                }
                dao.insertBorrower(remote)
            }
        }

        indexed("transactions") { doc ->
            if (dao.isRemoteDocDeleted("transactions", doc.id)) return@indexed
            val remote = Transaction(
                id        = doc.id,
                date      = doc.str("date"),
                type      = doc.str("type"),
                amount    = doc.dbl("amount"),
                fromAcct  = doc.str("fromAcct"),
                toAcct    = doc.str("toAcct"),
                // C03b Stage #1a (3.2.86) — additive id mirror.
                // Older Firestore docs lack these keys; doc.str
                // returns "" in that case so legacy docs hydrate
                // with empty ids (re-resolved on next local
                // edit via withResolvedAccountIds).
                fromAcctId = doc.str("fromAcctId"),
                toAcctId   = doc.str("toAcctId"),
                category  = doc.str("category"),
                subcat    = doc.str("subcat"),
                person    = doc.str("person"),
                desc      = doc.str("desc"),
                ref       = doc.str("ref"),
                notes     = doc.str("notes"),
                tags      = doc.str("tags"),
                projectId = doc.str("projectId"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            )
            // LWW: only overwrite if remote is newer
            val localTxn = dao.getTransactionById(remote.id)
            if (localTxn != null &&
                remote.updatedAt > localTxn.updatedAt &&
                localTxn.updatedAt > 0L &&
                localTxn.copy(updatedAt = remote.updatedAt) != remote
            ) {
                recordConflict(
                    collection = "transactions",
                    entityId = remote.id,
                    fieldSummary = "Transaction changed on cloud after local edit",
                    localValue = localTxn,
                    remoteValue = remote,
                    projectId = remote.projectId,
                )
            }
            if (localTxn == null || remote.updatedAt >= localTxn.updatedAt) {
                dao.insertTransaction(remote)
            }
        }

        listen("accounts") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) {
                dao.deleteAccountById(doc.id)
                return@listen
            }
            if (dao.isRemoteDocDeleted("accounts", doc.id)) return@listen
            val remoteAcct = Account(
                id        = doc.id,
                name      = doc.str("name"),
                type      = doc.str("type"),
                balance   = doc.dbl("balance"),
                icon      = doc.str("icon"),
                color     = doc.str("color"),
                notes     = doc.str("notes"),
                projectId = doc.str("projectId"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            )
            val localAcct = dao.getAccountById(doc.id)
            if (localAcct != null &&
                remoteAcct.updatedAt > localAcct.updatedAt &&
                localAcct.updatedAt > 0L &&
                localAcct.copy(updatedAt = remoteAcct.updatedAt) != remoteAcct
            ) {
                recordConflict(
                    collection = "accounts",
                    entityId = remoteAcct.id,
                    fieldSummary = "Account changed on cloud after local edit",
                    localValue = localAcct,
                    remoteValue = remoteAcct,
                    projectId = remoteAcct.projectId,
                )
            }
            if (localAcct == null || remoteAcct.updatedAt >= localAcct.updatedAt) {
                // 3.2.72 — audit the balance delta caused by a
                // Firestore listener overwrite. This is THE
                // suspected root-cause of "net worth changes on
                // every install": if Firestore's balance lags
                // local, the listener replaces the local row and
                // your net worth jumps back to the cloud value.
                // The delta surfaces in the diagnostic screen so
                // the user can see exactly which account is
                // bouncing and by how much.
                val oldBal = localAcct?.balance ?: 0.0
                val delta = remoteAcct.balance - oldBal
                if (kotlin.math.abs(delta) > 0.005) {
                    app.fynlo.logic.BalanceAuditLog.record(
                        source  = app.fynlo.logic.BalanceAuditLog.Source.SYNC_PULL,
                        account = remoteAcct.name,
                        delta   = delta,
                        note    = if (localAcct == null) "First sync of new account"
                                  else "Firestore listener overwrote local balance ($oldBal → ${remoteAcct.balance})",
                    )
                }
                dao.insertAccount(remoteAcct)
            }
        }

        listen("investments") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) {
                dao.deleteInvestmentById(doc.id)
                return@listen
            }
            if (dao.isRemoteDocDeleted("investments", doc.id)) return@listen
            val remote = Investment(
                id           = doc.id,
                name         = doc.str("name"),
                type         = doc.str("type"),
                subtype      = doc.str("subtype"),
                invested     = doc.dbl("invested"),
                currentVal   = doc.dbl("currentVal"),
                date         = doc.str("date"),
                maturityDate = doc.str("maturityDate"),
                rate         = doc.dbl("rate"),
                realized     = doc.dbl("realized"),
                withdrawn    = doc.dbl("withdrawn"),
                notes        = doc.str("notes"),
                projectId    = doc.str("projectId"),
                updatedAt    = doc.lng("updatedAt"),
                fundingSource = doc.str("fundingSource"),
                sourceType    = doc.str("sourceType"),
                linkedDebtId  = doc.str("linkedDebtId"),
                createdAt     = doc.lng("createdAt")
            )
            val local = dao.getInvestmentById(remote.id)
            if (local == null || remote.updatedAt >= local.updatedAt) {
                dao.insertInvestment(remote)
            }
        }

        listen("investment_valuations") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) {
                dao.deleteValuationById(doc.id)
                return@listen
            }
            val remote = InvestmentValuation(
                id = doc.id,
                investmentId = doc.str("investmentId"),
                date = doc.str("date"),
                value = doc.dbl("value"),
                notes = doc.str("notes"),
                projectId = doc.strOr("projectId", "personal"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            )
            if ((dao.valuationTimestamp(doc.id) ?: -1) > doc.lng("updatedAt")) return@listen
            dao.insertValuation(remote)
        }

        listen("debts") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) { dao.deleteDebtById(doc.id); return@listen }
            if (dao.isRemoteDocDeleted("debts", doc.id)) return@listen
            if (deletedByAudit("debt", doc.id, doc.lng("updatedAt"))) {
                dao.deleteDebtById(doc.id)
                rejectDeletedRemoteDoc("debts", doc)
                return@listen
            }
            val remote = Debt(
                id        = doc.id,
                name      = doc.str("name"),
                phone     = doc.str("phone"),
                // C03b Stage #3 (3.2.90) — additive Person FK.
                peopleId  = doc.str("peopleId"),
                type      = doc.str("type"),
                amount    = doc.dbl("amount"),
                rate      = doc.dbl("rate"),
                date      = doc.str("date"),
                due       = doc.str("due"),
                tenure    = doc.int("tenure"),
                intType   = doc.str("intType"),
                paid      = doc.dbl("paid"),
                paidPrincipal = doc.dbl("paidPrincipal"),
                paidInterest  = doc.dbl("paidInterest"),
                interestWaived = doc.dbl("interestWaived"),
                status    = doc.str("status"),
                stopInterestAfterDue = doc.bool("stopInterestAfterDue"),
                compoundFrequency = app.fynlo.logic.InterestEngine.normalizeCompoundFrequency(doc.getString("compoundFrequency")),
                collateral = doc.str("collateral"),
                notes     = doc.str("notes"),
                projectId = doc.str("projectId"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            )
            // 3.2.73 — was an unconditional `dao.insertDebt(remote)`
            // (missing the `updatedAt >= local` guard that borrowers
            // and accounts use). That meant every Firestore snapshot
            // overwrote local debts — including the `paid` total —
            // so local payments would silently revert to the cloud
            // value on the next sync. Added the guard + audit log
            // for any paid delta caused by the overwrite.
            val local = dao.getDebtById(doc.id)
            if (local == null || remote.updatedAt >= local.updatedAt) {
                val oldPaid = local?.paid ?: 0.0
                val paidDelta = remote.paid - oldPaid
                if (kotlin.math.abs(paidDelta) > 0.005) {
                    app.fynlo.logic.BalanceAuditLog.record(
                        source  = app.fynlo.logic.BalanceAuditLog.Source.SYNC_PULL_DEBT,
                        account = "Debt: ${remote.name}",
                        delta   = paidDelta,
                        note    = if (local == null) "First sync of new debt"
                                  else "Firestore overwrote local debt.paid (${oldPaid} → ${remote.paid})",
                    )
                }
                dao.insertDebt(remote)
            }
        }

        listen("people") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) {
                dao.deletePersonById(doc.id)
                return@listen
            }
            if (dao.isRemoteDocDeleted("people", doc.id)) return@listen
            if ((dao.personTimestamp(doc.id) ?: -1) > doc.lng("updatedAt")) return@listen
            dao.insertPerson(Person(
                id        = doc.id,
                name      = doc.str("name"),
                phone     = doc.str("phone"),
                type      = doc.str("type"),
                notes     = doc.str("notes"),
                projectId = doc.str("projectId"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            ))
        }

        listen("projects") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) {
                dao.deleteProjectById(doc.id)
                return@listen
            }
            if (dao.isRemoteDocDeleted("projects", doc.id)) return@listen
            if ((dao.getProjectById(doc.id)?.updatedAt ?: -1) > doc.lng("updatedAt")) return@listen
            dao.insertProject(Project(
                id        = doc.id,
                name      = doc.str("name"),
                icon      = doc.str("icon"),
                color     = doc.str("color"),
                currency  = doc.str("currency"),
                createdAt = doc.str("createdAt"),
                updatedAt = doc.lng("updatedAt"),
                description = doc.str("description")
            ))
        }

        // ── Payments (loan repayments) — previously write-only, now synced down ──
        listen("payments") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) { dao.deletePaymentById(doc.id); return@listen }
            if (dao.isRemoteDocDeleted("payments", doc.id)) return@listen
            if (deletedByAudit("loan", doc.str("loanId"), doc.lng("updatedAt"))) {
                dao.deletePaymentById(doc.id)
                rejectDeletedRemoteDoc("payments", doc)
                return@listen
            }
            dao.insertRemotePaymentIfNewer(Payment(
                id        = doc.id,
                loanId    = doc.str("loanId"),
                name      = doc.str("name"),
                date      = doc.str("date"),
                type      = doc.str("type"),
                amount    = doc.dbl("amount"),
                principal = doc.dbl("principal"),
                interest  = doc.dbl("interest"),
                interestPeriodStartDate = doc.str("interestPeriodStartDate"),
                interestPeriodEndDate = doc.str("interestPeriodEndDate"),
                interestAllocationType = doc.strOr("interestAllocationType", "UNKNOWN_REVIEW"),
                mode      = doc.str("mode"),
                notes     = doc.str("notes"),
                penaltyPaise = doc.lng("penaltyPaise"),
                roundingPaise = doc.lng("roundingPaise"),
                projectId = doc.str("projectId"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            ))
        }

        // ── Debt payments — previously write-only, now synced down ──────────────
        listen("debt_payments") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) { dao.deleteDebtPaymentById(doc.id); return@listen }
            if (dao.isRemoteDocDeleted("debt_payments", doc.id)) return@listen
            if (deletedByAudit("debt", doc.str("debtId"), doc.lng("updatedAt"))) {
                dao.deleteDebtPaymentById(doc.id)
                rejectDeletedRemoteDoc("debt_payments", doc)
                return@listen
            }
            dao.insertRemoteDebtPaymentIfNewer(DebtPayment(
                id        = doc.id,
                debtId    = doc.str("debtId"),
                name      = doc.str("name"),
                date      = doc.str("date"),
                type      = doc.str("type"),
                amount    = doc.dbl("amount"),
                principal = doc.dbl("principal"),
                interest  = doc.dbl("interest"),
                interestPeriodStartDate = doc.str("interestPeriodStartDate"),
                interestPeriodEndDate = doc.str("interestPeriodEndDate"),
                interestAllocationType = doc.strOr("interestAllocationType", "UNKNOWN_REVIEW"),
                mode      = doc.str("mode"),
                notes     = doc.str("notes"),
                penaltyPaise = doc.lng("penaltyPaise"),
                roundingPaise = doc.lng("roundingPaise"),
                projectId = doc.str("projectId"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt")
            ))
        }

        // ── Budgets — previously write-only, now synced down ────────────────────
        listen("budgets") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) { dao.deleteBudgetByCategory(doc.id); return@listen }
            if ((dao.budgetTimestamp(doc.id) ?: -1) > doc.lng("updatedAt")) return@listen
            dao.insertBudget(Budget(
                category    = doc.id,
                limitAmount = doc.dbl("limitAmount"),
                period      = doc.str("period"),
                projectId   = doc.str("projectId"),
                updatedAt   = doc.lng("updatedAt"),
                createdAt   = doc.lng("createdAt"),
                alertThresholdPct = doc.intOr("alertThresholdPct", 80)
            ))
        }

        // ── Recurring transactions — previously local-only, now synced ──────────
        listen("recurring_transactions") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) { dao.deleteRecurringById(doc.id); return@listen }
            val previous = dao.recurringById(doc.id)
            if (previous != null && previous.updatedAt > doc.lng("updatedAt")) return@listen
            dao.insertRecurringTransaction(RecurringTransaction(
                id         = doc.id,
                name       = doc.str("name"),
                type       = doc.str("type"),
                amount     = doc.dbl("amount"),
                category   = doc.str("category"),
                fromAcct   = doc.str("fromAcct"),
                toAcct     = doc.str("toAcct"),
                // C03b Stage #1c (3.2.89) — additive id mirror.
                // Legacy docs lack these keys; doc.str returns "".
                fromAcctId = doc.str("fromAcctId"),
                toAcctId   = doc.str("toAcctId"),
                frequency  = doc.str("frequency"),
                dayOfMonth = doc.int("dayOfMonth"),
                notes      = doc.str("notes"),
                isActive   = doc.bool("isActive"),
                lastRun    = maxOf(previous?.lastRun.orEmpty(), doc.str("lastRun")),
                projectId  = doc.str("projectId"),
                updatedAt  = doc.lng("updatedAt"),
                createdAt  = doc.lng("createdAt")
            ))
        }

        // ── Goals — previously write-only, now synced down ──────────────────────
        listen("goals") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) { dao.deleteGoalById(doc.id); return@listen }
            if ((dao.goalTimestamp(doc.id) ?: -1) > doc.lng("updatedAt")) return@listen
            dao.insertGoal(Goal(
                id           = doc.id,
                name         = doc.str("name"),
                targetAmount = doc.dbl("targetAmount"),
                savedAmount  = doc.dbl("savedAmount"),
                deadline     = doc.str("deadline"),
                notes        = doc.str("notes"),
                projectId    = doc.str("projectId"),
                updatedAt    = doc.lng("updatedAt"),
                createdAt    = doc.lng("createdAt"),
                iconKey      = doc.strOr("iconKey", "star"),
                linkedAccount = doc.str("linkedAccount")
            ))
        }

        // Audit trail is append-only diagnostic data. It must sync so a reinstall
        // or second device can explain money-action changes instead of showing an
        // empty trail after Firestore restore.
        indexed("audit_events") { doc ->
            dao.insertAuditEvent(AuditEvent(
                id          = doc.id,
                timestamp   = doc.lng("timestamp"),
                action      = doc.str("action"),
                entityType  = doc.str("entityType"),
                entityId    = doc.str("entityId"),
                title       = doc.str("title"),
                beforeValue = doc.str("beforeValue"),
                afterValue  = doc.str("afterValue"),
                amountDelta = doc.dbl("amountDelta"),
                accountName = doc.str("accountName"),
                projectId   = doc.strOr("projectId", "personal"),
                reason      = doc.str("reason"),
                actor       = doc.strOr("actor", "remote")
            ))
        }

        listen("monthly_closes") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) {
                dao.deleteMonthlyCloseById(doc.id)
                return@listen
            }
            if ((dao.monthlyCloseTimestamp(doc.id) ?: -1) > doc.lng("updatedAt")) return@listen
            dao.insertMonthlyClose(MonthlyClose(
                id = doc.id,
                projectId = doc.strOr("projectId", "personal"),
                month = doc.str("month"),
                status = doc.strOr("status", "Closed"),
                note = doc.str("note"),
                closedAt = doc.lng("closedAt"),
                reopenedAt = doc.lng("reopenedAt"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt"),
            ))
        }

        listen("proof_attachments") { change ->
            val doc = change.document
            if (change.type == DocumentChange.Type.REMOVED) {
                dao.deleteProofAttachmentById(doc.id)
                return@listen
            }
            if ((dao.proofTimestamp(doc.id) ?: -1) > doc.lng("updatedAt")) return@listen
            dao.insertProofAttachment(ProofAttachment(
                id = doc.id,
                ownerType = doc.str("ownerType"),
                ownerId = doc.str("ownerId"),
                displayName = doc.str("displayName"),
                mimeType = doc.str("mimeType"),
                localUri = doc.str("localUri"),
                remotePath = doc.str("remotePath"),
                note = doc.str("note"),
                projectId = doc.strOr("projectId", "personal"),
                updatedAt = doc.lng("updatedAt"),
                createdAt = doc.lng("createdAt"),
            ))
        }
        progress.listener("setup", null)
    }

    /** Call from Application.onTerminate or when user signs out. */
    @Synchronized fun stopListening() {
        listening = false
        recovery?.cancel()
        recovery = null
        refreshGate.invalidate()
        progress.listener("setup", SyncStatus.Initialising)
        progress.listener("refresh", null)
        progress.listener("startup", null)
        progress.listener("corrections", null)
        progress.listener("history-review", null)
        finishStartup()
        slow.value = false
        listeners.clear()
        reminders?.pause()
        scope.cancel()
        serverHistory.value = null
        progress.listener("history-upload", null)
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    // ── Extension helpers to safely read Firestore fields ─────────────────────
    private fun DocumentSnapshot.str(key: String)  = getString(key)  ?: ""
    private fun DocumentSnapshot.strOr(key: String, default: String) = getString(key)?.takeIf { it.isNotBlank() } ?: default
    private fun DocumentSnapshot.dbl(key: String)  = getDouble(key)  ?: 0.0
    private fun DocumentSnapshot.lng(key: String)  = getLong(key)    ?: 0L
    private fun DocumentSnapshot.int(key: String)  = getLong(key)?.toInt() ?: 0
    private fun DocumentSnapshot.intOr(key: String, default: Int) = getLong(key)?.toInt() ?: default
    private fun DocumentSnapshot.bool(key: String) = getBoolean(key) ?: false
}
