package app.fynlo.delegate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Main-thread form completion. Null means the database accepted the write. */
typealias EntryResult = (String?) -> Unit

/** One transient receipt per local user intent. It never represents a server acknowledgement. */
class EntrySaved(val label: String, val amount: Double? = null, val ledger: String? = null) {
    internal fun visibleIn(current: String, privateMode: Boolean): Boolean =
        !privateMode && (ledger == null || ledger == current.ifBlank { "personal" })
}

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
    finish: (suspend (String?) -> Unit)? = null,
    write: suspend () -> Unit,
) {
    try {
        write()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (finish == null) throw error
        finish(error.message ?: "Couldn’t save this entry. Try again.")
        return
    }
    finish?.invoke(null)
    notify(event)
}

/** Keep repository transactions intact. Failures propagate to the existing error handler. */
internal fun ViewModelContext.record(
    label: String,
    amount: Double? = null,
    completed: EntryResult? = null,
    write: suspend () -> Unit,
) {
    val project = currentProjectId()
    runMoneyAction {
        val finish: (suspend (String?) -> Unit)? = if (completed == null) null else { error ->
            withContext(Dispatchers.Main.immediate) { completed(error) }
        }
        afterEntryWrite(EntrySaved(label, amount, project), onEntry, finish) {
            check(project == currentProjectId()) { "Ledger changed. Reopen the entry." }
            write()
        }
    }
}
