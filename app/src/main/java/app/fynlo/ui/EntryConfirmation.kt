package app.fynlo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fynlo.delegate.EntrySaved
import app.fynlo.logic.CurrencyFormatter

internal val CheckProgress = androidx.compose.ui.semantics.SemanticsPropertyKey<Float>("FynloCheckProgress")
internal val CheckLabel = androidx.compose.ui.semantics.SemanticsPropertyKey<String>("FynloCheckLabel")

// A modal owns a separate Android window. Only the front layer presents the receipt.
internal class ReceiptLayer(val owners: MutableList<Any>, val entry: EntrySaved?, val code: String)
internal val LocalReceiptLayer = compositionLocalOf<ReceiptLayer?> { null }

@Composable
internal fun SheetReceipt() {
    val layer = LocalReceiptLayer.current ?: return
    val token = remember { Any() }
    DisposableEffect(layer.owners) {
        layer.owners.add(token)
        onDispose { layer.owners.remove(token) }
    }
    if (layer.owners.lastOrNull() === token) {
        layer.entry?.let { EntryConfirmation(it, layer.code, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
    }
}

/** Elapsed time comes from Compose's frame clock, including the system animation scale. */
@Composable
internal fun EntryConfirmation(entry: EntrySaved, currency: String, modifier: Modifier = Modifier) {
    val progress = remember(entry) { Animatable(0f) }
    val haptics = LocalHapticFeedback.current
    val locale = LocalLocale.current.platformLocale
    val label = entry.amount?.let { entry.label + "  ·  " + CurrencyFormatter.exact(it, currency, locale) } ?: entry.label
    LaunchedEffect(entry) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        progress.animateTo(1f, tween(245, delayMillis = 80, easing = FastOutSlowInEasing))
    }
    val colors = MaterialTheme.colorScheme
    Surface(modifier.semantics {
        liveRegion = LiveRegionMode.Polite
        this[CheckProgress] = progress.value
        this[CheckLabel] = entry.label
    },
        color = colors.surface.copy(alpha = .98f), shadowElevation = 4.dp, shape = CircleShape) {
        Row(Modifier.heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Canvas(Modifier.size(30.dp)) {
                val r = size.minDimension / 2
                drawCircle(colors.primary.copy(alpha = .12f), r)
                drawCircle(colors.primary, r * .8f)
                val a = center + Offset(-r * .36f, 0f)
                val b = center + Offset(-r * .10f, r * .25f)
                val c = center + Offset(r * .39f, -r * .27f)
                val v = progress.value
                if (v > 0f) drawLine(colors.onPrimary, a, a + (b-a) * (v / .35f).coerceAtMost(1f),
                    2.4.dp.toPx(), StrokeCap.Round)
                if (v > .35f) drawLine(colors.onPrimary, b, b + (c-b) * ((v-.35f)/.65f),
                    2.4.dp.toPx(), StrokeCap.Round)
            }
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                color = colors.onSurface)
        }
    }
}
