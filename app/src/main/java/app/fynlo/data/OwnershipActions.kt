package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.Ids
import app.fynlo.logic.isGeneratedJournalEntry
import kotlinx.coroutines.flow.first

// These operations only run inside CorrectionEngine's rollback preview. Approval backs up both ledgers.
internal suspend fun FinanceRepository.previewHandover(
    source: Account, date: String, total: Double, description: String,
    alreadyOwned: Boolean = false, includedLoan: Borrower? = null, owner: Project? = null,
) {
    requireOpenPreview(date, source.projectId)
    require(source.id.isNotBlank() && dao.getAccountById(source.id) == source) { "Recheck the source balance." }
    require(description.isNotBlank() && total.isFinite() && total > 0 && total.toBigDecimal().stripTrailingZeros().scale() <= 2)
    var remainder = total
    if (includedLoan != null) {
        val loan = includedLoan
        require(!alreadyOwned && owner != null && owner.id != source.projectId && owner.id.isNotBlank() &&
            dao.getProjectById(owner.id) == owner && (dao.getProjectById(source.projectId)?.currency ?: "INR") == owner.currency) {
            "Select a separate ledger in the same currency."
        }
        requireOpenPreview(loan.date, owner.id)
        requireOpenPreview(loan.date, source.projectId)
        require(dao.getBorrowerById(loan.id) == loan && loan.projectId == source.projectId &&
            loan.amount > 0 && loan.amount <= total && loan.status == "Active" && loan.paid == 0.0 &&
            loan.paidInterest == 0.0 && loan.paidPrincipal == 0.0 && loan.interestWaived == 0.0 &&
            dao.getPaymentsForLoanOnce(loan.id).isEmpty() &&
            dao.getAllProofAttachments().first().none { it.ownerId == loan.id }) {
            "Only an active loan without payments or proofs can move. Review its history first."
        }
        val original = dao.getTransactionsByRef(loan.id).singleOrNull()
        require(original != null && original.projectId == source.projectId && original.category == "Lending" &&
            original.type == "Expense" && !original.isGeneratedJournalEntry() && original.amount == loan.amount &&
            original.fromAcctId == source.id) { "Check the original loan debit and source account." }
        requireOpenPreview(original.date, source.projectId)
        dao.insertTransaction(original.copy(category = "Family support", desc = description, ref = "",
            notes = original.notes + " | Included in support for ${owner.name}, loan #${loan.id}"))
        recordOutsideFunding(owner, loan)
        dao.insertBorrower(loan.copy(projectId = owner.id, peopleId = "", sourceAccount = "",
            notes = loan.notes + " | Funded from family support. Cash held outside this ledger."))
        remainder = (total.toBigDecimal() - loan.amount.toBigDecimal()).toDouble()
    }
    if (remainder == 0.0) return
    val delta = if (alreadyOwned) remainder else -remainder
    val now = System.currentTimeMillis()
    dao.insertAccount(source.copy(balance = source.balance + delta))
    dao.insertTransaction(Transaction(Ids.newId(), date, if (alreadyOwned) "Income" else "Expense", remainder,
        category = if (alreadyOwned) "Balance Correction" else "Family support",
        fromAcct = if (alreadyOwned) "" else source.name, fromAcctId = if (alreadyOwned) "" else source.id,
        toAcct = if (alreadyOwned) source.name else "", toAcctId = if (alreadyOwned) source.id else "",
        desc = description, projectId = source.projectId, createdAt = now))
}

internal suspend fun FinanceRepository.previewOutsideLoan(owner: Project, loan: Borrower) {
    requireOpenPreview(loan.date, owner.id)
    require(owner.id.isNotBlank() && dao.getProjectById(owner.id) == owner && loan.name.isNotBlank() &&
        loan.amount.isFinite() && loan.amount > 0 && loan.rate.isFinite() && loan.rate >= 0 &&
        loan.amount.toBigDecimal().stripTrailingZeros().scale() <= 2 && dao.getBorrowerById(loan.id) == null)
    require(dao.getSnapshotBorrowers().none { it.projectId == owner.id && it.name.equals(loan.name, true) &&
        it.amount == loan.amount && it.date == loan.date }) { "A similar loan exists. Review it first." }
    recordOutsideFunding(owner, loan)
    dao.insertBorrower(loan.copy(projectId = owner.id, sourceAccount = "", peopleId = "",
        notes = "Funded outside this ledger. Track this loan only.", createdAt = System.currentTimeMillis()))
}

private suspend fun FinanceRepository.recordOutsideFunding(owner: Project, loan: Borrower) {
    dao.insertTransaction(Transaction(Ids.newId(), loan.date, "Info", loan.amount,
        category = "Lending", ref = loan.id, projectId = owner.id, createdAt = System.currentTimeMillis(),
        desc = "Loan funded outside this ledger", tags = "journal_only,outside_funding"))
}
