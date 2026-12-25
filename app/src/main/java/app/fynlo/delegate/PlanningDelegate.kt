package app.fynlo.delegate

import app.fynlo.data.model.Person
import app.fynlo.data.model.Budget
import app.fynlo.data.model.Goal
import app.fynlo.data.model.RecurringTransaction
import app.fynlo.data.ProjectScope
import app.fynlo.logic.RecurringSchedule
import kotlinx.coroutines.flow.first
import java.time.LocalDate

class PlanningDelegate(private val ctx: ViewModelContext) {

    fun addPerson(person: Person, completed: EntryResult? = null) {
        ctx.record("Contact saved", completed = completed) {
            ctx.repository.insertPerson(person.copy(projectId = ctx.currentProjectId()))
        }
    }

    fun updatePerson(person: Person, completed: EntryResult? = null) {
        ctx.record("Contact updated", completed = completed) {
            ctx.repository.insertPerson(person.copy(projectId = ctx.currentProjectId(), updatedAt = System.currentTimeMillis()))
        }
    }

    fun deletePerson(person: Person) {
        ctx.record("Contact deleted") { ctx.repository.deletePerson(person) }
    }

    fun addBudget(budget: Budget, completed: EntryResult? = null) {
        ctx.record("Budget saved", budget.limitAmount, completed = completed) {
            ctx.repository.insertBudget(budget.copy(projectId = ctx.currentProjectId()))
        }
    }

    fun deleteBudget(budget: Budget) {
        ctx.record("Budget deleted") { ctx.repository.deleteBudget(budget) }
    }
    
    fun addGoal(goal: Goal, completed: EntryResult? = null) {
        ctx.record("Goal saved", goal.targetAmount, completed = completed) {
            ctx.repository.insertGoal(goal.copy(projectId = ctx.currentProjectId()))
        }
    }

    fun deleteGoal(goal: Goal) {
        ctx.record("Goal deleted") { ctx.repository.deleteGoal(goal) }
    }
    
    fun addRecurringTransaction(r: RecurringTransaction, completed: EntryResult? = null) {
        val entry = r.copy(projectId = ctx.currentProjectId())
        ctx.record("Recurring entry saved", completed = completed) {
            ctx.repository.insertRecurringTransaction(entry)

        }
    }

    fun deleteRecurringTransaction(r: RecurringTransaction) {
        ctx.record("Recurring entry deleted") { ctx.repository.deleteRecurringTransaction(r) }
    }

    fun triggerDueRecurring(automatic: Boolean) {
        val project = ctx.currentProjectId()
        ctx.runMoneyAction {
            val today = LocalDate.now()
            val entries = ctx.repository.getAllRecurringTransactions().first().filter {
                ProjectScope.belongsToSelectedProject(it.projectId, project) && RecurringSchedule.due(it, today)
            }
            var posted = 0
            var skipped = 0
            for (entry in entries) {
                try {
                    if (ctx.repository.postScheduledEntry(entry, today.toString())) posted++
                } catch (_: IllegalArgumentException) {
                    skipped++
                } catch (_: app.fynlo.data.FinanceRepository.ClosedPeriodException) {
                    skipped++
                }
            }
            if (posted > 0) ctx.onEntry(EntrySaved(if (posted == 1) "1 recurring entry posted" else "$posted recurring entries posted", ledger = project))
            if (posted == 0 || skipped > 0) recurringFeedback(posted, skipped, automatic)?.let(ctx.showFeedback)
        }
    }
}

internal fun recurringFeedback(posted: Int, skipped: Int, automatic: Boolean): String? = when {
    skipped > 0 -> "Posted $posted, skipped $skipped. Check accounts and closed periods."
    posted > 0 -> "Recurring entries posted: $posted"
    automatic -> null
    else -> "No recurring entries due."
}
