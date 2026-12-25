package app.fynlo.data.remote

import app.fynlo.data.model.NetWorthSnapshot
import app.fynlo.logic.NetWorthHistoryPolicy
import java.time.LocalDate

internal const val HISTORY = "net_worth_snapshots"

// Preserve existing personal document IDs and scope other ledgers independently.
internal fun NetWorthSnapshot.historyKey(): String {
    require(LocalDate.parse(date).toString() == date)
    require(listOf(netWorth, totalAssets, totalLiabilities).all { it.isFinite() })
    return if (projectId.isBlank() || projectId == "personal") date else scopedHistoryKey()
}

// A date-only legacy document can already belong to a business. The encoded
// personal key is a fallback for that case. Never move or delete the old row.
internal fun NetWorthSnapshot.scopedHistoryKey(): String {
    val ledger = projectId.ifBlank { "personal" }
    return date + "_" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ledger.toByteArray())
}

internal fun historyDocument(id: String, fields: Map<String, Any?>): NetWorthSnapshot {
    fun number(key: String) = requireNotNull(fields[key] as? Number)
    val row = NetWorthSnapshot(
        date = fields["date"] as String,
        netWorth = number("netWorth").toDouble(),
        totalAssets = number("totalAssets").toDouble(),
        totalLiabilities = number("totalLiabilities").toDouble(),
        projectId = (fields["projectId"]?.let { requireNotNull(it as? String) } ?: "personal").ifBlank { "personal" },
        createdAt = (fields["createdAt"] as? Number)?.toLong() ?: 0L,
        captureSource = fields["captureSource"] as? String ?: "LEGACY",
        sourceReference = fields["sourceReference"] as? String ?: "",
        originalSnapshotJson = fields["originalSnapshotJson"] as? String ?: "",
    )
    row.historyKey() // Validate even when the physical ID is a legacy date.
    require(id == row.date || id == row.scopedHistoryKey())
    return row
}

// Never promote a legacy observation or let it overwrite a verified recovery.
internal fun preferredHistory(a: NetWorthSnapshot?, b: NetWorthSnapshot): NetWorthSnapshot {
    b.historyKey()
    if (a == null || a == b) return b
    check(a.date == b.date && a.projectId.ifBlank { "personal" } == b.projectId.ifBlank { "personal" }) {
        "History for this date belongs to another ledger."
    }
    val trusted = NetWorthHistoryPolicy.isTrusted(a)
    val otherTrusted = NetWorthHistoryPolicy.isTrusted(b)
    val winner = when {
        trusted != otherTrusted -> if (trusted) a else b
        a.createdAt != b.createdAt -> if (a.createdAt > b.createdAt) a else b
        a.copy(originalSnapshotJson = b.originalSnapshotJson) == b -> a
        else -> error("Different history records share the same timestamp.")
    }
    val originals = listOf(a.originalSnapshotJson, b.originalSnapshotJson).filter { it.isNotBlank() }.distinct()
    check(originals.size <= 1) { "Different original snapshots need review." }
    return winner.copy(originalSnapshotJson = originals.firstOrNull().orEmpty())
}

// Physical document IDs belong to the incremental index. Match snapshots by
// ledger and date on BOTH sides, including duplicate legacy/scoped aliases.
private fun Iterable<NetWorthSnapshot>.byLedgerDay(): Map<String, NetWorthSnapshot> {
    val result = linkedMapOf<String, NetWorthSnapshot>()
    for (item in this) {
        val row = if (item.projectId.isBlank()) item.copy(projectId = "personal") else item
        val key = row.historyKey()
        result[key] = preferredHistory(result[key], row)
    }
    return result
}

internal data class HistoryChanges(
    val incoming: List<NetWorthSnapshot>,
    val pending: List<NetWorthSnapshot>,
)

internal fun historyChanges(server: Map<String, NetWorthSnapshot>, local: List<NetWorthSnapshot>): HistoryChanges {
    val cloud = server.values.byLedgerDay()
    val device = local.byLedgerDay()
    val incoming = mutableListOf<NetWorthSnapshot>()
    val pending = mutableListOf<NetWorthSnapshot>()
    for (key in cloud.keys + device.keys) {
        val stored = cloud[key]
        val current = device[key]
        val winner = if (stored == null) requireNotNull(current) else preferredHistory(current, stored)
        if (winner != current) incoming.add(winner)
        if (winner != stored) pending.add(winner)
    }
    return HistoryChanges(incoming, pending)
}

internal fun historyWrites(
    stored: Map<String, NetWorthSnapshot>,
    batch: List<NetWorthSnapshot>,
): Map<String, NetWorthSnapshot> {
    val cloud = stored.values.byLedgerDay()
    val writes = linkedMapOf<String, NetWorthSnapshot>()
    for ((key, row) in batch.byLedgerDay()) {
        val winner = preferredHistory(cloud[key], row)
        if (winner == cloud[key]) continue
        val scoped = row.scopedHistoryKey()
        val id = when {
            stored[key]?.historyKey() == key -> key
            stored[scoped]?.historyKey() == key -> scoped
            stored[row.date]?.historyKey() == key -> row.date
            key !in stored -> key
            else -> scoped
        }
        check(id !in writes && (id !in stored || stored.getValue(id).historyKey() == key))
        writes[id] = winner
    }
    return writes
}
