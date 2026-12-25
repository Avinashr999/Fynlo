package app.fynlo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fynlo.data.UserPreferences
import app.fynlo.data.model.Account
import app.fynlo.data.model.Transaction
import app.fynlo.logic.*
import app.fynlo.ui.components.DatePickerField
import app.fynlo.ui.components.FormDialog
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
internal fun ReconcilePanel(vm: app.fynlo.FinanceViewModel, account: Account, rows: List<Transaction>, currency: String, closingDate: String? = null) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(false) }
    val saved by remember(account.id, account.projectId) { UserPreferences.statementCheck(context, account) }
        .collectAsState(initial = null)
    var open by remember { mutableStateOf(false) }
    fun money(x: Double) = CurrencyFormatter.exact(x, currency)
    val prior = saved
    val comparison = prior?.let { compareStatement(account, rows, it) }
    if (prior != null && comparison != null) {
        Text("${prior.source} · ${app.fynlo.ui.components.entryDate(prior.date)} · Difference ${money(comparison.difference)} · ${comparison.unmatched.size} unchecked",
            color = if (kotlin.math.abs(comparison.difference) >= 0.005) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodySmall)
    }
    TextButton({ open = true }) { Text("Reconcile account") }
    if (!open) return
    var date by remember { mutableStateOf((closingDate ?: prior?.date)?.let { DateUtils.formatToDisplay(it) } ?: todayText()) }
    var raw by remember { mutableStateOf(prior?.takeIf { closingDate == null || it.date == closingDate }?.actual?.let { it.toBigDecimal().stripTrailingZeros().toPlainString() }.orEmpty()) }
    var source by remember { mutableStateOf(prior?.source ?: if (account.type.equals("Cash", true)) "Cash count" else "Bank statement") }
    val day = iso(date)
    var matched by remember(day, source) { mutableStateOf(prior?.takeIf { it.date == day && it.source == source }?.matched.orEmpty()) }
    var onlyOpen by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    val check = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it.toBigDecimal().stripTrailingZeros().scale() <= 2 &&
        day.isNotEmpty() && day <= LocalDate.now().toString() }?.let { StatementCheck(day, it, source, matched) }
    var explanation by remember { mutableStateOf("") }
    val needsExplanation = prior != null && check != null && check.replaces(prior) &&
        comparison != null && kotlin.math.abs(comparison.difference) >= 0.005
    FormDialog("Reconcile ${account.name}", { open = false }, "Local check · no account changes", saving = pending, footer = {
        Button(onClick = {
            if (check != null && !pending) {
                pending = true
                val note = if (needsExplanation && prior != null && comparison != null)
                    "${prior.date} · ${money(comparison.difference)} · ${explanation.trim()}" else prior?.resolution.orEmpty()
                vm.reconcile(account, check.copy(resolution = note)) { failure ->
                    pending = false
                    error = failure != null
                    if (!error) open = false
                }
            }
        }, enabled = !pending && check != null && (!needsExplanation || explanation.isNotBlank()), modifier = Modifier.fillMaxWidth()) { Text("Save check on this device") }
    }) {
        DetailHeading("Closing balance")
        Text("Opening is inferred from current balance minus money in plus money out. Compare against independent evidence at the end of the selected day.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Cash count", "Bank statement").forEach { label ->
                FilterChip(source == label, { source = label }, { Text(label) })
            }
        }
        DatePickerField(date, { date = it }, "Closing date")
        app.fynlo.ui.components.LightAmount(raw, currency, "Actual closing balance") { raw = it }
        if (prior != null && prior.resolution.isNotBlank()) Text("Previous explanation · ${prior.resolution}")
        if (needsExplanation && comparison != null) {
            Text("Explain the previous difference of ${money(comparison.difference)} before replacing this check.")
            OutlinedTextField(explanation, { explanation = it }, label = { Text("Reason or resolution") },
                colors = app.fynlo.ui.components.lightFieldColors(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
        }
        if (error) Text("Could not save. Try again.", color = MaterialTheme.colorScheme.error)
        if (check != null) {
            val result = compareStatement(account, rows, check)
            app.fynlo.ui.components.LightGroup {
                app.fynlo.ui.components.LightPair("Book balance", money(result.book))
                app.fynlo.ui.components.LightPair("Actual minus book", money(result.difference))
            }
            Text("Check each matching entry. Checking a row never adjusts the difference.")
            FilterChip(onlyOpen, { onlyOpen = !onlyOpen }, { Text("Unchecked only (${result.unmatched.size})") })
            val displayed = if (onlyOpen) result.unmatched else rows.filter { it.date <= day }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(displayed, key = { it.id }) { row ->
                    val key = row.checkKey()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(key in matched, { matched = if (it) matched + key else matched - key })
                        val credited = row.toAcctId == account.id || (row.toAcctId.isBlank() && row.toAcct == account.name)
                        Text("${app.fynlo.ui.components.entryDate(row.date)} · ${row.desc.ifBlank { row.category }} · ${money(if (credited) row.amount else -row.amount)} #${row.id.takeLast(6)}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
