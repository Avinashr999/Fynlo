package app.fynlo.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import app.fynlo.FinanceViewModel
import app.fynlo.data.UserPreferences
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.CurrencyUtils
import app.fynlo.logic.isGeneratedJournalEntry
import app.fynlo.ui.components.FynloConfirmDialog
import app.fynlo.ui.components.FormDialog
import app.fynlo.ui.theme.ThemeController
import app.fynlo.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val Green = Emerald500
private val Blue  = SemanticBlue
private val Red   = SemanticRed
private val Amber = SemanticAmber


@Composable
internal fun SyncConflictDialog(
    lastSuccess: Long,
    pending: List<String>,
    status: app.fynlo.data.SyncStatus,
    privacy: Boolean,
    onRetry: () -> Unit,
    conflicts: List<app.fynlo.data.model.SyncConflict>,
    onResolve: (String, String) -> Unit,
    onSample: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    FormDialog(
        title = "Cloud backup review",
        subtitle = if (conflicts.isEmpty()) "No open conflicts" else "${conflicts.size} item${if (conflicts.size == 1) "" else "s"} need a choice",
        onDismiss = onDismiss,
    ) {
        if (onSample != null) {
            Text("Offline preview · Sample records stay on this device. No cloud account is connected.")
            if (conflicts.isEmpty() && !privacy) OutlinedButton(onClick = onSample) { Text("Open sample conflict") }
        } else {
        val last = if (lastSuccess > 0) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(lastSuccess)) else "Unavailable"
        Text("Last successful sync · $last")
        Text(when (status) {
            app.fynlo.data.SyncStatus.Synced -> "Sync complete"
            app.fynlo.data.SyncStatus.Offline -> "Offline · Changes may be waiting"
            app.fynlo.data.SyncStatus.Syncing -> "Sync in progress"
            app.fynlo.data.SyncStatus.Initialising -> "Connecting"
            is app.fynlo.data.SyncStatus.Error -> if (status.message == app.fynlo.data.remote.QUOTA_MESSAGE)
                status.message else "Sync needs attention"
        })
        Text("Corrections awaiting verification · ${pending.size}")
        if (!privacy) pending.forEach { Text("Pending · $it", style = MaterialTheme.typography.bodySmall) }
        OutlinedButton(onClick = onRetry) { Text("Check again") }
        }
        if (privacy) Text("Turn off privacy mode to compare records.")
        else if (conflicts.isEmpty()) {
            Text(
                if (onSample != null) "No differences waiting for review." else "No open edit conflicts. Pending changes still need confirmation.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                conflicts.forEach { conflict ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "${friendlyConflictCollection(conflict.collection)} changed in two places",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            )
                            Text(
                                "This phone and cloud backup both changed this item. Choose the copy that should be kept.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val diff = remember(conflict) { changedFields(conflict.localJson, conflict.remoteJson) }
                            if (diff.isNotBlank()) {
                                Text("Phone → Cloud", style = MaterialTheme.typography.labelLarge)
                                Text(diff, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(if (conflict.collection == "accounts")
                                "Keeping a copy sets this account to its displayed balance and can change net worth."
                                else "Keeping a copy replaces entry details. Cash or account changes require a separate correction.",
                                style = MaterialTheme.typography.bodySmall)
                            Text("Mark reviewed closes the warning without replacing either record.", style = MaterialTheme.typography.bodySmall)
                            if (conflict.fieldSummary.isNotBlank()) {
                                LedgerInfoCard(
                                    title = "What changed",
                                    detail = conflict.fieldSummary,
                                    accent = Amber,
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ConflictSnapshotCard(
                                    title = "Phone copy",
                                    value = conflict.localJson,
                                    modifier = Modifier.weight(1f),
                                )
                                ConflictSnapshotCard(
                                    title = "Cloud",
                                    value = conflict.remoteJson,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (!conflict.id.startsWith("preview-review-")) {
                                OutlinedButton(
                                    onClick = { onResolve(conflict.id, "KeepPhone") },
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Keep phone")
                                }
                                OutlinedButton(
                                    onClick = { onResolve(conflict.id, "KeepCloud") },
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Keep cloud")
                                }
                                }
                                TextButton(
                                    onClick = { onResolve(conflict.id, "Reviewed") },
                                ) {
                                    Text("Mark reviewed")
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(),
            shape = RoundedCornerShape(14.dp),
        ) { Text("Done") }
    }
}

@Composable
internal fun ConflictSnapshotCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val preview = remember(value) { readableConflictPreview(value) }
    Surface(
        modifier = modifier.heightIn(min = 78.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                preview,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun readableConflictPreview(value: String): String {
    if (value.isBlank()) return "No saved preview"
    return runCatching {
        val fields = Json.parseToJsonElement(value).jsonObject
        friendlyConflictFields(fields)
    }.getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: value.take(220)
}

internal fun friendlyConflictCollection(collection: String): String {
    return when (collection.lowercase()) {
        "accounts" -> "Account"
        "transactions" -> "Transaction"
        "borrowers", "lending" -> "Loan"
        "debts" -> "Debt"
        "investments" -> "Investment"
        "projects" -> "Book"
        else -> collection.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

internal fun friendlyConflictFields(fields: JsonObject): String {
    val priority = listOf(
        "name", "title", "description", "category", "type", "date", "loanDate", "borrowedDate", "dueDate",
        "amount", "principal", "balance", "paid", "paidPrincipal", "paidInterest", "rate",
        "account", "fromAcct", "fromAcctId", "toAcct", "toAcctId", "fundingSource", "currentValue", "invested",
    )
    return priority
        .mapNotNull { key ->
            val label = friendlyConflictLabel(key) ?: return@mapNotNull null
            val raw = (fields[key] as? JsonPrimitive)?.jsonPrimitive?.contentOrNull
                ?: fields[key]?.toString()?.trim('"')
                ?: return@mapNotNull null
            raw.takeIf { it.isNotBlank() && it != "null" }?.let { "$label: $it" }
        }
        .take(5)
        .joinToString("\n")
}

internal fun friendlyConflictLabel(key: String): String? {
    return when (key) {
        "name", "title" -> "Name"
        "description" -> "Note"
        "category" -> "Category"
        "type" -> "Type"
        "date", "loanDate", "borrowedDate" -> "Date"
        "dueDate" -> "Due date"
        "amount" -> "Amount"
        "principal" -> "Principal"
        "balance" -> "Balance"
        "paid" -> "Paid"
        "paidPrincipal" -> "Principal paid"
        "paidInterest" -> "Interest paid"
        "rate" -> "Interest rate"
        "account" -> "Account"
        "fromAcct", "fromAcctId" -> "From account"
        "toAcct", "toAcctId" -> "To account"
        "fundingSource" -> "Funded from"
        "currentValue" -> "Current value"
        "invested" -> "Invested"
        else -> null
    }
}

internal fun changedFields(phone: String, cloud: String): String = runCatching {
    val a = Json.parseToJsonElement(phone).jsonObject
    val b = Json.parseToJsonElement(cloud).jsonObject
    fun JsonObject.show(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.ifBlank { "—" } ?: "—"
    (a.keys + b.keys).filter { a[it] != b[it] && it != "updatedAt" }
        .joinToString("\n") { "${friendlyConflictLabel(it) ?: it} · ${a.show(it)} → ${b.show(it)}" }
}.getOrDefault("Preview unavailable")
