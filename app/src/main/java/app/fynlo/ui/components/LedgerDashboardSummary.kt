package app.fynlo.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import java.time.LocalDate
import app.fynlo.data.model.NetWorthSnapshot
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
    trend: List<NetWorthSnapshot> = emptyList(),
    onNetWorth: () -> Unit,
    onExplain: () -> Unit = onNetWorth,
    onAssets: () -> Unit,
    onDebts: () -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface,
        shadowElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onNetWorth),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Net worth", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (trend.size >= 2) Text("6 months", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 6.dp))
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
        Text(fynloMoney(netWorth), Modifier.fillMaxWidth().clickable(onClick = onExplain),
            style = MaterialTheme.typography.displaySmall, maxLines = 1,
            autoSize = TextAutoSize.StepBased(13.sp, 40.sp), fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = emphasis.value))
        if (trend.size >= 2) WorthTrace(trend, onNetWorth)
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SummaryValue("Assets", assets, Modifier.weight(1f), onAssets)
            SummaryValue("Debts", debts, Modifier.weight(1f), onDebts, right = true)
        }
        Text(freshness, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    }
}

// Preserve the formatter's exact text, including tiny amounts and locale-specific separators.
internal fun fynloMoney(value: String) = buildAnnotatedString {
    val split = value.indexOfLast { it == '.' || it == ',' }
    if (split > 0 && value.length - split == 3 && value.takeLast(2).all { it.isDigit() }) {
        append(value.take(split))
        withStyle(SpanStyle(fontSize = 0.72.em)) { append(value.drop(split)) }
    } else append(value)
}

@Composable
private fun WorthTrace(points: List<NetWorthSnapshot>, onOpen: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    val dates = remember(points) { points.map { LocalDate.parse(it.date).toEpochDay() } }
    Canvas(Modifier.fillMaxWidth().height(76.dp).clickable(onClick = onOpen).padding(horizontal = 5.dp, vertical = 10.dp)) {
        val low = points.minOf { it.netWorth }
        val span = points.maxOf { it.netWorth } - low
        val days = (dates.last() - dates.first()).coerceAtLeast(1)
        var last = Offset.Zero
        val trace = Path()
        points.forEachIndexed { i, point ->
            val x = size.width * (dates[i] - dates.first()).toFloat() / days.toFloat()
            val y = size.height * if (span > 0) 1f - ((point.netWorth - low) / span).toFloat() else 0.5f
            if (i == 0) trace.moveTo(x, y) else trace.lineTo(x, y)
            last = Offset(x, y)
        }
        drawPath(trace, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        trace.lineTo(size.width, size.height)
        trace.lineTo(0f, size.height)
        trace.close()
        drawPath(trace, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(color.copy(alpha = .13f), color.copy(alpha = 0f))))
        drawCircle(color, radius = 3.dp.toPx(), center = last)
    }
}

@Composable
private fun SummaryValue(label: String, value: String, modifier: Modifier, onClick: () -> Unit, right: Boolean = false) {
    Column(modifier.clickable(onClick = onClick).heightIn(min = 52.dp), horizontalAlignment = if (right) Alignment.End else Alignment.Start, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(fynloMoney(value), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 20.sp))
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
