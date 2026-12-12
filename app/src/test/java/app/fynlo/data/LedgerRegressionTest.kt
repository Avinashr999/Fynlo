package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.data.remote.SyncProgress
import app.fynlo.data.remote.liveDocumentIds
import app.fynlo.logic.ProfitTotals
import org.junit.Assert.*
import org.junit.Test

class LedgerRegressionTest {
    @Test fun `reconnecting after interrupted upload requires full retry and all listeners`() {
        val tracker = SyncProgress()
        tracker.begin()
        tracker.listener("payments", SyncStatus.Offline)
        tracker.finish(false)
        tracker.begin()
        tracker.finish(true)
        assertFalse(tracker.serverReady.value)
        assertTrue(tracker.status.value is SyncStatus.Error)
        tracker.begin()
        tracker.finish(true, fullUpload = true)
        assertEquals(SyncStatus.Offline, tracker.status.value)
        assertFalse(tracker.serverReady.value)
        tracker.listener("payments", null)
        assertTrue(tracker.serverReady.value)
        assertEquals(SyncStatus.Synced, tracker.status.value)
    }

    @Test fun `cloud replacement cannot prune dated or historical backup collections`() {
        val documents = BackupData(budgets = listOf(Budget("food", 20.0))).liveDocumentIds()
        assertEquals(setOf("food"), documents["budgets"])
        assertTrue(documents.keys.intersect(setOf("net_worth_snapshots", "backups", "backup_meta")).isEmpty())
        assertEquals(16, documents.size)
    }

    @Test fun `startup waits for every listener and pending writes to complete`() {
        val tracker = SyncProgress()
        assertFalse(tracker.serverReady.value)
        tracker.listener("loans", SyncStatus.Initialising)
        tracker.listener("debts", SyncStatus.Offline)
        tracker.listener("loans", null)
        assertFalse(tracker.serverReady.value)
        tracker.begin()
        tracker.listener("debts", null)
        assertFalse(tracker.serverReady.value)
        tracker.finish(true)
        assertTrue(tracker.serverReady.value)
    }

    @Test fun `interest and realized gains count once without principal movements`() {
        val date = "2026-01-01"
        val total = ProfitTotals.calculate(
            listOf(Transaction("a", date, "Income", 150.0, category = "Loan Repayment"),
                Transaction("b", date, "Expense", 100.0, category = "Debt Repayment"),
                Transaction("c", date, "Income", 120.0, category = "Investment Returns"),
                Transaction("d", date, "Expense", 10.0, category = "Interest", tags = "journal_only")),
            listOf(Investment("i","Fund","Fund", invested = 100.0, currentVal = 0.0, date = date, withdrawn = 120.0, realized = 20.0)),
            listOf(Payment("p","l","A", date, "Both", 150.0, 100.0, 50.0)),
            listOf(DebtPayment("q","d","B", date, "Both", 100.0, 90.0, 10.0))
        )
        assertEquals(60.0, total.netProfit, 0.001)
        assertEquals(0.0, total.unrealized, 0.001)
    }

    @Test fun `parallel callbacks cannot hide a failed read or write`() {
        val tracker = SyncProgress()
        tracker.begin()
        tracker.begin()
        tracker.finish(true)
        assertEquals(SyncStatus.Syncing, tracker.status.value)
        tracker.finish(false)
        tracker.listener("accounts", null)
        assertTrue(tracker.status.value is SyncStatus.Error)
        tracker.listener("payments", SyncStatus.Error("Missing"))
        tracker.begin()
        tracker.finish(true, fullUpload = true)
        assertTrue(tracker.status.value is SyncStatus.Error)
        tracker.listener("payments", null)
        assertEquals(SyncStatus.Synced, tracker.status.value)
    }

    @Test fun `stripping version cannot make a hashed backup legacy`() {
        assertEquals(BackupIntegrity.Check.HashMismatch, BackupIntegrity.check(BackupData(contentHash = "bad")))
    }
}
