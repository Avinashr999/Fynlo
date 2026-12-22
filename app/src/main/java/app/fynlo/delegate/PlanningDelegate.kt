package app.fynlo.delegate

import app.fynlo.data.model.Person
import app.fynlo.data.model.Budget
import app.fynlo.data.model.Goal
import app.fynlo.data.model.RecurringTransaction
import app.fynlo.data.ProjectScope
import app.fynlo.logic.RecurringSchedule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate

class PlanningDelegate(private val ctx: ViewModelContext) {

    fun addPerson(person: Person) {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.insertPerson(person.copy(projectId = ctx.currentProjectId()))
        }
    }

    fun updatePerson(person: Person) {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.insertPerson(person.copy(projectId = ctx.currentProjectId(), updatedAt = System.currentTimeMillis()))
        }
    }

    fun deletePerson(person: Person) {
        ctx.scope.launch(Dispatchers.IO) { ctx.repository.deletePerson(person) }
    }

    fun addBudget(budget: Budget) {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.insertBudget(budget.copy(projectId = ctx.currentProjectId()))
        }
    }

    fun deleteBudget(budget: Budget) {
        ctx.scope.launch(Dispatchers.IO) { ctx.repository.deleteBudget(budget) }
    }
    
    fun addGoal(goal: Goal) {
        ctx.scope.launch(Dispatchers.IO) {
            ctx.repository.insertGoal(goal.copy(projectId = ctx.currentProjectId()))
        }
    }

    fun deleteGoal(goal: Goal) {
        ctx.scope.launch(Dispatchers.IO) { ctx.repository.deleteGoal(goal) }
    }
    
    fun addRecurringTransaction(r: RecurringTransaction) {
        val entry = r.copy(projectId = ctx.currentProjectId())
        ctx.runMoneyAction {
            ctx.repository.insertRecurringTransaction(entry)
            ctx.showFeedback("Recurring entry added")
        }
    }

    fun deleteRecurringTransaction(r: RecurringTransaction) {
        ctx.scope.launch(Dispatchers.IO) { ctx.repository.deleteRecurringTransaction(r) }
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
            recurringFeedback(posted, skipped, automatic)?.let { ctx.showFeedback(it) }
        }
    }
}

internal fun recurringFeedback(posted: Int, skipped: Int, automatic: Boolean): String? = when {
    skipped > 0 -> "Posted $posted, skipped $skipped. Check accounts and closed periods."
    posted > 0 -> "Recurring entries posted: $posted"
    automatic -> null
    else -> "No recurring entries due."
}
