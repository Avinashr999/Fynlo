package app.fynlo.delegate

/** One transient receipt per local user intent. It never represents a server acknowledgement. */
class EntrySaved(val label: String, val amount: Double? = null, val ledger: String? = null)

internal fun entryLabel(kind: String) = when (kind.lowercase()) {
    "income", "received" -> "Income recorded"
    "expense", "spent" -> "Expense saved"
    "transfer", "moved" -> "Transfer recorded"
    "lent" -> "Loan added"
    "borrowed" -> "Debt added"
    else -> "Entry saved"
}

internal suspend fun afterEntryWrite(
    event: EntrySaved,
    notify: (EntrySaved) -> Unit,
    write: suspend () -> Unit,
) {
    write()
    notify(event)
}

/** Keep repository transactions intact. Failures propagate to the existing error handler. */
internal fun ViewModelContext.record(
    label: String,
    amount: Double? = null,
    write: suspend () -> Unit,
) {
    val project = currentProjectId()
    runMoneyAction {
        check(project == currentProjectId()) { "Ledger changed. Reopen the entry." }
        afterEntryWrite(EntrySaved(label, amount, project), onEntry, write)
    }
}
