package app.fynlo.data.remote

import app.fynlo.data.model.NetWorthSnapshot
import app.fynlo.logic.NetWorthHistoryPolicy
import java.time.LocalDate

internal const val HISTORY = "net_worth_snapshots"

// Preserve existing personal document IDs and scope other ledgers independently.
internal fun NetWorthSnapshot.historyKey(): String {
    require(LocalDate.parse(date).toString() == date)
    require(listOf(netWorth, totalAssets, totalLiabilities).all { it.isFinite() })
    if (projectId.isBlank() || projectId == "personal") return date
    return date + "_" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(projectId.toByteArray())
}

internal fun historyDocument(id: String, fields: Map<String, Any?>): NetWorthSnapshot {
    fun number(key: String) = requireNotNull(fields[key] as? Number)
    val row = NetWorthSnapshot(
        date = fields["date"] as String,
        netWorth = number("netWorth").toDouble(),
        totalAssets = number("totalAssets").toDouble(),
        totalLiabilities = number("totalLiabilities").toDouble(),
        projectId = fields["projectId"] as? String ?: "personal",
        createdAt = (fields["createdAt"] as? Number)?.toLong() ?: 0L,
        captureSource = fields["captureSource"] as? String ?: "LEGACY",
        sourceReference = fields["sourceReference"] as? String ?: "",
        originalSnapshotJson = fields["originalSnapshotJson"] as? String ?: "",
    )
    require(row.historyKey() == id || row.date == id)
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
