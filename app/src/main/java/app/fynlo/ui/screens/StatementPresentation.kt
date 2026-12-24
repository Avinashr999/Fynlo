package app.fynlo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fynlo.ui.theme.StatementLine
import androidx.compose.ui.unit.sp
import app.fynlo.ui.theme.LedgerTopBarActionButton

@Composable
internal fun StatementActions(
    onDelete: () -> Unit,
    onWaive: (() -> Unit)? = null,
    onExport: (() -> Unit)? = null,
    onReminder: (() -> Unit)? = null,
    onChangeStatus: (() -> Unit)? = null,
    defaulted: Boolean = false,
    onWriteOff: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        LedgerTopBarActionButton(Icons.Default.MoreVert, "More actions", { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun action(label: String, icon: ImageVector, callback: () -> Unit, destructive: Boolean = false) {
                val tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = { Text(label, color = tint) },
                    leadingIcon = { Icon(icon, null, tint = tint) },
                    onClick = { open = false; callback() },
                )
            }
            onReminder?.let { action("Send reminder", Icons.Default.NotificationsActive, it) }
            onExport?.let { action("Export PDF", Icons.Default.PictureAsPdf, it) }
            onWaive?.let { action("Waive interest", Icons.Default.MoneyOff, it) }
            onChangeStatus?.let {
                action(if (defaulted) "Restore active" else "Mark NPA", Icons.Default.Warning, it)
            }
            if (onReminder != null || onExport != null || onWaive != null || onChangeStatus != null) HorizontalDivider()
            onWriteOff?.let { action("Write off", Icons.Default.MoneyOff, it, true) }
            action("Delete", Icons.Default.Delete, onDelete, true)
        }
    }
}

@Composable
internal fun StatementBalance(total: String, principal: String, interest: String, payable: Boolean, settled: Boolean) {
    Text(if (payable) "Total payable" else "Total receivable",
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(total, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold,
        maxLines = 1, autoSize = TextAutoSize.StepBased(14.sp, 34.sp))
    if (settled) Text("Paid in full", style = MaterialTheme.typography.bodyMedium)
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    StatementLine("Principal remaining", principal)
    StatementLine(if (payable) "Interest payable" else "Interest due", interest)
}
