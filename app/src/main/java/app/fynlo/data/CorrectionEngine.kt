package app.fynlo.data

import androidx.room.withTransaction
import app.fynlo.data.model.*
import app.fynlo.logic.Ids
import app.fynlo.logic.restorable
import kotlinx.coroutines.flow.first
import java.io.File
import java.time.LocalDate

internal class CorrectionEngine(private val repo: FinanceRepository, directory: File, cipher: CorrectionCipher? = null) {
    private val store = CorrectionStore(File(directory, "corrections"), cipher)
    private val dao = repo.dao
    private val db = repo.correctionDatabase
    private fun today() = LocalDate.now().toString()

    private suspend fun snapshot() = BackupData(
        schemaVersion = BackupIntegrity.CURRENT_SCHEMA_VERSION,
        userId = repo.syncManager.userId,
        accounts = dao.getAllAccountsList().sortedBy { it.id },
        transactions = dao.getAllTransactionsList().sortedBy { it.id },
        debts = dao.getSnapshotDebts().sortedBy { it.id },
        borrowers = dao.getSnapshotBorrowers().sortedBy { it.id },
        payments = dao.getSnapshotPayments().sortedBy { it.id },
        debtPayments = dao.getSnapshotDebtPayments().sortedBy { it.id },
        investments = dao.getSnapshotInvestments().sortedBy { it.id },
        projects = dao.getAllProjects().first().sortedBy { it.id },
        monthlyCloses = dao.getAllMonthlyCloses().first().sortedBy { it.id },
        auditEvents = dao.getAllAuditEventsOnce().sortedBy { it.id },
    )

    private class Rollback(val plan: CorrectionPlan) : RuntimeException()

    // Nested Room writes share the outer transaction. Never commit a simulation or dispatch its sync calls.
    suspend fun preview(title: String, simulate: suspend FinanceRepository.() -> Unit): CorrectionPlan {
        try {
            db.withTransaction {
                val before = snapshot()
                repo.previewRepository().simulate()
                throw Rollback(CorrectionPlan(Ids.newId(), title, today(), before, snapshot()))
            }
        } catch (done: Rollback) {
            return done.plan
        }
    }

    suspend fun recoverable(id: String, project: String): List<Transaction> {
        check(dao.getAllAuditEventsOnce().any {
            it.entityType == "correction" && it.entityId == id && it.projectId == project
        })
        val original = store.load(id).before
        check(original.userId == repo.syncManager.userId)
        val active = dao.getAllTransactionsList().mapTo(hashSetOf()) { it.id }
        return original.transactions.filter {
            it.projectId == project && it.id !in active && it.restorable()
        }.sortedByDescending { it.date }
    }

    suspend fun recovery(): CorrectionPlan = db.withTransaction {
        val current = snapshot()
        val last = current.auditEvents.filter { it.entityType == "correction" }.maxByOrNull { it.timestamp }
        check(last != null && last.action == "APPLY") { "No recent correction available to recover." }
        val saved = store.load(last.entityId)
        check(current.copy(auditEvents = emptyList()) == saved.after.copy(auditEvents = emptyList())) {
            "The ledger changed since this correction. Recovery would overwrite newer records."
        }
        CorrectionPlan(Ids.newId(), "Recover previous values", today(), current,
            saved.before.copy(auditEvents = current.auditEvents), recovery = true)
    }

    suspend fun apply(plan: CorrectionPlan, project: String) {
        var approved: CorrectionPlan? = null
        val session = repo.syncManager
        db.withTransaction {
            val current = snapshot()
            val a = plan.before
            val now = System.currentTimeMillis()
            val b = plan.after.stampChanges(a, now)
            val history = plan.periodHistory(now)
            val marker = AuditEvent(id = plan.id, entityType = "correction", entityId = plan.id,
                title = plan.title, projectId = project, timestamp = now,
                action = if (plan.recovery) "RECOVER" else "APPLY")
            val target = b.copy(auditEvents = (b.auditEvents + marker + history).sortedBy { it.id })
            val finalPlan = plan.copy(after = target)
            check(finalPlan.cloudRows().size <= 450) { "Review fewer changes at once." }
            approveCorrection(finalPlan, current, today(), store) {
                approved = finalPlan
                persist(a, target, now, plan.recovery)
                check(repo.syncManager === session && snapshot() == target) {
                    "Correction did not match the preview. Changes rolled back."
                }
            }
        }
        if (repo.syncManager === session && session.userId == plan.before.userId) {
            session.queueCorrection(checkNotNull(approved))
        }
    }

