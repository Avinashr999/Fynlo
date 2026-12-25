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



/**
 * C22 (3.2.66) - password dialog for encrypted-backup export/import.
 *
 * - [BackupPasswordMode.SET]: export flow. Requires a second "confirm
 *   password" field to defend against typos (no recovery if the user
 *   exports with a misremembered password). Minimum length 8.
 * - [BackupPasswordMode.ENTER]: restore flow. Single field; the magic
 *   header is what told us the file is encrypted, so we just need the
 *   password to decrypt. [errorMessage] surfaces "wrong password" from
 *   a previous failed attempt without dismissing the dialog.
 */
/**
 * C22 (3.2.67) - column-mapping dialog for CSV import.
 *
 * Surfaces the parsed CSV headers (first row) as the option set for four
 * column dropdowns: Date, Description, Amount, Category (optional). The
 * user also picks a target Account; all mapped rows land there so the
 * orphan-account regression from 3.2.59 can't recur.
 *
 * Live preview of the first 3 mapped rows updates as the user changes
 * mappings - gives them confidence the columns are right before they
 * commit. Duplicate checks include every mapped row.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CsvImportDialog(
    rows: List<List<String>>,
    accounts: List<String>,
    accountIds: Map<String, String>,
    existingTransactions: List<app.fynlo.data.model.Transaction> = emptyList(),
    onDismiss: () -> Unit,
    projectId: String,
    currency: String,
    privacy: Boolean,
    onConfirm: (List<app.fynlo.logic.BankStatementImport.RowResult.Ok>, Int, Int) -> Unit,
    initialSummary: String?,
) {
    val header = rows.firstOrNull().orEmpty()
    val dataRowCount = (rows.size - 1).coerceAtLeast(0)

    // Default heuristic picks: scan headers for the obvious names; fall
    // back to index 0/1/2 if no match (works for unlabelled exports).
    fun findCol(vararg keywords: String): Int {
        val i = header.indexOfFirst { h -> keywords.any { k -> h.contains(k, ignoreCase = true) } }
        return if (i >= 0) i else -1
    }
    var dateCol     by remember { mutableIntStateOf(findCol("date", "txn date", "value date").let { if (it < 0) 0 else it }) }
    var descCol     by remember { mutableIntStateOf(findCol("desc", "narration", "particulars", "memo").let { if (it < 0) 1.coerceAtMost(header.lastIndex.coerceAtLeast(0)) else it }) }
    var amountCol   by remember { mutableIntStateOf(findCol("amount", "amt", "debit", "credit").let { if (it < 0) 2.coerceAtMost(header.lastIndex.coerceAtLeast(0)) else it }) }
    // -1 sentinel = "None" (no category column).
    var categoryCol by remember { mutableIntStateOf(findCol("category", "cat")) }
    var targetAccount by remember { mutableStateOf(accounts.firstOrNull().orEmpty()) }

    val mapping = app.fynlo.logic.BankStatementImport.ColumnMap(
        dateCol = dateCol,
        descriptionCol = descCol,
        amountCol = amountCol,
        categoryCol = if (categoryCol < 0) null else categoryCol,
    )
    val preview by key(rows, mapping, targetAccount, existingTransactions, projectId, accountIds) {
        produceState<List<app.fynlo.logic.BankStatementImport.RowResult>>(emptyList()) {
            if (rows.size > 1 && targetAccount.isNotBlank()) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    app.fynlo.logic.BankStatementImport.mapRows(rows, mapping, targetAccount, existingTransactions, projectId, targetAccountId = accountIds[targetAccount].orEmpty())
                }
            }
        }
    }
    val previewOk = preview.filterIsInstance<app.fynlo.logic.BankStatementImport.RowResult.Ok>()
    val previewSkipped = preview.size - previewOk.size
    val duplicates = previewOk.filter { it.isDuplicate }
    var accepted by remember(preview) { mutableStateOf(emptySet<String>()) }
    val selected = previewOk.filter { row -> row.matches.all { it.key in accepted } }

    app.fynlo.ui.components.FormDialog(
        title = "Map CSV columns",
        onDismiss = onDismiss,
        footer = {
            Column {
                val canConfirm = !privacy && targetAccount.isNotBlank() && selected.isNotEmpty()
                Button(
                    onClick = { onConfirm(selected, previewOk.size - selected.size, previewSkipped) },
                    enabled = canConfirm,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(),
                ) {
                    Text(
                        "Import ${selected.size} rows into $targetAccount",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    )
                }
                if (!canConfirm) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            targetAccount.isBlank() -> "Pick a target account."
                            privacy -> "Preview hidden."
                            preview.isEmpty() -> "Checking rows…"
                            previewOk.isEmpty() -> "Check the date and amount columns."
                            duplicates.isNotEmpty() -> "No rows selected for import."
                            else                    -> "No data rows to import."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
            }
        },
    ) {
        if (initialSummary != null) {
            Text(initialSummary, style = MaterialTheme.typography.bodySmall,
                color = if (initialSummary.startsWith("Imported")) Emerald500
                        else MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(12.dp))
        }

        app.fynlo.ui.components.LightGroup {
            app.fynlo.ui.components.LightPair("Statement rows", dataRowCount.toString())
            if (!privacy) {
                app.fynlo.ui.components.LightPair("Selected", selected.size.toString())
                app.fynlo.ui.components.LightPair("Possible duplicates", duplicates.size.toString())
            }
        }
        Spacer(Modifier.height(16.dp))

        // Header preview chips so the user sees their actual column names.
        if (header.isNotEmpty()) {
            app.fynlo.ui.components.FormSectionLabel("Detected headers")
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                header.forEachIndexed { i, h ->
                    AssistChip(
                        onClick = {},
                        label = { Text("${i + 1}. ${h.take(18)}", style = MaterialTheme.typography.labelSmall) },
                        shape = RoundedCornerShape(8.dp),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        CsvColumnPicker("Date column",        header, dateCol,     allowNone = false) { dateCol = it }
        Spacer(Modifier.height(10.dp))
        CsvColumnPicker("Description column", header, descCol,     allowNone = false) { descCol = it }
        Spacer(Modifier.height(10.dp))
        CsvColumnPicker("Amount column",      header, amountCol,   allowNone = false) { amountCol = it }
        Spacer(Modifier.height(10.dp))
        CsvColumnPicker("Category column (optional)", header, categoryCol, allowNone = true) { categoryCol = it }

        Spacer(Modifier.height(14.dp))
        app.fynlo.ui.components.FormSectionLabel("Import into account")
        Spacer(Modifier.height(6.dp))
        var acctExpanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = acctExpanded, onExpandedChange = { acctExpanded = !acctExpanded }) {
            OutlinedTextField(
                value = targetAccount,
                onValueChange = {},
                readOnly = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = acctExpanded) },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                    .fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                colors = app.fynlo.ui.components.lightFieldColors()
            )
            ExposedDropdownMenu(expanded = acctExpanded, onDismissRequest = { acctExpanded = false }) {
                accounts.forEach { acct ->
                    DropdownMenuItem(text = { Text(acct) },
                        onClick = { targetAccount = acct; acctExpanded = false })
                }
            }
        }

        if (privacy) Text("Turn off privacy mode to review the import.")
        else if (preview.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            app.fynlo.ui.components.FormSectionLabel("Preview · first ${preview.size.coerceAtMost(3)} rows")
            Spacer(Modifier.height(6.dp))
            preview.take(3).forEach { r ->
                when (r) {
                    is app.fynlo.logic.BankStatementImport.RowResult.Ok -> {
                        val t = r.transaction
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${if (r in selected) "Ready" else "Review"}  -  ${t.date}  -  ${t.category}  -  ${"%.2f".format(t.amount)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (r.isDuplicate) SemanticAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    is app.fynlo.logic.BankStatementImport.RowResult.Skip -> {
                        Text(
                            "Skipped row ${r.rowIndex}: ${r.reason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (previewSkipped > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Fix the date/amount column picks if too many rows skip.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        if (!privacy && duplicates.isNotEmpty()) {
            var position by remember(preview) { mutableIntStateOf(0) }
            val row = duplicates[position]
            Text("Possible duplicates are skipped unless you confirm each match for that row.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = position > 0, onClick = { position-- }) { Text("Previous") }
                Text("${position + 1} of ${duplicates.size}")
                TextButton(enabled = position < duplicates.lastIndex, onClick = { position++ }) { Text("Next") }
            }
            val savedIds = remember(existingTransactions) { existingTransactions.mapTo(hashSetOf()) { it.id } }
            row.matches.forEach { pair ->
                app.fynlo.ui.components.DuplicateComparison(pair, currency, "CSV row ${preview.indexOf(row) + 2}",
                    pair.key in accepted, {
                        accepted = if (pair.key in accepted) accepted - pair.key else accepted + pair.key
                    }, originalPending = pair.original.id !in savedIds, candidatePending = true)
            }
            Text("${previewOk.size - selected.size} possible duplicates will be skipped.")
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun CsvColumnPicker(
    label: String,
    headers: List<String>,
    selectedIndex: Int,
    allowNone: Boolean,
    onPick: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val display = when {
        selectedIndex < 0          -> "None"
        selectedIndex < headers.size -> "${selectedIndex + 1}. ${headers[selectedIndex]}"
        else                       -> "Column ${selectedIndex + 1}"
    }
    Column {
        app.fynlo.ui.components.FormSectionLabel(label)
        Spacer(Modifier.height(6.dp))
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
            OutlinedTextField(
                value = display,
                onValueChange = {},
                readOnly = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                    .fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                colors = app.fynlo.ui.components.lightFieldColors()
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                if (allowNone) {
                    DropdownMenuItem(text = { Text("None") },
                        onClick = { onPick(-1); expanded = false })
                }
                headers.forEachIndexed { i, h ->
                    DropdownMenuItem(
                        text = { Text("${i + 1}. $h") },
                        onClick = { onPick(i); expanded = false }
                    )
                }
            }
        }
    }
}
