package app.fynlo.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.Year
import java.time.format.DateTimeFormatter

/**
 * Reusable date picker field.
 * Displays a picker-style field. Tapping opens a Material3 DatePickerDialog.
 * value / onValueChange use "DD-MM-YYYY" format (app's internal format).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickerField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    optional: Boolean = false
) {
    var showPicker by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    // Parse current value to populate the picker
    val chosen = remember(value) { app.fynlo.logic.DateUtils.entryDay(value) ?: LocalDate.now() }
    val initialMillis = chosen.toEpochDay() * 86_400_000L
    val yearRange = remember(chosen) {
        val currentYear = Year.now().value
        minOf(currentYear - 80, chosen.year)..maxOf(currentYear + 50, chosen.year)
    }

    if (showPicker) {
        val state = key(initialMillis) {
            rememberDatePickerState(
                initialSelectedDateMillis = initialMillis,
                yearRange = yearRange,
            )
        }
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            shape = RoundedCornerShape(24.dp),
            colors = DatePickerDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        val d   = LocalDate.ofEpochDay(millis / 86_400_000L)
                        val fmt = DateTimeFormatter.ofPattern("dd-MM-yyyy")
                        onValueChange(d.format(fmt))
                    }
                    showPicker = false
                }) { Text("Use date", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (optional && value.isNotBlank()) {
                        TextButton(onClick = {
                            onValueChange("")
                            showPicker = false
                        }) { Text("Clear") }
                    }
                    TextButton(onClick = { showPicker = false }) { Text("Cancel") }
                }
            }
        ) {
            DatePicker(state = state, colors = DatePickerDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surface,
                selectedDayContainerColor = MaterialTheme.colorScheme.primary,
                selectedDayContentColor = MaterialTheme.colorScheme.onPrimary))
        }
    }

    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LightChoiceRow(if (optional) "$label (optional)" else label.ifBlank { "Date" },
            entryDate(value).ifBlank { if (optional) "None" else "Select date" },
            Modifier.weight(1f).clickable {
                focusManager.clearFocus(force = true)
                showPicker = true
            }, date = true)
        if (optional && value.isNotBlank()) {
            IconButton(onClick = { onValueChange("") }) {
                Icon(Icons.Default.Close, "Clear date", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

internal val LocalEntryDatePattern = androidx.compose.runtime.staticCompositionLocalOf { "dd-MM-yyyy" }

@Composable
internal fun entryDate(value: String): String =
    app.fynlo.logic.DateUtils.entryLabel(value, LocalEntryDatePattern.current)