    private suspend fun persist(a: BackupData, b: BackupData, now: Long, recovery: Boolean) {
        for ((old, new) in changes(a.accounts, b.accounts) { it.id }) {
            if (new == null) {
                // Only undo a newly created, untouched profit account on exact snapshot recovery.
                val account = requireNotNull(old)
                check(recovery && account.type == BUSINESS_PROFIT)
                dao.deleteAccountById(account.id)
                dao.insertDeletedRemoteDoc(DeletedRemoteDoc("accounts", account.id))
            } else {
                dao.insertAccount(new.copy(updatedAt = now))
            }
        }
        for ((old, new) in changes(a.transactions, b.transactions) { it.id }) {
            if (new == null) {
                val row = requireNotNull(old)
                dao.deleteTransaction(row)
                dao.insertDeletedRemoteDoc(DeletedRemoteDoc("transactions", row.id))
            } else {
                val row = new.copy(updatedAt = now)
                dao.clearDeletionMarker("transactions", row.id)
                dao.insertTransaction(row)
            }
        }
        for ((old, new) in changes(a.borrowers, b.borrowers) { it.id }) {
            if (new == null) {
                val row = requireNotNull(old)
                dao.deleteBorrower(row)
                dao.insertDeletedRemoteDoc(DeletedRemoteDoc("borrowers", row.id))
            } else {
                val row = new.copy(updatedAt = now)
                dao.clearDeletionMarker("borrowers", row.id)
                dao.insertBorrower(row)
            }
        }
        for ((old, new) in changes(a.investments, b.investments) { it.id }) {
            if (new == null) {
                val row = requireNotNull(old)
                dao.deleteInvestment(row)
                dao.insertDeletedRemoteDoc(DeletedRemoteDoc("investments", row.id))
            } else {
                val row = new.copy(updatedAt = now)
                dao.clearDeletionMarker("investments", row.id)
                dao.insertInvestment(row)
            }
        }
        for ((old, new) in changes(a.debts, b.debts) { it.id }) {
            if (new == null) {
                val row = requireNotNull(old)
                dao.deleteDebt(row)
                dao.insertDeletedRemoteDoc(DeletedRemoteDoc("debts", row.id))
            } else {
                val row = new.copy(updatedAt = now)
                dao.clearDeletionMarker("debts", row.id)
                dao.insertDebt(row)
            }
        }
        for ((old, new) in changes(a.payments, b.payments) { it.id }) {
            if (new == null) {
                val row = requireNotNull(old)
                dao.deletePayment(row)
                dao.insertDeletedRemoteDoc(DeletedRemoteDoc("payments", row.id))
            } else {
                val row = new.copy(updatedAt = now)
                dao.clearDeletionMarker("payments", row.id)
                dao.insertPayment(row)
            }
        }
        for ((old, new) in changes(a.debtPayments, b.debtPayments) { it.id }) {
            if (new == null) {
                val row = requireNotNull(old)
                dao.deleteDebtPayment(row)
                dao.insertDeletedRemoteDoc(DeletedRemoteDoc("debt_payments", row.id))
            } else {
                val row = new.copy(updatedAt = now)
                dao.clearDeletionMarker("debt_payments", row.id)
                dao.insertDebtPayment(row)
            }
        }
        val existing = a.auditEvents.mapTo(hashSetOf()) { it.id }
        b.auditEvents.filterNot { it.id in existing }.forEach { event ->
            dao.insertAuditEvent(event)
        }
    }
}

private fun BackupData.stampChanges(old: BackupData, time: Long): BackupData {
    fun <T> List<T>.stamp(previous: List<T>, update: (T) -> T): List<T> {
        val seen = previous.toHashSet()
        return map { if (it in seen) it else update(it) }
    }
    return copy(
        accounts = accounts.stamp(old.accounts) { it.copy(updatedAt = time) },
        transactions = transactions.stamp(old.transactions) { it.copy(updatedAt = time) },
        borrowers = borrowers.stamp(old.borrowers) { it.copy(updatedAt = time) },
        investments = investments.stamp(old.investments) { it.copy(updatedAt = time) },
        debts = debts.stamp(old.debts) { it.copy(updatedAt = time) },
        payments = payments.stamp(old.payments) { it.copy(updatedAt = time) },
        debtPayments = debtPayments.stamp(old.debtPayments) { it.copy(updatedAt = time) },
    )
}

internal suspend fun simulateBookCheck(repository: FinanceRepository) = with(repository) {
    fixPaidDoubleCount()
    repairLegacyInterestReviewRows()
    repairDeletedAuditResidue()
    repairDebtFundedInvestmentTransferTraces()
    repairDebtFundedInvestmentJournalTraceRefs()
    repairDebtReceiptAmountMismatches()
    repairTransactionAccountIds()
    repairAccountBalanceDriftFromLedger()
    fixPaidDoubleCount()
}
