package app.fynlo.delegate

import app.fynlo.data.model.ProofAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import app.fynlo.logic.Ids

internal sealed interface CorrectionState {
    data object Idle : CorrectionState
    data object Busy : CorrectionState
    data class Review(val plan: app.fynlo.data.CorrectionPlan, val project: String) : CorrectionState
    data class Message(val text: String) : CorrectionState
}

class BookRepairDelegate(private val ctx: ViewModelContext) {
    private val engine = app.fynlo.data.CorrectionEngine(ctx.repository, ctx.context.noBackupFilesDir, app.fynlo.data.DeviceCorrections)

    internal suspend fun recoverable(id: String, project: String) =
        kotlinx.coroutines.withContext(Dispatchers.IO) { engine.recoverable(id, project) }
    private val state = kotlinx.coroutines.flow.MutableStateFlow<CorrectionState>(CorrectionState.Idle)
    internal val correction: kotlinx.coroutines.flow.StateFlow<CorrectionState> = state

    internal fun dismiss() {
        if (state.value != CorrectionState.Busy) state.value = CorrectionState.Idle
    }

    private fun run(expected: CorrectionState, work: suspend () -> CorrectionState) {
        if (!state.compareAndSet(expected, CorrectionState.Busy)) return
        ctx.scope.launch(Dispatchers.IO) {
            state.value = try {
                work()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                CorrectionState.Message("No correction saved. " + when (e) {
                    is java.io.FileNotFoundException -> "Backup unavailable. Check device storage."
                    is java.io.IOException -> "Backup could not be verified. Check free space."
                    else -> e.message ?: "Check the entries and preview again."
                })
            }
        }
    }

    internal fun preview(title: String, simulate: suspend app.fynlo.data.FinanceRepository.() -> Unit) {
        val project = ctx.currentProjectId()
        run(CorrectionState.Idle) {
            val plan = engine.preview(title, simulate)
            if (plan.entries().isEmpty()) CorrectionState.Message("No corrections needed. Nothing was saved.")
            else CorrectionState.Review(plan, project)
        }
    }

    internal fun previewAccount(previous: app.fynlo.data.model.Account, account: app.fynlo.data.model.Account, close: Boolean) {
        preview("Correct account balance") {
            check(previous.id == account.id && dao.getAccountById(previous.id) == previous)
            val normalized = account.copy(projectId = previous.projectId, createdAt = previous.createdAt)
            upsertAccount(normalized.copy(balance = previous.balance))
            quickEditBalance(account.name, account.balance, previous.balance, previous.id)
            if (close) {
                require(kotlin.math.abs(account.balance) <= 0.005)
                val marker = "[fynlo:closed-account]"
                if (!normalized.notes.contains(marker)) upsertAccount(normalized.copy(notes = (normalized.notes + " " + marker).trim()))
            }
        }
    }

    internal fun reviewBooks() = preview("Book check") {
        app.fynlo.data.simulateBookCheck(this)
    }

    internal fun reviewTotals() = preview("Rebuild totals") {
        fixPaidDoubleCount()
        repairAccountBalanceDriftFromLedger()
    }

    internal fun recover() = run(CorrectionState.Idle) {
        CorrectionState.Review(engine.recovery(), ctx.currentProjectId())
    }

    internal fun approve(review: CorrectionState.Review, onSaved: () -> Unit = {}) = run(review) {
        check(ctx.currentProjectId() == review.project) { "Project changed. Preview again." }
        engine.apply(review.plan, review.project)
        ctx.onEntry(EntrySaved("Changes saved", ledger = review.project))
        onSaved()
        CorrectionState.Message("Correction saved and checked. A verified backup is on this device.")
    }

    internal fun reviewIssue(project: String, issue: app.fynlo.logic.LedgerIssue, key: String,
        decision: String, explanation: String) {
        ctx.runMoneyAction {
            check(ctx.currentProjectId() == project) { "Ledger changed. Review again." }
            ctx.repository.saveReview(project, issue, key, decision, explanation)
            ctx.onEntry(EntrySaved("Review saved", ledger = ctx.currentProjectId()))
        }
    }

    fun closeMonth(month: String, note: String = "") {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.closeMonth(ctx.currentProjectId(), month, note)
            ctx.onEntry(EntrySaved("Month closed", ledger = ctx.currentProjectId()))
        }
    }

    fun reopenMonth(month: String, note: String = "") {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.reopenMonth(ctx.currentProjectId(), month, note)
            ctx.onEntry(EntrySaved("Month reopened", ledger = ctx.currentProjectId()))
        }
    }

    fun undoLastMoneyAction() {
        ctx.runMoneyAction {
            val dao = ctx.repository.dao
            val last = dao.getAllAuditEventsOnce().filterNot { it.entityType in setOf("book_review", "period_review", "entry_review") }.maxByOrNull { it.timestamp }
            if (last?.entityType == "correction") {
                if (last.action == "APPLY") recover()
                else ctx.showFeedback("The last correction was already recovered.")
                return@runMoneyAction
            }
            val undone = ctx.repository.undoLastMoneyAction()
            if (undone) ctx.onEntry(EntrySaved("Last action undone")) else ctx.showFeedback("No recent action to undo")
        }
    }

    fun resolveSyncConflict(id: String, resolution: String) {
        ctx.runMoneyAction {
            ctx.repository.resolveSyncConflict(id, resolution)
            val message = when (resolution) {
                "KeepPhone" -> "Phone copy kept"
                "KeepCloud" -> "Cloud copy applied to this phone"
                else -> "Conflict marked as reviewed"
            }
            ctx.showFeedback(message)
        }
    }

    fun addProofAttachment(
        ownerType: String,
        ownerId: String,
        displayName: String,
        mimeType: String,
        localUri: String,
        note: String = "",
    ) {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.addProofAttachment(
                ProofAttachment(
                    id = Ids.newId(),
                    ownerType = ownerType,
                    ownerId = ownerId,
                    displayName = displayName.ifBlank { "Proof attachment" },
                    mimeType = mimeType,
                    localUri = localUri,
                    note = note,
                    projectId = ctx.currentProjectId(),
                )
            )
            ctx.onEntry(EntrySaved("Proof attached", ledger = ctx.currentProjectId()))
        }
    }

    fun deleteProofAttachment(id: String) {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.deleteProofAttachment(id)
            ctx.onEntry(EntrySaved("Proof removed", ledger = ctx.currentProjectId()))
        }
    }
}
