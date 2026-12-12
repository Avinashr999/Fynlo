package app.fynlo.logic

import app.fynlo.data.model.*

/** Cash-basis income and costs. Loan and investment principal are balance-sheet movements. */
data class ProfitTotals(
    val otherIncome: Double, val expenses: Double, val interestIncome: Double,
    val interestExpense: Double, val writeOffs: Double, val realized: Double, val unrealized: Double,
) {
    val revenue get() = otherIncome + interestIncome + realized
    val netProfit get() = revenue - expenses - interestExpense - writeOffs

    companion object {
        fun calculate(
            transactions: List<Transaction>, investments: List<Investment>,
            payments: List<Payment>, debtPayments: List<DebtPayment>
        ): ProfitTotals {
            val operating = transactions.filter { it.isOperatingCashEntry() }
            return ProfitTotals(
                otherIncome = operating.filter { it.type.equals("income", true) }.sumOf { it.amount },
                expenses = operating.filter { it.type.equals("expense", true) }.sumOf { it.amount },
                interestIncome = payments.sumOf { InterestPolicy.paymentInterestAmount(it) },
                interestExpense = debtPayments.sumOf { InterestPolicy.debtPaymentInterestAmount(it) },
                writeOffs = transactions.filter { it.isGeneratedJournalEntry() && it.category == "Bad Debt" }.sumOf { it.amount },
                realized = investments.sumOf { it.realized },
                unrealized = investments.sumOf { it.totalGain - it.realized },
            )
        }
    }
}
