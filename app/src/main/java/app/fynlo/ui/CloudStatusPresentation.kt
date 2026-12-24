package app.fynlo.ui

import app.fynlo.data.SyncStatus

data class CloudStatusPresentation(val label: String, val message: String)

// Entering the app as a guest is not a cloud sign-in.
fun cloudStatusPresentation(status: SyncStatus, hasCloudAccount: Boolean, delayed: Boolean = false): CloudStatusPresentation {
    if (!hasCloudAccount) return CloudStatusPresentation(
        "Local only", "Saved on this device. Sign in from Profile & Security to use cloud backup."
    )
    if (delayed && (status == SyncStatus.Initialising || status == SyncStatus.Syncing)) {
        return CloudStatusPresentation("Sync taking longer", "Sync is taking longer than usual. Check your connection.")
    }
    return when (status) {
        SyncStatus.Initialising -> CloudStatusPresentation("Connecting", "Checking cloud backup...")
        SyncStatus.Syncing -> CloudStatusPresentation("Syncing", "Syncing...")
        SyncStatus.Synced -> CloudStatusPresentation("Synced", "All changes synced to cloud")
        SyncStatus.Offline -> CloudStatusPresentation("Offline", "Offline - changes sync when reconnected")
        is SyncStatus.Error -> if (status.message == app.fynlo.data.remote.QUOTA_MESSAGE)
            CloudStatusPresentation("Cloud quota reached", status.message)
        else CloudStatusPresentation("Sync failed", "Cloud backup needs attention. Check Profile & Security.")
    }
}

internal fun lastSyncLabel(lastSuccess: Long): String {
    if (lastSuccess <= 0L) return "No confirmed sync yet"
    val local = java.time.Instant.ofEpochMilli(lastSuccess).atZone(java.time.ZoneId.systemDefault())
    return "Last synced: " + local.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm"))
}
