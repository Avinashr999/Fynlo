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
import app.fynlo.data.periodSummary
import app.fynlo.FinanceViewModel
import app.fynlo.data.UserPreferences
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.CurrencyUtils
import app.fynlo.logic.isOperatingCashEntry
import app.fynlo.logic.isSpendingExpense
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
internal fun MonthlyCloseDialog(
    month: String,
    isClosed: Boolean,
    transactions: List<app.fynlo.data.model.Transaction>,
    currencyCode: String,
    previous: () -> Unit,
    next: (() -> Unit)?,
    lastClose: String?,
    onClose: (String) -> Unit,
    onReopen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val income = remember(transactions) {
        transactions.filter { it.type.equals("Income", ignoreCase = true) && it.isOperatingCashEntry() }
            .sumOf { it.amount }
    }
    val expense = remember(transactions) {
        transactions.filter { it.isSpendingExpense() }
            .sumOf { it.amount }
    }
    val transfers = remember(transactions) { transactions.count { it.type.equals("Transfer", ignoreCase = true) } }
    var reason by remember(month, isClosed) { mutableStateOf("") }
    var missing by remember(month, isClosed) { mutableStateOf(false) }
    app.fynlo.ui.components.FormDialog(
        title = if (isClosed) "Reopen month" else "Close month",
        subtitle = month, onDismiss = onDismiss,
        footer = {
            app.fynlo.ui.components.FormPrimaryButton(
                text = if (isClosed) "Reopen Month" else "Close Month",
                review = if (isClosed) null else app.fynlo.ui.components.EntryReview(
                    "Review month", month, listOf("Entries" to transactions.size.toString(),
                        "Income" to CurrencyFormatter.detail(income, currencyCode),
                        "Expenses" to CurrencyFormatter.detail(expense, currencyCode),
                        "Transfers" to transfers.toString()), "Close Month",
                    "Entries dated in this month will be locked until you reopen it."),
                onClick = {
            if (!isClosed) onClose(transactions.periodSummary())
            else if (reason.isBlank()) missing = true
            else onReopen(reason.trim() + " · " + transactions.periodSummary())
                })
        }
    ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = previous) { Text("Earlier month") }
                    TextButton(enabled = next != null, onClick = { next?.invoke() }) { Text("Later month") }
                }
                lastClose?.let { Text("Last close · $it", style = MaterialTheme.typography.bodySmall) }
                if (isClosed) OutlinedTextField(reason, { reason = it.take(240) },
                    label = { Text("Reason for reopening") }, isError = missing && reason.isBlank(),
                    supportingText = { Text("Required for the audit history") },
                    colors = app.fynlo.ui.components.lightFieldColors(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Month review", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                        CloseMetricRow("Entries", transactions.size.toString())
                        CloseMetricRow("Income", CurrencyFormatter.detail(income, currencyCode))
                        CloseMetricRow("Expense", CurrencyFormatter.detail(expense, currencyCode))
                        CloseMetricRow("Transfers", transfers.toString())
                    }
                }
                Text(if (isClosed) "Reopen this month to make corrections. Close it again after reviewing Book Check."
                    else "Closing locks entries dated in this month. Reopen the month to make changes.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
    }
}

@Composable
internal fun CloseMetricRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold))
    }
}
