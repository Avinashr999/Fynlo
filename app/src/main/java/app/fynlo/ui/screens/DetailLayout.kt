package app.fynlo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun Modifier.detailTile(): Modifier = clip(RoundedCornerShape(20.dp))
    .background(MaterialTheme.colorScheme.surface)

@Composable
internal fun DetailHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
}

@Composable
internal fun DetailAmount(value: String, tint: Color = MaterialTheme.colorScheme.onSurface) {
    val style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold)
    if (LocalDensity.current.fontScale > 1.25f || value.length > 24) {
        Text(value, style = MaterialTheme.typography.headlineSmall, color = tint)
    } else {
        Text(value, Modifier.fillMaxWidth().padding(vertical = 4.dp), color = tint,
            style = style, maxLines = 1, autoSize = TextAutoSize.StepBased(15.sp, 34.sp))
    }
}

@Composable
internal fun AmountPair(first: String, left: String, second: String, right: String,
    leftTint: Color = MaterialTheme.colorScheme.onSurface,
    rightTint: Color = MaterialTheme.colorScheme.onSurface) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val vertical = maxWidth < 280.dp || LocalDensity.current.fontScale > 1.15f ||
            maxOf(left.length, right.length) > 13
        @Composable fun value(label: String, amount: String, tint: Color, modifier: Modifier) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(amount, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = tint)
            }
        }
        if (vertical) {
            Column {
                app.fynlo.ui.theme.StatementLine(first, left, leftTint)
                app.fynlo.ui.theme.StatementLine(second, right, rightTint)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                value(first, left, leftTint, Modifier.weight(1f))
                value(second, right, rightTint, Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun CompactFigure(label: String, value: String, tint: Color, modifier: Modifier) {
    Column(modifier.detailTile().padding(horizontal = 8.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(value, style = MaterialTheme.typography.titleMedium, color = tint, fontWeight = FontWeight.SemiBold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            autoSize = TextAutoSize.StepBased(12.sp, 18.sp), maxLines = if (value.length < 11) 1 else 2)
    }
}
