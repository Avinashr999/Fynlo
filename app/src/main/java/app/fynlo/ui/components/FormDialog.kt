package app.fynlo.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight

// Do not pass leftover downward motion from the fields into the sheet.
// A page-up accessibility action must land at the first field and leave Save visible.
// Dragging the header, Back and the explicit close button still dismiss the sheet.
private object FormScrollBoundary : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        Offset(0f, available.y.coerceAtLeast(0f))

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y.coerceAtLeast(0f))
}

/** Shared, keyboard-safe form sheet. The header stays visible while fields scroll. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormDialog(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String = "",
    footer: (@Composable () -> Unit)? = null,
    saving: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val pending by androidx.compose.runtime.rememberUpdatedState(saving)
    ModalBottomSheet(
        onDismissRequest = { if (!pending) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
            confirmValueChange = { value -> !pending || value != androidx.compose.material3.SheetValue.Hidden }),
        sheetMaxWidth = 640.dp,
        modifier = Modifier.fillMaxHeight(),
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        val scroll = rememberScrollState()
        val dragging by scroll.interactionSource.collectIsDraggedAsState()
        val focus = LocalFocusManager.current
        LaunchedEffect(dragging) {
            if (dragging) focus.clearFocus()
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp).heightIn(min = 64.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(48.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        app.fynlo.ui.SheetReceipt()
        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .weight(1f, fill = true)
                .fillMaxWidth()
                .nestedScroll(FormScrollBoundary)
                .verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, bottom = if (footer == null) 24.dp else 8.dp),
        ) {
            content()
        }
        if (footer != null) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { footer() }
        }
    }
}

/**
 * C22 dialog universalization - bold section label inside a [FormDialog]
 * body. Lifts the "Borrower" / "Lend from" / "Interest type" label
 * pattern from the Lending dialog so other migrated forms use the same
 * label style instead of `OutlinedTextField` floating labels.
 *
 * Place above the input it labels; pair with `Spacer(Modifier.height(8.dp))`
 * for consistent rhythm.
 */
@Composable
fun FormSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    )
}

@Composable
fun FormActionRow(
    primaryText: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    primaryEnabled: Boolean = true,
    onCancel: (() -> Unit)? = null,
    cancelText: String = "Cancel",
    destructive: Boolean = false,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onCancel != null) {
            TextButton(onClick = onCancel) {
                Text(cancelText)
            }
        }
        Button(
            onClick = onPrimary,
            enabled = primaryEnabled,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(16.dp),
            colors = formButtonColors(destructive),
        ) {
            Text(
                primaryText,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

@Composable
fun FormPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    saving: Boolean = false,
    review: EntryReview? = null,
) {
    var showing by androidx.compose.runtime.remember(review) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    if (showing && review != null && !saving && enabled) {
        ReviewPage(review, cancel = { showing = false }, accept = {
            if (showing && enabled && !saving) { showing = false; onClick() }
        })
    }
    Button(
        onClick = { focus.clearFocus(); if (review == null) onClick() else showing = true },
        enabled = enabled && !saving,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = if (!saving) formButtonColors(destructive) else ButtonDefaults.buttonColors(
            disabledContainerColor = MaterialTheme.colorScheme.primary,
            disabledContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        if (saving) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp),
                color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
        }
        Text(
            if (saving) text else review?.title ?: text,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}
@Composable
private fun formButtonColors(destructive: Boolean) = ButtonDefaults.buttonColors(
    containerColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    contentColor = if (destructive) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
    disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.76f),
)

/** Form state is transient. On failure the entered fields and the action stay available. */
internal class EntrySubmission {
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun submit(dismiss: () -> Unit, launch: (app.fynlo.delegate.EntryResult) -> Unit) {
        if (saving) return
        saving = true
        error = null
        launch { failure ->
            if (failure == null) dismiss() else {
                saving = false
                error = failure
            }
        }
    }
}
