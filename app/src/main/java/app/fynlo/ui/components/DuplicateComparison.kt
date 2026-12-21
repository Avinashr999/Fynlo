package app.fynlo.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fynlo.data.model.Transaction
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.DuplicatePair
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun Transaction.fields(currency: String, pending: Boolean): List<Pair<String, String>> {
    val account = listOf(fromAcct, toAcct).filter { it.isNotBlank() }.joinToString(" → ")
    val entered = when {
        pending -> "Not saved yet"
        createdAt <= 0L -> "Not recorded"
        else -> Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm:ss"))
    }
    return listOf(
        "Amount" to CurrencyFormatter.exact(amount, currency),
        "Transaction date" to date, "Entered" to entered, "Account" to account,
        "Category" to category, "Reference" to ref, "Description" to desc, "Notes" to notes,
    )
}

@Composable
internal fun DuplicateComparison(
    pair: DuplicatePair, currency: String, candidateLabel: String,
    separate: Boolean, onSeparate: () -> Unit, originalPending: Boolean = false,
    candidatePending: Boolean = false, savedPair: Boolean = false,
) {
    var open by remember(pair) { mutableStateOf(false) }
    val left = pair.original.fields(currency, originalPending)
    val right = pair.candidate.fields(currency, candidatePending)
    val originalLabel = if (originalPending) "Earlier CSV row" else "Original"
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Possible duplicate", style = MaterialTheme.typography.titleSmall)
            Text("Same date, amount and account", style = MaterialTheme.typography.bodySmall)
            @Composable fun columns(a: String, b: String) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(a, b).forEach {
                        Text(it.ifBlank { "—" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            columns(originalLabel, candidateLabel)
            left.forEachIndexed { index, (label, value) ->
                HorizontalDivider()
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                columns(value, right[index].second)
            }
            TextButton(onClick = { open = true }) { Text("Open original") }
            if (savedPair) {
                OutlinedButton(onClick = onSeparate) { Text("Separate purchase") }
                Text("Keep both entries and dismiss this pair on this device.", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = separate, onCheckedChange = { onSeparate() })
                    Text("Separate purchase", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(originalLabel + " · " + pair.original.type) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (left + listOf("Person" to pair.original.person, "Tags" to pair.original.tags,
                    "Entry ID" to pair.original.id)).forEach { (name, value) ->
                    Text(name, style = MaterialTheme.typography.labelSmall)
                    Text(value.ifBlank { "—" })
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Back to comparison") } },
    )
}
