package app.fynlo.delegate

import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment

class DebtDelegate(private val ctx: ViewModelContext) {

    fun updateDebt(debt: Debt) {
        ctx.record("Debt updated") { ctx.repository.updateDebt(debt.copy(projectId = ctx.currentProjectId(), updatedAt = System.currentTimeMillis())) }
    }

    fun updateDebtWithDestination(debt: Debt, destination: String, completed: EntryResult) {
        ctx.record("Debt updated", completed = completed) { ctx.repository.updateDebtWithDestination(debt.copy(projectId = ctx.currentProjectId(), updatedAt = System.currentTimeMillis()), destination) }
    }
    
    fun addDebtWithDestination(debt: Debt, destination: String, completed: EntryResult) {
        ctx.record("Debt added", debt.amount, completed = completed) { ctx.repository.insertDebtWithDestination(debt.copy(projectId = ctx.currentProjectId()), destination, ctx.currentProjectId()) }
    }

    fun deleteDebt(debt: Debt) {
        ctx.record("Debt deleted") { ctx.repository.deleteDebt(debt) }
    }
    
    fun payDebt(payment: DebtPayment, source: String, completed: EntryResult) {
        ctx.record("Repayment recorded", payment.amount, completed = completed) { ctx.repository.insertDebtPaymentWithSource(payment.copy(projectId = ctx.currentProjectId()), source, ctx.currentProjectId()) }
    }

    fun waiveDebtInterest(debt: Debt, amount: Double, reason: String) {
        ctx.record("Interest waived", amount) {
            ctx.repository.waiveDebtInterest(debt.copy(projectId = ctx.currentProjectId()), amount, reason)

        }
    }
}
