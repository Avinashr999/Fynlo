package app.fynlo.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.fynlo.FynloApplication
import app.fynlo.data.model.RecurringTransaction
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.format.DateTimeFormatter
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
        recurring.filter { it.isActive && shouldRunToday(it, today) }.forEach { template ->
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

    private fun shouldRunToday(r: RecurringTransaction, today: LocalDate): Boolean {
        if (r.lastRun == today.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))) return false
        // C22 Stage 2 (3.2.47) — last-day-of-month support per audit §C22 #218.
        // If the user picked day 29/30/31, fire on the actual last day for
        // months that are shorter (Feb 28, Apr/Jun/Sep/Nov 30). Computed as
        // min(target, monthLength) so day 31 → Feb 28, Apr 30; day 28 →
        // Feb 28 always. Days 1-27 fire on the exact target day as before.
        val targetDay = minOf(r.dayOfMonth, today.lengthOfMonth())
        return when (r.frequency) {
            "Daily"   -> true
            "Weekly"  -> today.dayOfWeek.value == 1  // Monday
            "Monthly" -> today.dayOfMonth == targetDay
            "Yearly"  -> today.dayOfMonth == targetDay && today.monthValue == 1
            else      -> false
        }
    }
}
