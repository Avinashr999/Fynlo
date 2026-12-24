package app.fynlo.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import app.fynlo.ui.components.FynloBrandMark
import app.fynlo.ui.theme.LedgerPending

@Composable
internal fun LightTabs(route: String?, select: (Screen) -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically) {
        homeTabs.forEach { page ->
            val active = page.route == route
            val fill by animateColorAsState(if (active) MaterialTheme.colorScheme.surfaceContainerHigh
                else Color.Transparent, tween(180), label = "Tab fill")
            Box(Modifier.weight(if (page == Screen.Accounts) 1.23f else 1f)
                .heightIn(min = 48.dp).clip(CircleShape)
                .selectable(active, role = Role.Tab, onClick = { select(page) }), contentAlignment = Alignment.Center) {
                Text(page.label, Modifier.fillMaxWidth().background(fill, CircleShape).padding(horizontal = 4.dp, vertical = 7.dp),
                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    fontWeight = FontWeight.Bold, maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 18.sp))
            }
        }
    }
}

@Composable
internal fun LightDock(
    receipt: app.fynlo.delegate.EntrySaved?, currency: String,
    showDock: Boolean, selectedRoute: String?, collapsed: Boolean, count: Int?,
    onExpand: () -> Unit, onReview: () -> Unit, onSelect: (Screen) -> Unit,
) {
    if (!showDock) return
    val color = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AnimatedVisibility(collapsed, enter = expandHorizontally(tween(200)) + fadeIn(),
                exit = shrinkHorizontally(tween(200)) + fadeOut()) {
                Surface(onClick = onExpand, shape = CircleShape, color = color.surface, shadowElevation = 1.dp,
                    modifier = Modifier.size(56.dp).semantics { contentDescription = "Expand navigation" }) {
                    Box(contentAlignment = Alignment.Center) { FynloBrandMark(size = 30.dp) }
                }
            }
            AnimatedContent(targetState = receipt, modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    (fadeIn(tween(155, 65)) + slideInVertically(tween(245)) { it / 4 } +
                        scaleIn(tween(225), initialScale = .93f)) togetherWith
                        (fadeOut(tween(110)) + slideOutVertically(tween(165)) { it / 6 })
                }, label = "Save confirmation") { saved ->
            if (saved != null) EntryConfirmation(saved, currency)
            else Surface(onClick = onReview, shape = CircleShape, color = color.surface, shadowElevation = 1.dp,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Verified, null, Modifier.size(20.dp))
                    Text("Book Check", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    if (count != null) {
                        Box(Modifier.size(6.dp).background(if (count == 0) color.primary else LedgerPending, CircleShape))
                        Text(if (count == 0) "All clear" else "$count to review", style = MaterialTheme.typography.bodyMedium,
                            color = color.onSurfaceVariant)
                    }
                }
            }
            }
        }
        AnimatedVisibility(!collapsed, enter = expandVertically(tween(240)) + fadeIn(tween(150)),
            exit = shrinkVertically(tween(240)) + fadeOut(tween(130))) {
            Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = CircleShape,
                color = color.surface, shadowElevation = 2.dp) {
                Row(Modifier.fillMaxWidth().padding(4.dp).selectableGroup()) {
                    bottomNavItems.forEach { page ->
                        val active = if (page == Screen.Home) homeTabs.any { it.route == selectedRoute }
                            else page.route == selectedRoute
                        val fill by animateColorAsState(if (active) color.surfaceContainerHigh else Color.Transparent,
                            tween(180), label = "Dock selection")
                        Box(Modifier.weight(1f).height(52.dp).clip(CircleShape).background(fill)
                            .selectable(active, role = Role.Tab, onClick = { onSelect(page) })
                            .semantics { contentDescription = page.label },
                            contentAlignment = Alignment.Center) {
                            if (page == Screen.Home) FynloBrandMark(size = 30.dp)
                            else DockGlyph(page)
                        }
                    }
                }
            }
        }
    }
}

/** The outlined wallet, portfolio and dot calendar have the same stroke and optical weight. */
@Composable
private fun DockGlyph(page: Screen) {
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(28.dp)) {
        val unit = size.width / 24f
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(x: Int, y: Int, x1: Int, y1: Int) =
            drawLine(ink, point(x,y), point(x1,y1), unit * 1.8f, StrokeCap.Round)
        fun frame(x: Int, y: Int, w: Int, h: Int) {
            drawRoundRect(ink, point(x,y), androidx.compose.ui.geometry.Size(w*unit, h*unit),
                androidx.compose.ui.geometry.CornerRadius(3*unit),
                style = androidx.compose.ui.graphics.drawscope.Stroke(unit * 1.8f))
        }
        when (page) {
            Screen.Spend -> {
                frame(4,7,16,15)
                line(7,4,17,4); line(9,1,15,1)
                line(9,11,15,11); line(9,14,15,14)
                line(12,11,13,13); line(13,13,10,16); line(10,16,13,19)
            }
            Screen.Calendar -> {
                frame(2,5,20,17)
                line(7,2,7,7); line(17,2,17,7); line(2,10,22,10)
                for (x in listOf(7,12,17)) for (y in listOf(14,18)) drawCircle(ink, unit*1.25f, point(x,y))
            }
            else -> {
                line(2,12,2,3); line(2,3,16,3); line(16,3,16,7)
                line(7,3,7,7); line(11,3,11,9)
                line(2,17,8,11); line(8,11,12,15); line(12,15,22,5)
                line(18,5,22,5); line(22,5,22,9)
                line(2,17,2,21); line(2,21,19,21); line(19,21,19,13)
            }
        }
    }
}
