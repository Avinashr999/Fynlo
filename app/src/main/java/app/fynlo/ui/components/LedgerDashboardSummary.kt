package app.fynlo.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Percent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp

@Composable
fun LedgerDashboardSummary(
    netWorth: String,
    assets: String,
    debts: String,
    freshness: String,
    onNetWorth: () -> Unit,
    onExplain: () -> Unit = onNetWorth,
    onAssets: () -> Unit,
    onDebts: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onNetWorth),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Net worth", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Default.History, "Net worth history", Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary)
        }
        // Animate emphasis, never intermediate money values or previously visible private amounts.
        val emphasis = remember { Animatable(1f) }
        LaunchedEffect(netWorth) {
            if (netWorth != "Hidden") {
                emphasis.snapTo(0.78f)
                emphasis.animateTo(1f, androidx.compose.animation.core.tween(200))
            } else emphasis.snapTo(1f)
        }
        Text(netWorth, Modifier.fillMaxWidth().clickable(onClick = onExplain),
            style = MaterialTheme.typography.displaySmall, maxLines = 1,
            autoSize = TextAutoSize.StepBased(15.sp, 34.sp), fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary.copy(alpha = emphasis.value))
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SummaryValue("Assets", assets, Modifier.weight(1f), onAssets)
            SummaryValue("Debts", debts, Modifier.weight(1f), onDebts)
        }
        Text(freshness, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SummaryValue(label: String, value: String, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick).heightIn(min = 56.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 1, autoSize = TextAutoSize.StepBased(11.sp, 17.sp))
    }
}

@Composable
fun LedgerInterestToday(earned: String, owed: String, net: String) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { showDetails = true }.heightIn(min = 64.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Default.Percent, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("Interest today", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text("Earned $earned  /  Owed $owed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Default.ChevronRight, "Interest details", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    if (showDetails) {
        FormDialog(title = "Interest today", onDismiss = { showDetails = false }) {
            Text("Interest added today to your loans and debts. This is not money received or paid from an account.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            Text("Earned: $earned", style = MaterialTheme.typography.bodyLarge)
            Text("Owed: $owed", style = MaterialTheme.typography.bodyLarge)
            Text("Net worth change: $net", style = MaterialTheme.typography.bodyLarge)
        }
    }
}
