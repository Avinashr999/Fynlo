package app.fynlo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun LoanFilterTabs(options: List<String>, selectedIndex: Int, onSelected: (Int) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().selectableGroup()
        .background(colors.surfaceContainerHigh, RoundedCornerShape(14.dp)).padding(3.dp)) {
        options.forEachIndexed { i, label ->
            val selected = i == selectedIndex
            val fill = androidx.compose.animation.animateColorAsState(
                if (selected) colors.surface else androidx.compose.ui.graphics.Color.Transparent,
                label = "Selected segment",
            )
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(11.dp))
                .background(fill.value).selectable(selected, role = Role.Tab, onClick = { onSelected(i) })
                .padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) colors.onSurface else colors.onSurfaceVariant)
            }
        }
    }
}

/** One readable layout for both sides of the loan book; no money is derived here. */
@Composable
fun LoanLedgerRow(
    name: String, amount: String, amountLabel: String, dateLabel: String, accountLabel: String,
    principal: String, interest: String, overdue: Boolean, onClick: () -> Unit,
    collectionsLabel: String = "",
) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
        .background(MaterialTheme.colorScheme.surface).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(dateLabel, style = MaterialTheme.typography.bodySmall,
                    color = if (overdue) androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.error, 0.65f) else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(amount, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    autoSize = TextAutoSize.StepBased(11.sp, 17.sp), maxLines = 1, textAlign = TextAlign.End)
                Text(amountLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (principal.isNotEmpty()) {
            Text("Principal $principal  ·  Interest $interest", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (collectionsLabel.isNotBlank()) Text(collectionsLabel, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (accountLabel.isNotBlank()) Text(accountLabel, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun LoanListTools(filters: List<Pair<String, Int>>, selected: String, select: (String) -> Unit,
    query: String, clear: () -> Unit, description: String, search: @Composable () -> Unit) {
    var open by remember { mutableStateOf(query.isNotBlank()) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LoanFilterTabs(filters.map { (label, count) -> "$label  $count" },
                filters.indexOfFirst { it.first == selected }.coerceAtLeast(0),
                { select(filters[it].first) }, Modifier.weight(1f))
            FilledTonalIconButton(onClick = {
                if (open) clear()
                open = !open
            }, modifier = Modifier.size(48.dp), shape = RoundedCornerShape(16.dp)) {
                Icon(if (open) Icons.Default.Close else Icons.Default.Search,
                    if (open) "Clear and close search" else description)
            }
        }
        if (open) search()
    }
}
