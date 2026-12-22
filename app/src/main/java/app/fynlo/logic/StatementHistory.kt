package app.fynlo.logic

import app.fynlo.data.model.*
import java.time.LocalDate

data class StatementTotals(
    val start: String, val lifetime: Double, val period: Double,
    val principal: Double, val interest: Double, val outstanding: Double, val status: String,
) {
    fun csv() = listOf(start, lifetime, period, principal, interest, outstanding, status).joinToString(",")
}

class StatementHistory(
    payments: List<Payment> = emptyList(),
    debtPayments: List<DebtPayment> = emptyList(),
    private val starts: Map<String, String> = emptyMap(),
    private val today: LocalDate = LocalDate.now(),
) {
    private val date = today.toString()
    private val received = payments.filter { it.date <= date }.groupBy { it.loanId }
    private val sent = debtPayments.filter { it.date <= date }.groupBy { it.debtId }

    private fun status(stored: String, due: String, balance: Double) = when {
        stored == "WrittenOff" -> "Written Off"
        balance <= 0.0 -> "Closed"
        due.isNotBlank() && due < date -> "Overdue"
        else -> "Active"
    }

    fun totals(b: Borrower): StatementTotals {
        val rows = received[b.id].orEmpty()
        val start = LoanCollections.startFor(b, starts, today)
        val cash = LoanCollections.calculate(b, rows, date, start)
        val balance = InterestPolicy.borrowerSnapshot(b, rows, date).totalReceivable
        return StatementTotals(start, cash.lifetime, cash.currentPeriod,
            rows.sumOf(InterestPolicy::borrowerPrincipalAmount), rows.sumOf(InterestPolicy::paymentInterestAmount),
            balance, status(b.status, b.due, balance))
    }

    fun totals(d: Debt): StatementTotals {
        val rows = sent[d.id].orEmpty()
        val balance = InterestPolicy.debtSnapshot(d, rows, date).totalPayable
        return StatementTotals(d.date, rows.sumOf { it.amount }, rows.filter { it.date >= d.date }.sumOf { it.amount },
            rows.sumOf(InterestPolicy::debtPrincipalAmount), rows.sumOf(InterestPolicy::debtPaymentInterestAmount),
            balance, status(d.status, d.due, balance))
    }
}
