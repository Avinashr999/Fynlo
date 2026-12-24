package app.fynlo.delegate

import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Payment

class LendingDelegate(private val ctx: ViewModelContext) {

    fun addBorrowerWithSource(borrower: Borrower, source: String, completed: EntryResult) {
        ctx.record("Loan added", borrower.amount, completed = completed) { ctx.repository.insertBorrowerWithSource(borrower.copy(projectId = ctx.currentProjectId()), source, ctx.currentProjectId()) }
    }

    fun deleteBorrower(borrower: Borrower) {
        ctx.record("Loan deleted") { ctx.repository.deleteBorrower(borrower) }
    }

    fun updateBorrower(borrower: Borrower) {
        ctx.record("Loan updated") { ctx.repository.updateBorrower(borrower.copy(projectId = ctx.currentProjectId())) }
    }

    fun updateBorrowerWithSource(borrower: Borrower, source: String, completed: EntryResult) {
        ctx.record("Loan updated", completed = completed) { ctx.repository.updateBorrowerWithSource(borrower.copy(projectId = ctx.currentProjectId()), source) }
    }
    
    fun restoreBorrowerToActive(borrower: Borrower) {
        ctx.record("Loan restored") { ctx.repository.restoreBorrowerToActive(borrower) }
    }
    
    fun markBorrowerDefaulted(borrower: Borrower) {
        ctx.record("Loan status updated") { ctx.repository.markBorrowerDefaulted(borrower) }
    }
    
    fun writeOffBorrower(borrower: Borrower) {
        ctx.record("Loan written off") { ctx.repository.writeOffBorrower(borrower) }
    }
    
    fun collectLoanPayment(payment: Payment, destination: String, completed: EntryResult) {
        ctx.record("Payment recorded", payment.amount, completed = completed) { ctx.repository.insertPaymentWithDest(payment.copy(projectId = ctx.currentProjectId()), destination, ctx.currentProjectId()) }
    }
    
    fun waiveBorrowerInterest(borrower: Borrower, amount: Double, reason: String) {
        ctx.record("Interest waived", amount) {
            ctx.repository.waiveBorrowerInterest(borrower.copy(projectId = ctx.currentProjectId()), amount, reason)

        }
    }
}
