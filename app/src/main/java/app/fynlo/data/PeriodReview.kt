package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.isOperatingCashEntry
import app.fynlo.logic.isSpendingExpense
import java.math.BigDecimal
import java.math.RoundingMode

internal fun List<Transaction>.periodSummary(): String {
    fun total(rows: List<Transaction>) = rows.sumOf { BigDecimal.valueOf(it.amount) }
        .setScale(2, RoundingMode.HALF_UP).toPlainString()
    val income = total(filter { it.type.equals("Income", true) && it.isOperatingCashEntry() })
    val expense = total(filter { it.isSpendingExpense() })
    return "$size entries · Income $income · Expense $expense"
}

internal fun CorrectionPlan.periodHistory(now: Long): List<AuditEvent> {
    val periods = linkedSetOf<Pair<String, String>>()
    fun touch(project: String, date: String) {
        val key = project.ifBlank { "personal" } to date.take(7)
        if (before.monthlyCloses.any { it.projectId == key.first && it.month == key.second && it.status == "Closed" })
            throw FinanceRepository.ClosedPeriodException(key.second)
        periods.add(key)
    }
    val rows = changes(before.transactions, after.transactions) { it.id }
    rows.flatMap { listOfNotNull(it.old, it.new) }.forEach { touch(it.projectId, it.date) }
    changes(before.payments, after.payments) { it.id }.flatMap { listOfNotNull(it.old, it.new) }.forEach { touch(it.projectId, it.date) }
    changes(before.debtPayments, after.debtPayments) { it.id }.flatMap { listOfNotNull(it.old, it.new) }.forEach { touch(it.projectId, it.date) }
    changes(before.borrowers, after.borrowers) { it.id }.flatMap { listOfNotNull(it.old, it.new) }.forEach { touch(it.projectId, it.date) }
    changes(before.debts, after.debts) { it.id }.flatMap { listOfNotNull(it.old, it.new) }.forEach { touch(it.projectId, it.date) }
    changes(before.investments, after.investments) { it.id }.flatMap { listOfNotNull(it.old, it.new) }.forEach { touch(it.projectId, it.date) }
    fun Transaction?.describe() = this?.let {
        val entered = if (createdAt > 0) java.util.Date(createdAt).toString() else "unknown"
        "$date · $category · $amount · Entered $entered"
    } ?: "No entry"
    return buildList {
        for ((owner, month) in periods) {
            fun BackupData.summary() = transactions.filter {
                it.projectId.ifBlank { "personal" } == owner && it.date.startsWith(month)
            }.periodSummary()
            add(AuditEvent(app.fynlo.logic.Ids.newId(), now, "CORRECT", "period_review", id,
                "$month · $title", before.summary(), after.summary(), projectId = owner))
        }
        for ((old, new) in rows) {
            val row = requireNotNull(old ?: new)
            add(AuditEvent(app.fynlo.logic.Ids.newId(), now, "CORRECT", "entry_review", id,
                "Entry · ${row.desc.ifBlank { row.category }.take(90)}", old.describe(), new.describe(),
                projectId = row.projectId.ifBlank { "personal" }))
        }
    }
}
