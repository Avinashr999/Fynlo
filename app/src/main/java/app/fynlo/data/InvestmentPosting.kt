package app.fynlo.data

import app.fynlo.data.local.FynloDao
import app.fynlo.data.model.*
import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.Ids
import java.time.LocalDate

internal suspend fun FynloDao.requireAccount(name: String, project: String, id: String = ""): Account {
    val account = if (id.isNotBlank()) getAccountById(id) else getAllAccountsList().singleOrNull {
        it.name == name && ProjectScope.belongsToSelectedProject(it.projectId, project)
    }
    require(account != null && account.id.isNotBlank() && ProjectScope.belongsToSelectedProject(account.projectId, project)) {
        "Choose an existing account in this ledger."
    }
    return account
}

internal data class Withdrawal(val holding: Investment, val receipt: Transaction, val account: Account, val gain: Double)

// Caller holds the Room transaction for the entire posting and undo record.
internal suspend fun FynloDao.postWithdrawal(
    original: Investment, amount: Double, destination: String, accountId: String, date: String,
    capitalOnly: Boolean = false, evidence: String = "", existing: Transaction? = null,
): Withdrawal {
    require(getInvestmentById(original.id) == original) { "This investment changed. Reopen it before withdrawing." }
    require(amount.isFinite() && amount > 0 && amount <= original.currentVal) {
        "Enter an amount up to the current investment value."
    }
    val account = requireAccount(destination, original.projectId, accountId)
    val split = withdrawalBreakdown(original, amount, capitalOnly)
    val gain = split.gain
    require(!capitalOnly || evidence.isNotBlank()) { "Enter the capital return reference." }
    require(date >= original.date && LocalDate.parse(date) <= LocalDate.now()) { "Check the withdrawal date." }
    if (existing != null) {
        require(getTransactionById(existing.id) == existing && existing.availableReceipt(original) &&
            existing.amount == amount && existing.date == date &&
            requireAccount(existing.toAcct, original.projectId, existing.toAcctId).id == account.id) {
            "Receipt changed or is already linked."
        }
    }
    val now = System.currentTimeMillis()
    val holding = original.copy(
        currentVal = split.left,
        withdrawn = original.withdrawn + amount,
        realized = original.realized + gain,
        updatedAt = now,
    )
    val credited = if (existing != null) account else account.copy(balance = account.balance + amount, updatedAt = now)
    val currency = getProjectById(original.projectId)?.currency ?: "INR"
    val memo = if (capitalOnly) "Capital returned | ${evidence.trim()}"
        else if (gain >= 0) "Gain: ${CurrencyFormatter.exact(gain, currency)}"
        else "Loss: ${CurrencyFormatter.exact(-gain, currency)}"
    val receipt = existing?.copy(category = "Investment Returns", ref = original.id, updatedAt = now,
        notes = listOf(existing.notes, memo).filter { it.isNotBlank() }.joinToString(" | ")) ?: Transaction(
        id = Ids.newId(), date = date, type = "Income", amount = amount,
        toAcct = account.name, toAcctId = account.id, category = "Investment Returns",
        desc = "Withdrawal from ${original.name}", ref = original.id,
        notes = memo,
        projectId = original.projectId, updatedAt = now, createdAt = now,
    )
    insertInvestment(holding)
    if (existing == null) insertAccount(credited)
    insertTransaction(receipt)
    return Withdrawal(holding, receipt, credited, gain)
}

internal suspend fun FynloDao.postValuation(v: InvestmentValuation): Pair<InvestmentValuation, Investment?> {
    val holding = requireNotNull(getInvestmentById(v.investmentId)) { "This investment no longer exists." }
    require(!holding.archived) { "Archived history is protected." }
    require(v.value.isFinite() && v.value >= 0) { "Enter a valid investment value." }
    require(runCatching { LocalDate.parse(v.date) }.isSuccess && v.date >= holding.date && v.date <= LocalDate.now().toString()) {
        "Choose a date between the investment date and today."
    }
    val now = System.currentTimeMillis()
    val row = v.copy(projectId = holding.projectId, updatedAt = now, createdAt = v.createdAt.takeIf { it > 0 } ?: now)
    val latest = getAllValuationsOnce().filter { it.investmentId == holding.id }.maxOfOrNull { it.date }
    val lastWithdrawal = getTransactionsByRef(holding.id).filter { it.category == "Investment Returns" }.maxOfOrNull { it.date }
    insertValuation(row)
    if (v.date < maxOf(latest.orEmpty(), lastWithdrawal.orEmpty())) return row to null
    val updated = holding.copy(currentVal = v.value, updatedAt = now)
    insertInvestment(updated)
    return row to updated
}

// Called inside the investment Room transaction, after reversing any prior cash posting.
internal suspend fun FynloDao.postExistingDebtFunding(
    holding: Investment, previous: Investment? = null, old: Transaction? = null,
): Transaction {
    val debt = requireNotNull(getDebtById(holding.linkedDebtId)) { "Reopen the investment and select its loan." }
    require(ProjectScope.belongsToSelectedProject(debt.projectId, holding.projectId)) {
        "Select a loan from this ledger."
    }
    val sameDebt = previous?.linkedDebtId == debt.id
    // An old journal may already have been reconciled manually. Never turn a
    // metadata edit into a retrospective debit.
    val legacy = sameDebt && (old == null || old.type.equals("Info", true))
    if (legacy) {
        require(previous?.invested == holding.invested) {
            "Review the original funding before changing this historical principal."
        }
    } else {
        val allocated = getSnapshotInvestments().filter {
            it.id != holding.id && it.linkedDebtId == debt.id
        }.sumOf { it.invested }
        require(holding.invested.isFinite() && holding.invested > 0 &&
            allocated + holding.invested <= debt.amount + 0.005) {
            "This exceeds the unallocated loan principal."
        }
    }
    val receipts = getTransactionsByRef(debt.id).filter { it.category.equals("Debt Received", true) }
    val account = when {
        legacy -> null
        sameDebt && old != null -> requireAccount(old.fromAcct, holding.projectId, old.fromAcctId)
        receipts.isEmpty() -> null // Direct loan without a cash receipt.
        else -> {
            val receipt = receipts.singleOrNull()
            require(receipt != null && receipt.type.equals("Income", true) &&
                ProjectScope.belongsToSelectedProject(receipt.projectId, holding.projectId) &&
                kotlin.math.abs(receipt.amount - debt.amount) < 0.005 &&
                !receipt.tags.contains("journal_only", true)) {
                "Review the loan receipt before using these funds."
            }
            requireAccount(receipt.toAcct, holding.projectId, receipt.toAcctId)
        }
    }
    if (account != null) {
        require(updateAccountBalanceById(account.id, -holding.invested) == 1) { "Funding account unavailable." }
    }
    val tags = old?.tags.orEmpty().split(",").map { it.trim() }
        .filter { it.isNotBlank() && !it.equals("journal_only", true) }
    val now = System.currentTimeMillis()
    return Transaction(
        id = old?.id ?: Ids.newId(), date = holding.date, amount = holding.invested,
        type = if (account == null) "Info" else "Expense", category = "Investment",
        fromAcct = account?.name.orEmpty(), fromAcctId = account?.id.orEmpty(),
        desc = "Invested in ${holding.name} using ${debt.name} loan funds",
        ref = holding.id, notes = holding.notes, projectId = holding.projectId,
        tags = (if (account == null) tags + "journal_only" else tags).joinToString(","),
        createdAt = old?.createdAt ?: now, updatedAt = maxOf(now, (old?.updatedAt ?: 0L) + 1),
    )
}
