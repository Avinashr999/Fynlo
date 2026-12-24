package app.fynlo.data.remote

import app.fynlo.data.SyncStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Independent callbacks must not clear a different collection's error or pending write. */
internal class SyncProgress(private val onConfirmed: (Long) -> Unit = {}) {
    private var reconciling = false

    @Synchronized fun reconciling(active: Boolean) {
        reconciling = active
        publish()
    }

    private val state = MutableStateFlow<SyncStatus>(SyncStatus.Initialising)
    val status: StateFlow<SyncStatus> = state
    private val reads = MutableStateFlow(false)
    val serverReady: StateFlow<Boolean> = reads
    private val issues = mutableMapOf<String, SyncStatus>()
    private var pending = 0
    private var failedWrite = false

    @Synchronized fun begin() {
        pending++
        publish()
    }

    @Synchronized fun finish(success: Boolean, fullUpload: Boolean = false) {
        pending--
        if (!success) failedWrite = true
        else if (fullUpload && pending == 0) failedWrite = false
        publish()
    }

    @Synchronized fun listener(name: String, problem: SyncStatus?) {
        if (problem == null) issues.remove(name) else issues[name] = problem
        publish()
    }

    private fun publish() {
        reads.value = issues.isEmpty() && pending == 0 && !failedWrite
        val next = when {
            "quota" in issues -> issues.getValue("quota")
            failedWrite -> SyncStatus.Error("Some changes could not be saved to the cloud.")
            issues.values.any { it is SyncStatus.Error } -> issues.values.first { it is SyncStatus.Error }
            pending > 0 -> SyncStatus.Syncing
            issues.isNotEmpty() -> issues.values.first()
            reconciling -> SyncStatus.Syncing
            else -> SyncStatus.Synced
        }
        if (next == SyncStatus.Synced && state.value != next) onConfirmed(System.currentTimeMillis())
        state.value = next
    }
}
