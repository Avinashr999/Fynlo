package app.fynlo.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fynlo.logic.CurrencyUtils

data class EntryReview(
    val title: String,
    val amount: String,
    val details: List<Pair<String, String>>,
    val confirm: String,
    val note: String = "",
)

@Composable
fun lightFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    errorContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedBorderColor = Color.Transparent,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
fun LightGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), content = content)
    }
}

@Composable
fun LightPair(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1.15f), textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun LightDisclosure(label: String, startOpen: Boolean = false, body: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(startOpen) }
    LightGroup {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = !open },
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                if (open) "Collapse" else "Expand", tint = MaterialTheme.colorScheme.primary)
        }
        androidx.compose.animation.AnimatedVisibility(visible = open) { Column(content = body) }
    }
}

@Composable
fun LightAmount(value: String, currencyCode: String, label: String, symbol: String = CurrencyUtils.symbolFor(currencyCode), signed: Boolean = false, change: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(symbol, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 4.dp))
            val size = when { value.length > 13 -> 23.sp; value.length > 9 -> 30.sp; else -> 40.sp }
            val style = MaterialTheme.typography.headlineLarge.copy(fontSize = size, lineHeight = size * 1.25f,
                fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            BasicTextField(value, change,
                modifier = Modifier.semantics { contentDescription = label }.widthIn(min = 48.dp).width(IntrinsicSize.Min)
                    .heightIn(min = 48.dp),
                textStyle = style, singleLine = true, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(keyboardType = if (signed) KeyboardType.Text else KeyboardType.Decimal),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isBlank()) Text("0", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        inner()
                    }
                })
        }
    }
}

@Composable
internal fun ReviewPage(review: EntryReview, cancel: () -> Unit, accept: () -> Unit) {
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
                    Text(review.title, Modifier.padding(horizontal = 44.dp), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    IconButton(onClick = cancel, modifier = Modifier.align(Alignment.CenterStart)) {
                        Icon(Icons.Default.ChevronLeft, "Edit details")
                    }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(review.amount, Modifier.padding(vertical = 28.dp), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    LightGroup {
                        review.details.filter { it.second.isNotBlank() }.forEachIndexed { i, pair ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                            LightPair(pair.first, if (pair.first.contains("date", ignoreCase = true))
                                entryDate(pair.second) else pair.second)
                        }
                    }
                    if (review.note.isNotBlank()) Text(review.note, Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = cancel) { Text("Make changes") }
                FormPrimaryButton(review.confirm, accept)
            }
        }
    }
}

@Composable
internal fun ProofPicker(label: String?, onSelected: (Triple<String, String, String>) -> Unit, remove: () -> Unit) {
    val resolver = androidx.compose.ui.platform.LocalContext.current.contentResolver
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching { resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "Proof"
            onSelected(Triple(name, resolver.getType(uri).orEmpty(), uri.toString()))
        }
    }
    LightGroup {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { picker.launch(arrayOf("*/*")) },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.AttachFile, null)
            Text(label ?: "Attach proof", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (label != null) IconButton(onClick = remove) { Icon(Icons.Default.Close, "Remove proof") }
            else Icon(Icons.Default.ChevronRight, null)
        }
    }
}

/** Read-only choices keep the whole value accessible, including long account names. */
@Composable
internal fun LightChoiceRow(label: String, value: String, modifier: Modifier,
    expanded: Boolean = false, date: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val symbol = when {
        date -> Icons.Default.CalendarMonth
        label.contains("account", true) || label.contains("bank", true) ||
            label.contains("from", true) || label.contains("deposit", true) -> Icons.Default.AccountBalanceWallet
        label.contains("borrower", true) || label.contains("lender", true) -> Icons.Default.Person
        label.contains("interest", true) -> Icons.Default.Percent
        else -> Icons.Default.Category
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.surface) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(symbol, null, Modifier.size(19.dp), tint = colors.onSurfaceVariant)
            BoxWithConstraints(Modifier.weight(1f)) {
                val stack = maxWidth < 224.dp || label.length + value.length > 31 ||
                    androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
                if (stack) {
                    Column {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant)
                        Text(value, Modifier.weight(1.1f), textAlign = TextAlign.End,
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                if (date) "Pick date" else null, Modifier.size(20.dp), tint = colors.primary)
        }
    }
}
