package app.fynlo.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.fynlo.FynloApplication
import app.fynlo.logic.RecurringSchedule
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import app.fynlo.data.FinanceRepository

class RecurringWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app    = context.applicationContext as FynloApplication
        val dao    = app.dao
        val today  = LocalDate.now()
        val recurring = dao.getAllRecurringTransactions().first()
        recurring.filter { RecurringSchedule.due(it, today) }.forEach { template ->
            try {
                app.repository.postScheduledEntry(template, today.toString())
            } catch (e: IllegalArgumentException) {
                android.util.Log.w("Recurring", "Check the account for a scheduled entry.")
            } catch (e: FinanceRepository.ClosedPeriodException) {
                android.util.Log.w("Recurring", "Skipped a closed period.")
            }
        }
        return Result.success()
    }
}
