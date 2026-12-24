package app.fynlo.delegate

import app.fynlo.data.model.Investment
import app.fynlo.data.model.InvestmentValuation
import app.fynlo.data.model.Debt

class InvestmentDelegate(private val ctx: ViewModelContext) {

    fun withdrawFromInvestment(investment: Investment, amount: Double, toAccount: String, accountId: String) {
        ctx.record("Withdrawal recorded", amount) {
            ctx.repository.withdrawFromInvestment(investment, amount, toAccount, accountId)

        }
    }
    
    fun addInvestmentFundedByAccount(investment: Investment, accountName: String, accountId: String = "", completed: EntryResult? = null) {
        ctx.record("Investment added", investment.invested, completed = completed) { ctx.repository.insertInvestmentFundedByAccount(investment.copy(projectId = ctx.currentProjectId()), accountName, ctx.currentProjectId(), accountId) }
    }
    
    fun addInvestmentFundedByExistingDebt(investment: Investment, debt: Debt, completed: EntryResult? = null) {
        ctx.record("Investment added", investment.invested, completed = completed) { ctx.repository.insertInvestmentFundedByExistingDebt(investment.copy(projectId = ctx.currentProjectId()), debt, ctx.currentProjectId()) }
    }
    
    fun addInvestmentFundedByNewLoan(investment: Investment, newDebt: Debt, completed: EntryResult? = null) {
        ctx.record("Investment added", investment.invested, completed = completed) { ctx.repository.insertInvestmentFundedByNewLoan(investment.copy(projectId = ctx.currentProjectId()), newDebt.copy(projectId = ctx.currentProjectId()), ctx.currentProjectId()) }
    }
    
    fun addInvestmentWithSource(investment: Investment, source: String, completed: EntryResult? = null) {
        ctx.record("Investment added", investment.invested, completed = completed) { ctx.repository.insertInvestmentWithSource(investment.copy(projectId = ctx.currentProjectId()), source, ctx.currentProjectId()) }
    }

    fun updateInvestmentValue(investment: Investment, newCurrentVal: Double) {
        ctx.record("Valuation saved", newCurrentVal) {
            ctx.repository.updateInvestmentValue(investment, newCurrentVal)
        }
    }

    fun updateInvestment(investment: Investment, completed: EntryResult? = null) {
        ctx.record("Investment updated", completed = completed) {
            ctx.repository.updateInvestment(investment.copy(projectId = ctx.currentProjectId()))
        }
    }

    fun updateInvestmentFundedByAccount(investment: Investment, accountName: String, accountId: String = "", completed: EntryResult? = null) {
        ctx.record("Investment updated", completed = completed) { ctx.repository.updateInvestmentFundedByAccount(investment.copy(projectId = ctx.currentProjectId()), accountName, ctx.currentProjectId(), accountId) }
    }

    fun updateInvestmentFundedByExistingDebt(investment: Investment, debt: Debt, completed: EntryResult? = null) {
        ctx.record("Investment updated", completed = completed) { ctx.repository.updateInvestmentFundedByExistingDebt(investment.copy(projectId = ctx.currentProjectId()), debt.copy(projectId = ctx.currentProjectId()), ctx.currentProjectId()) }
    }

    fun executeLinkedInvestment(
        investment: Investment,
        fundingSourceType: String,
        sourceName: String,
        debtDetails: Debt?= null
    ) {
        ctx.record("Investment added", investment.invested) {
            ctx.repository.executeLinkedInvestment(
                investment.copy(projectId = ctx.currentProjectId()),
                fundingSourceType,
                sourceName,
                debtDetails?.copy(projectId = ctx.currentProjectId())
            )
        }
    }

    fun addValuation(v: InvestmentValuation, completed: EntryResult? = null) {
        ctx.record("Valuation saved", v.value, completed = completed) {
            ctx.repository.addValuation(v)

        }
    }

    fun getValuationsForInvestment(invId: String) = ctx.repository.getValuationsForInvestment(invId)

    fun deleteInvestment(investment: Investment) {
        ctx.record("Investment deleted") {
            ctx.repository.deleteInvestmentOnly(investment)

        }
    }
    
    fun deleteInvestmentAndReverseAccount(investment: Investment) {
        ctx.record("Investment removed") {
            ctx.repository.deleteInvestmentAndReverseAccount(investment)
            ctx.showFeedback("Check the account statement for the return.")

        }
    }
    
    fun deleteInvestmentAndLinkedLoan(investment: Investment) {
        ctx.record("Investment and linked loan deleted") {
            ctx.repository.deleteInvestmentAndLinkedLoan(investment)

        }
    }
}
