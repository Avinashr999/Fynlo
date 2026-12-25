package app.fynlo.logic

import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment
import app.fynlo.data.model.Payment
import java.time.LocalDate
import java.time.format.DateTimeFormatter

object InterestPolicy {
    private val ledgerFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    const val OLD_PERIOD_INTEREST = "OLD_PERIOD_INTEREST"
    const val CURRENT_PERIOD_INTEREST = "CURRENT_PERIOD_INTEREST"
    const val ADVANCE_INTEREST = "ADVANCE_INTEREST"
    const val EXTRA_INTEREST = "EXTRA_INTEREST"
    const val PRINCIPAL_REPAYMENT = "PRINCIPAL_REPAYMENT"
    const val UNKNOWN_REVIEW = "UNKNOWN_REVIEW"
    enum class PaymentPurpose(val label: String) {
        INTEREST_ONLY("Interest only"),
        PRINCIPAL_ONLY("Principal only"),
        AUTOMATIC("Interest and principal"),
    }

    data class InterestBreakdown(
        val accrued: Double,
        val paid: Double,
        val waived: Double,
        val due: Double,
        val paidAhead: Double,
        val totalInterestPaid: Double = paid,
        val oldPeriodInterest: Double = 0.0,
        val extraInterest: Double = 0.0,
        val unclearInterest: Double = 0.0,
    ) {
        val effectivePaid: Double get() = paid + waived
    }

    data class LoanSnapshot(
        val principalOutstanding: Double,
        val interestDue: Double,
        val totalReceivable: Double,
        val interestBreakdown: InterestBreakdown,
    )

    data class DebtSnapshot(
        val principalOutstanding: Double,
        val interestDue: Double,
        val totalPayable: Double,
        val interestBreakdown: InterestBreakdown,
    )

    fun effectiveAsOf(
        dueDate: String,
        stopAfterDue: Boolean,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): String {
        if (!stopAfterDue || dueDate.isBlank()) return asOf
        return runCatching {
            val due = LocalDate.parse(dueDate, ledgerFormatter)
            val current = LocalDate.parse(asOf, ledgerFormatter)
            if (current.isAfter(due)) dueDate else asOf
        }.getOrDefault(asOf)
    }

    fun accruedForBorrower(
        borrower: Borrower,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): Double {
        if (usesPaiseMethod(borrower.intType)) {
            return InterestEngine.paiseToRupees(borrowerPaiseCalculation(borrower, asOf, null).accrued)
        }
        if (isInterestFrozen(borrower, asOf)) {
            return borrower.frozenInterest
        }
        return InterestEngine.calcIntAccrued(
            borrower.amount,
            borrower.rate,
            borrower.date,
            borrower.intType,
            borrower.interestBoundary,
            totalPaid = borrower.paidPrincipal,
            asOf = effectiveAsOf(borrower.interestBoundary, borrower.stopsInterest, asOf),
        )
    }

    fun accruedForDebt(
        debt: Debt,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): Double = if (usesPaiseMethod(debt.intType)) {
        InterestEngine.paiseToRupees(debtPaiseCalculation(debt, asOf, null).accrued)
    } else InterestEngine.calcIntAccrued(
        debt.amount,
        debt.rate,
        debt.date,
        debt.intType,
        debt.due,
        totalPaid = debt.paidPrincipal,
        asOf = effectiveAsOf(debt.due, debt.stopInterestAfterDue, asOf),
    )

    private fun earlierDate(first: String, second: String): String =
        runCatching {
            val a = LocalDate.parse(first, ledgerFormatter)
            val b = LocalDate.parse(second, ledgerFormatter)
            if (a.isAfter(b)) second else first
        }.getOrDefault(first)

    private fun parseLedgerDate(value: String): LocalDate? =
        runCatching { LocalDate.parse(value, ledgerFormatter) }.getOrNull()

    private fun laterDate(first: LocalDate, second: LocalDate): LocalDate =
        if (first.isAfter(second)) first else second

    private fun isOnOrAfter(date: String, startDate: String): Boolean {
        val value = parseLedgerDate(date) ?: return false
        val start = parseLedgerDate(startDate) ?: return true
        return !value.isBefore(start)
    }

    private fun normalizedDueDateFor(startDate: String, dueDate: String): String {
        val start = parseLedgerDate(startDate) ?: return dueDate
        val due = parseLedgerDate(dueDate) ?: return dueDate
        return if (due.isAfter(start)) dueDate else ""
    }

    private fun previousMonthEnd(paymentDate: String): LocalDate? =
        parseLedgerDate(paymentDate)
            ?.withDayOfMonth(1)
            ?.minusDays(1)

    private fun previousMonthStart(paymentDate: String): LocalDate? =
        previousMonthEnd(paymentDate)?.withDayOfMonth(1)

    private fun settledOldInterestEndDate(
        allocationType: String,
        interestAmount: Double,
        paymentDate: String,
        periodEndDate: String,
    ): LocalDate? {
        if (InterestEngine.rupeesToPaise(interestAmount) <= 0L || allocationType != OLD_PERIOD_INTEREST) return null
        return parseLedgerDate(periodEndDate) ?: previousMonthEnd(paymentDate)
    }

    fun borrowerCurrentInterestStartDate(
        borrower: Borrower,
        payments: List<Payment>,
    ): String {
        val loanStart = parseLedgerDate(borrower.date) ?: return borrower.date
        val lastSettledEnd = payments
            .asSequence()
            .filter { it.loanId == borrower.id }
            .mapNotNull {
                settledOldInterestEndDate(
                    allocationType = it.interestAllocationType,
                    interestAmount = paymentInterestAmount(it),
                    paymentDate = it.date,
                    periodEndDate = it.interestPeriodEndDate,
                )
            }
            .filter { !it.isBefore(loanStart) }
            .maxOrNull()
        return lastSettledEnd
            ?.plusDays(1)
            ?.let { laterDate(loanStart, it) }
            ?.format(ledgerFormatter)
            ?: borrower.date
    }

    fun debtCurrentInterestStartDate(
        debt: Debt,
        payments: List<DebtPayment>,
    ): String {
        val debtStart = parseLedgerDate(debt.date) ?: return debt.date
        val lastSettledEnd = payments
            .asSequence()
            .filter { it.debtId == debt.id }
            .mapNotNull {
                settledOldInterestEndDate(
                    allocationType = it.interestAllocationType,
                    interestAmount = debtPaymentInterestAmount(it),
                    paymentDate = it.date,
                    periodEndDate = it.interestPeriodEndDate,
                )
            }
            .filter { !it.isBefore(debtStart) }
            .maxOrNull()
        return lastSettledEnd
            ?.plusDays(1)
            ?.let { laterDate(debtStart, it) }
            ?.format(ledgerFormatter)
            ?: debt.date
    }

    private fun paymentAwareAccrued(
        principal: Double,
        rate: Double,
        startDate: String,
        accrualStartDate: String,
        interestType: String,
        dueDate: String,
        stopAfterDue: Boolean,
        principalPayments: List<Pair<String, Double>>,
        asOf: String,
    ): Double {
        if (principal <= 0.0 || rate == 0.0 || startDate.isBlank()) return 0.0
        val effectiveAsOf = effectiveAsOf(dueDate, stopAfterDue, asOf)
        val asOfDate = runCatching { LocalDate.parse(effectiveAsOf, ledgerFormatter) }.getOrNull() ?: return 0.0
        val loanStart = parseLedgerDate(startDate) ?: return 0.0
        val requestedStart = parseLedgerDate(accrualStartDate) ?: loanStart
        val periodStart = laterDate(loanStart, requestedStart)
        // Both the start day and the payment/as-of day earn interest.
        if (periodStart.isAfter(asOfDate)) return 0.0
        val periodStartString = periodStart.format(ledgerFormatter)
        val dueDateForPeriod = normalizedDueDateFor(periodStartString, dueDate)
        var remainingPrincipal = principal
        var accrued = 0.0

        principalPayments
            .filter { (_, amount) -> amount > 0.0 }
            .mapNotNull { (date, amount) ->
                val paidOn = runCatching { LocalDate.parse(date, ledgerFormatter) }.getOrNull() ?: return@mapNotNull null
                if (paidOn.isBefore(loanStart) || paidOn.isAfter(asOfDate)) null else Triple(date, paidOn, amount)
            }
            .sortedBy { it.second }
            .forEach { (paidDate, _, rawAmount) ->
                val principalPortion = rawAmount.coerceAtMost(remainingPrincipal).coerceAtLeast(0.0)
                if (principalPortion > 0.0) {
                    val paidOn = parseLedgerDate(paidDate)
                    if (paidOn != null && !paidOn.isBefore(periodStart)) {
                        accrued += InterestEngine.calcIntAccrued(
                            amount = principalPortion,
                            rate = rate,
                            loanDate = periodStartString,
                            intType = interestType,
                            dueDate = dueDateForPeriod,
                            totalPaid = 0.0,
                            asOf = earlierDate(paidDate, effectiveAsOf),
                        )
                    }
                    remainingPrincipal = (remainingPrincipal - principalPortion).coerceAtLeast(0.0)
                }
            }

        if (remainingPrincipal > 0.0) {
            accrued += InterestEngine.calcIntAccrued(
                amount = remainingPrincipal,
                rate = rate,
                loanDate = periodStartString,
                intType = interestType,
                dueDate = dueDateForPeriod,
                totalPaid = 0.0,
                asOf = effectiveAsOf,
            )
        }
        return accrued
    }

    fun borrowerInterestOutstanding(
        borrower: Borrower,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): Double =
        borrowerBreakdown(borrower, asOf).due

    fun debtInterestOutstanding(
        debt: Debt,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): Double =
        debtBreakdown(debt, asOf).due

    fun borrowerSnapshot(
        borrower: Borrower,
        payments: List<Payment>,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): LoanSnapshot {
        val rows = payments.filter { it.loanId == borrower.id && it.date <= asOf }
        val breakdown = borrowerBreakdown(borrower, payments, asOf)
        val balances = if (usesPaiseMethod(borrower.intType)) paiseBalancesForBorrower(borrower, asOf, payments) else null
        val interestDue = breakdown.due
        val principal = balances?.let { InterestEngine.paiseToRupees(it.outstandingPrincipal) }
            ?: borrowerPrincipalOutstanding(borrower, rows, asOf)
        return LoanSnapshot(
            principalOutstanding = principal,
            interestDue = interestDue,
            totalReceivable = principal + interestDue,
            interestBreakdown = breakdown,
        )
    }

    fun debtSnapshot(
        debt: Debt,
        payments: List<DebtPayment>,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): DebtSnapshot {
        val rows = payments.filter { it.debtId == debt.id && it.date <= asOf }
        val breakdown = debtBreakdown(debt, payments, asOf)
        val balances = if (usesPaiseMethod(debt.intType)) paiseBalancesForDebt(debt, asOf, payments) else null
        val interestDue = breakdown.due
        val principal = balances?.let { InterestEngine.paiseToRupees(it.outstandingPrincipal) }
            ?: debtPrincipalOutstanding(debt, rows, asOf)
        return DebtSnapshot(
            principalOutstanding = principal,
            interestDue = interestDue,
            totalPayable = principal + interestDue,
            interestBreakdown = breakdown,
        )
    }

    fun borrowerBreakdown(
        borrower: Borrower,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): InterestBreakdown {
        val accrued = accruedForBorrower(borrower, asOf)
        val currentPaid = borrower.paidInterest
        return InterestBreakdown(
            accrued = accrued,
            paid = currentPaid,
            waived = borrower.interestWaived,
            due = (accrued - currentPaid - borrower.interestWaived).coerceAtLeast(0.0),
            paidAhead = (currentPaid - accrued).coerceAtLeast(0.0),
            totalInterestPaid = borrower.paidInterest,
        )
    }

    fun borrowerBreakdown(
        borrower: Borrower,
        payments: List<Payment>,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): InterestBreakdown {
        val rows = payments.filter { it.loanId == borrower.id && it.date <= asOf }
        val currentStartDate = borrowerCurrentInterestStartDate(borrower, rows)
        val calculation = if (usesPaiseMethod(borrower.intType)) borrowerPaiseCalculation(borrower, asOf, payments) else null
        val accrued = if (calculation != null) {
            InterestEngine.paiseToRupees(calculation.accrued)
        } else if (isInterestFrozen(borrower, asOf)) {
            borrower.frozenInterest
        } else {
            paymentAwareAccrued(
                principal = borrower.amount,
                rate = borrower.rate,
                startDate = borrower.date,
                accrualStartDate = currentStartDate,
                interestType = borrower.intType,
                dueDate = borrower.interestBoundary,
                stopAfterDue = borrower.stopsInterest,
                principalPayments = rows.map { it.date to borrowerPrincipalAmount(it) },
                asOf = asOf,
            )
        }
        val currentPaid = calculation?.let { InterestEngine.paiseToRupees(it.paid) } ?: rows
            .filter { isCurrentPeriodInterestPayment(it.interestAllocationType, paymentInterestAmount(it), it.interestPeriodStartDate, currentStartDate) }
            .sumOf { paymentInterestAmount(it) }
        val oldPaid = rows
            .filter { it.interestAllocationType == OLD_PERIOD_INTEREST }
            .sumOf { paymentInterestAmount(it) }
        val extraPaid = rows
            .filter { it.interestAllocationType == EXTRA_INTEREST }
            .sumOf { paymentInterestAmount(it) }
        val unclearPaid = rows
            .filter {
                val interest = paymentInterestAmount(it)
                isUnclearInterestPayment(it.interestAllocationType, interest) ||
                    isStaleCurrentPeriodInterest(it.interestAllocationType, interest, it.interestPeriodStartDate, currentStartDate)
            }
            .sumOf { paymentInterestAmount(it) }
        val totalPaid = rows.sumOf { paymentInterestAmount(it) }
        return InterestBreakdown(
            accrued = accrued,
            paid = currentPaid,
            waived = borrower.interestWaived,
            due = calculation?.let { InterestEngine.paiseToRupees(it.balances.interestDue) }
                ?: (accrued - currentPaid - borrower.interestWaived).coerceAtLeast(0.0),
            paidAhead = (currentPaid - accrued).coerceAtLeast(0.0),
            totalInterestPaid = totalPaid,
            oldPeriodInterest = oldPaid,
            extraInterest = extraPaid,
            unclearInterest = unclearPaid,
        )
    }

    fun debtBreakdown(
        debt: Debt,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): InterestBreakdown {
        val accrued = accruedForDebt(debt, asOf)
        val currentPaid = debt.paidInterest
        return InterestBreakdown(
            accrued = accrued,
            paid = currentPaid,
            waived = debt.interestWaived,
            due = (accrued - currentPaid - debt.interestWaived).coerceAtLeast(0.0),
            paidAhead = (currentPaid - accrued).coerceAtLeast(0.0),
            totalInterestPaid = debt.paidInterest,
        )
    }

    fun debtBreakdown(
        debt: Debt,
        payments: List<DebtPayment>,
        asOf: String = LocalDate.now().format(ledgerFormatter),
    ): InterestBreakdown {
        val rows = payments.filter { it.debtId == debt.id && it.date <= asOf }
        val currentStartDate = debtCurrentInterestStartDate(debt, rows)
        val calculation = if (usesPaiseMethod(debt.intType)) debtPaiseCalculation(debt, asOf, payments) else null
        val accrued = calculation?.let { InterestEngine.paiseToRupees(it.accrued) } ?: paymentAwareAccrued(
            principal = debt.amount,
            rate = debt.rate,
            startDate = debt.date,
            accrualStartDate = currentStartDate,
            interestType = debt.intType,
            dueDate = debt.due,
            stopAfterDue = debt.stopInterestAfterDue,
            principalPayments = rows.map { it.date to debtPrincipalAmount(it) },
            asOf = asOf,
        )
        val currentPaid = calculation?.let { InterestEngine.paiseToRupees(it.paid) } ?: rows
            .filter { isCurrentPeriodInterestPayment(it.interestAllocationType, debtPaymentInterestAmount(it), it.interestPeriodStartDate, currentStartDate) }
            .sumOf { debtPaymentInterestAmount(it) }
        val oldPaid = rows
            .filter { it.interestAllocationType == OLD_PERIOD_INTEREST }
            .sumOf { debtPaymentInterestAmount(it) }
        val extraPaid = rows
            .filter { it.interestAllocationType == EXTRA_INTEREST }
            .sumOf { debtPaymentInterestAmount(it) }
        val unclearPaid = rows
            .filter {
                val interest = debtPaymentInterestAmount(it)
                isUnclearInterestPayment(it.interestAllocationType, interest) ||
                    isStaleCurrentPeriodInterest(it.interestAllocationType, interest, it.interestPeriodStartDate, currentStartDate)
            }
            .sumOf { debtPaymentInterestAmount(it) }
        val totalPaid = rows.sumOf { debtPaymentInterestAmount(it) }
        return InterestBreakdown(
            accrued = accrued,
            paid = currentPaid,
            waived = debt.interestWaived,
            due = calculation?.let { InterestEngine.paiseToRupees(it.balances.interestDue) }
                ?: (accrued - currentPaid - debt.interestWaived).coerceAtLeast(0.0),
            paidAhead = (currentPaid - accrued).coerceAtLeast(0.0),
            totalInterestPaid = totalPaid,
            oldPeriodInterest = oldPaid,
            extraInterest = extraPaid,
            unclearInterest = unclearPaid,
        )
    }

    fun paymentInterestAmount(payment: Payment): Double = when {
        payment.type.equals("Interest Only", ignoreCase = true) && payment.interest == 0.0 -> payment.amount
        else -> payment.interest
    }

    fun debtPaymentInterestAmount(payment: DebtPayment): Double = when {
        payment.type.equals("Interest Only", ignoreCase = true) && payment.interest == 0.0 -> payment.amount
        else -> payment.interest
    }

    fun borrowerPrincipalAmount(payment: Payment): Double = when {
        payment.type.equals("Interest Only", ignoreCase = true) -> 0.0
        hasSavedSplit(payment.amount, payment.principal, payment.interest, payment.penaltyPaise, payment.roundingPaise) -> payment.principal
        payment.principal > 0.0 -> payment.principal
        payment.type.equals("Principal Only", ignoreCase = true) -> payment.amount
        else -> 0.0
    }

    fun debtPrincipalAmount(payment: DebtPayment): Double = when {
        payment.type.equals("Interest Only", ignoreCase = true) -> 0.0
        hasSavedSplit(payment.amount, payment.principal, payment.interest, payment.penaltyPaise, payment.roundingPaise) -> payment.principal
        payment.principal > 0.0 -> payment.principal
        payment.type.equals("Principal Only", ignoreCase = true) -> payment.amount
        else -> 0.0
    }

    fun borrowerPrincipalPaid(borrower: Borrower, payments: List<Payment>, asOf: String = LocalDate.now().format(ledgerFormatter)): Double =
        payments
            .filter { it.loanId == borrower.id && it.date <= asOf }
            .filter { isOnOrAfter(it.date, borrower.date) }
            .sumOf(::borrowerPrincipalAmount)

    fun debtPrincipalPaid(debt: Debt, payments: List<DebtPayment>, asOf: String = LocalDate.now().format(ledgerFormatter)): Double =
        payments
            .filter { it.debtId == debt.id && it.date <= asOf }
            .filter { isOnOrAfter(it.date, debt.date) }
            .sumOf(::debtPrincipalAmount)

    fun borrowerPrincipalOutstanding(borrower: Borrower, payments: List<Payment>, asOf: String = LocalDate.now().format(ledgerFormatter)): Double =
        (borrower.amount - borrowerPrincipalPaid(borrower, payments, asOf)).coerceAtLeast(0.0)

    fun debtPrincipalOutstanding(debt: Debt, payments: List<DebtPayment>, asOf: String = LocalDate.now().format(ledgerFormatter)): Double =
        (debt.amount - debtPrincipalPaid(debt, payments, asOf)).coerceAtLeast(0.0)

    fun allocationFor(principal: Double, interest: Double, selectedInterestAllocation: String): String =
        if (interest <= 0.0) PRINCIPAL_REPAYMENT else selectedInterestAllocation

    fun periodStartFor(allocationType: String, currentStartDate: String): String = when (allocationType) {
        CURRENT_PERIOD_INTEREST, ADVANCE_INTEREST -> currentStartDate
        else -> ""
    }

    fun periodEndFor(allocationType: String, currentStartDate: String, paymentDate: String): String = when (allocationType) {
        OLD_PERIOD_INTEREST -> currentStartDate
        CURRENT_PERIOD_INTEREST -> paymentDate
        else -> ""
    }

    fun periodRangeFor(allocationType: String, currentStartDate: String, paymentDate: String): Pair<String, String> =
        when (allocationType) {
            OLD_PERIOD_INTEREST -> {
                val start = previousMonthStart(paymentDate)?.format(ledgerFormatter).orEmpty()
                val end = previousMonthEnd(paymentDate)?.format(ledgerFormatter).orEmpty()
                start to end
            }
            CURRENT_PERIOD_INTEREST -> currentStartDate to paymentDate
            ADVANCE_INTEREST -> currentStartDate to ""
            else -> "" to ""
        }

    fun isUnclearInterestPayment(allocationType: String, interestAmount: Double): Boolean =
        InterestEngine.rupeesToPaise(interestAmount) > 0L && (allocationType.isBlank() || allocationType == UNKNOWN_REVIEW)

    fun isCurrentPeriodInterestPayment(
        allocationType: String,
        interestAmount: Double,
        periodStartDate: String,
        currentStartDate: String,
    ): Boolean =
        InterestEngine.rupeesToPaise(interestAmount) > 0L &&
            allocationType in currentPeriodAllocations &&
            periodStartDate.isNotBlank() &&
            periodStartDate == currentStartDate

    fun isStaleCurrentPeriodInterest(
        allocationType: String,
        interestAmount: Double,
        periodStartDate: String,
        currentStartDate: String,
    ): Boolean =
        InterestEngine.rupeesToPaise(interestAmount) > 0L &&
            allocationType in currentPeriodAllocations &&
            periodStartDate.isNotBlank() &&
            periodStartDate != currentStartDate

    private val currentPeriodAllocations = setOf(CURRENT_PERIOD_INTEREST, ADVANCE_INTEREST)

    // --- Temporary paise migration helpers (delegate to InterestEngine) ---

    fun usesPaiseMethod(intType: String): Boolean = InterestEngine.isPaiseMethod(intType)

    /**
     * Snapshot balances for a lean-eligible borrower at [asOf].
     * When [payments] is non-empty, replays each payment by date (required for
     * Reducing / Compound so interest uses outstanding after prior pays).
     * Null [payments] is the legacy aggregate-only API. An explicit list, even
     * empty or future-only, is authoritative and never falls back to cached totals.
     */
    fun paiseBalancesForBorrower(
        borrower: Borrower,
        asOf: String = LocalDate.now().format(ledgerFormatter),
        payments: List<Payment>? = null,
    ): InterestEngine.PaiseBalances = borrowerPaiseCalculation(borrower, asOf, payments).balances

    private data class PaiseCalculation(
        val balances: InterestEngine.PaiseBalances,
        val accrued: Long,
        val paid: Long,
    )

    private fun isInterestFrozen(borrower: Borrower, asOf: String): Boolean =
        borrower.status == "Defaulted" &&
            (borrower.defaultDate.isBlank() || borrower.defaultDate <= asOf)

    private fun borrowerPaiseCalculation(borrower: Borrower, asOf: String, payments: List<Payment>?): PaiseCalculation {
        val method = InterestEngine.paiseMethodOrNull(borrower.intType)
            ?: error("intType '${borrower.intType}' is not paise-eligible")
        val rows = payments.orEmpty().filter { it.loanId == borrower.id && it.date <= asOf }
        val currentStartDate = borrowerCurrentInterestStartDate(borrower, rows)
        val result = if (payments != null) {
            paiseBalancesFromReplay(
                principalRupees = borrower.amount,
                ratePercent = borrower.rate,
                startDate = borrower.date,
                currentStartDate = currentStartDate,
                waivedInterestRupees = borrower.interestWaived,
                method = method,
                asOf = asOf,
                payments = rows.map { payment -> borrowerReplayPayment(borrower, payment, currentStartDate) },
                compoundMonths = InterestEngine.compoundMonthsFor(borrower.compoundFrequency),
                accrueThrough = effectiveAsOf(borrower.interestBoundary, borrower.stopsInterest, asOf),
            )
        } else {
            paiseBalancesFromTerms(
                principalRupees = borrower.amount,
                ratePercent = borrower.rate,
                startDate = borrower.date,
                paidPrincipalRupees = borrower.paidPrincipal,
                paidInterestRupees = borrower.paidInterest,
                waivedInterestRupees = borrower.interestWaived,
                method = method,
                asOf = effectiveAsOf(borrower.interestBoundary, borrower.stopsInterest, asOf),
                compoundMonths = InterestEngine.compoundMonthsFor(borrower.compoundFrequency),
            )
        }
        if (!isInterestFrozen(borrower, asOf)) return result
        val frozen = InterestEngine.rupeesToPaise(borrower.frozenInterest)
        return result.copy(accrued = frozen, balances = result.balances.copy(
            interestDue = (frozen - result.paid - InterestEngine.rupeesToPaise(borrower.interestWaived)).coerceAtLeast(0L)))
    }

    fun paiseBalancesForDebt(
        debt: Debt,
        asOf: String = LocalDate.now().format(ledgerFormatter),
        payments: List<DebtPayment>? = null,
    ): InterestEngine.PaiseBalances = debtPaiseCalculation(debt, asOf, payments).balances

    private fun debtPaiseCalculation(debt: Debt, asOf: String, payments: List<DebtPayment>?): PaiseCalculation {
        val method = InterestEngine.paiseMethodOrNull(debt.intType)
            ?: error("intType '${debt.intType}' is not paise-eligible")
        val rows = payments.orEmpty().filter { it.debtId == debt.id && it.date <= asOf }
        val currentStartDate = debtCurrentInterestStartDate(debt, rows)
        return if (payments != null) {
            paiseBalancesFromReplay(
                principalRupees = debt.amount,
                ratePercent = debt.rate,
                startDate = debt.date,
                currentStartDate = currentStartDate,
                waivedInterestRupees = debt.interestWaived,
                method = method,
                asOf = asOf,
                payments = rows.map { payment -> debtReplayPayment(debt, payment, currentStartDate) },
                compoundMonths = InterestEngine.compoundMonthsFor(debt.compoundFrequency),
                accrueThrough = effectiveAsOf(debt.due, debt.stopInterestAfterDue, asOf),
            )
        } else {
            paiseBalancesFromTerms(
                principalRupees = debt.amount,
                ratePercent = debt.rate,
                startDate = debt.date,
                paidPrincipalRupees = debt.paidPrincipal,
                paidInterestRupees = debt.paidInterest,
                waivedInterestRupees = debt.interestWaived,
                method = method,
                asOf = effectiveAsOf(debt.due, debt.stopInterestAfterDue, asOf),
                compoundMonths = InterestEngine.compoundMonthsFor(debt.compoundFrequency),
            )
        }
    }

    fun previewBorrowerPaymentPaise(
        borrower: Borrower,
        paymentPaise: Long,
        asOf: String = LocalDate.now().format(ledgerFormatter),
        payments: List<Payment>? = null,
        purpose: PaymentPurpose = PaymentPurpose.AUTOMATIC,
    ): InterestEngine.PaisePaymentSplit {
        explicitPaymentSplit(paymentPaise, purpose)?.let { return it }
        val bal = paiseBalancesForBorrower(borrower, asOf, payments)
        return InterestEngine.allocatePaymentPaise(
            outstandingPrincipal = bal.outstandingPrincipal,
            interestDue = bal.interestDue,
            paymentPaise = paymentPaise,
        )
    }

    fun previewDebtPaymentPaise(
        debt: Debt,
        paymentPaise: Long,
        asOf: String = LocalDate.now().format(ledgerFormatter),
        payments: List<DebtPayment>? = null,
        purpose: PaymentPurpose = PaymentPurpose.AUTOMATIC,
    ): InterestEngine.PaisePaymentSplit {
        explicitPaymentSplit(paymentPaise, purpose)?.let { return it }
        val bal = paiseBalancesForDebt(debt, asOf, payments)
        return InterestEngine.allocatePaymentPaise(
            outstandingPrincipal = bal.outstandingPrincipal,
            interestDue = bal.interestDue,
            paymentPaise = paymentPaise,
        )
    }

    private fun explicitPaymentSplit(paymentPaise: Long, purpose: PaymentPurpose): InterestEngine.PaisePaymentSplit? =
        when (purpose) {
            PaymentPurpose.INTEREST_ONLY -> InterestEngine.PaisePaymentSplit(paymentPaise, 0L, 0L)
            PaymentPurpose.PRINCIPAL_ONLY -> InterestEngine.PaisePaymentSplit(0L, paymentPaise, 0L)
            PaymentPurpose.AUTOMATIC -> null
        }

    private fun paiseBalancesFromTerms(
        principalRupees: Double,
        ratePercent: Double,
        startDate: String,
        paidPrincipalRupees: Double,
        paidInterestRupees: Double,
        waivedInterestRupees: Double,
        method: InterestEngine.PaiseMethod,
        asOf: String,
        compoundMonths: Int = 1,
    ): PaiseCalculation {
        val principalPaise = InterestEngine.rupeesToPaise(principalRupees)
        val start = LocalDate.parse(startDate, ledgerFormatter)
        val asOfDate = LocalDate.parse(asOf, ledgerFormatter)
        var state = InterestEngine.openPaiseLoan(
            principalPaise = principalPaise,
            annualRateBps = InterestEngine.ratePercentToBps(ratePercent),
            startDate = start,
            method = method,
            compoundMonths = compoundMonths,
        )
        state = InterestEngine.accruePaiseTo(state, asOfDate.plusDays(1))
        // v3.3.0: start from the engine's principal so Compound keeps interest it
        // capitalised on compounding dates (Simple / Reducing: equals principalPaise).
        val outstandingPrincipal = (state.outstandingPrincipalPaise - InterestEngine.rupeesToPaise(paidPrincipalRupees))
            .coerceAtLeast(0L)
        val interestDue = (
            state.interestDuePaise -
                InterestEngine.rupeesToPaise(paidInterestRupees) -
                InterestEngine.rupeesToPaise(waivedInterestRupees)
            ).coerceAtLeast(0L)
        return PaiseCalculation(InterestEngine.PaiseBalances(outstandingPrincipal, interestDue),
            state.interestDuePaise, InterestEngine.rupeesToPaise(paidInterestRupees))
    }

    /**
     * Personal-ledger replay: interest counts the payment/as-of date, then a
     * payment made on that date reduces principal/interest from the next day.
     */
    private data class ReplayPayment(
        val date: LocalDate,
        val principal: Long,
        val interest: Long,
        val automaticAmount: Long = 0L,
    )

    private data class ReplayResult(val state: InterestEngine.PaiseLoanState, val accrued: Long, val paid: Long)

    private fun replayPaiseToInclusive(
        state: InterestEngine.PaiseLoanState,
        payments: List<ReplayPayment>,
        asOfDate: LocalDate,
        accrueThrough: LocalDate,
    ): ReplayResult {
        var s = state
        var interestCredit = 0L
        var accrued = 0L
        var paid = 0L
        fun accrueState(to: LocalDate) {
            val before = s.interestDuePaise
            s = InterestEngine.accruePaiseTo(s, to)
            accrued += s.interestDuePaise - before
        }
        fun accrue(requested: LocalDate) {
            // Cap interest, not the payment timeline: late repayments still count.
            val to = minOf(requested, accrueThrough.plusDays(1))
            // Consume advance before a compounding boundary can charge interest on it.
            while (interestCredit > 0L && s.lastAccrualDate.isBefore(to)) {
                accrueState(s.lastAccrualDate.plusDays(1))
                val used = minOf(s.interestDuePaise, interestCredit)
                interestCredit -= used
                s = s.copy(interestDuePaise = s.interestDuePaise - used,
                    pendingCapitalPaise = (s.pendingCapitalPaise - used).coerceAtLeast(0L))
            }
            accrueState(to)
            val used = minOf(s.interestDuePaise, interestCredit)
            interestCredit -= used
            s = s.copy(interestDuePaise = s.interestDuePaise - used,
                pendingCapitalPaise = (s.pendingCapitalPaise - used).coerceAtLeast(0L))
        }
        val ordered = payments
            .filter { !it.date.isAfter(asOfDate) && !it.date.isBefore(state.startDate) }
            .sortedBy { it.date }
        for (payment in ordered) {
            accrue(payment.date.plusDays(1))
            if (payment.automaticAmount > 0L) {
                val (updated, split) = InterestEngine.applyPaymentPaise(s, payment.automaticAmount)
                s = updated
                paid += split.towardInterest
            } else {
                // Replay the saved purpose, never split the same money a second time.
                val paidInterest = minOf(payment.interest, s.interestDuePaise)
                interestCredit += payment.interest - paidInterest
                paid += payment.interest
                s = s.copy(
                    outstandingPrincipalPaise = (s.outstandingPrincipalPaise - payment.principal).coerceAtLeast(0L),
                    interestDuePaise = s.interestDuePaise - paidInterest,
                    pendingCapitalPaise = (s.pendingCapitalPaise - paidInterest).coerceAtLeast(0L),
                )
            }
        }
        accrue(asOfDate.plusDays(1))
        return ReplayResult(s, accrued, paid)
    }

    private fun borrowerReplayPayment(
        borrower: Borrower,
        payment: Payment,
        currentStartDate: String,
    ): ReplayPayment {
        val date = parseLedgerDate(payment.date) ?: LocalDate.MIN
        if (!isOnOrAfter(payment.date, borrower.date)) return ReplayPayment(date, 0L, 0L)
        if (!hasSavedSplit(payment.amount, payment.principal, payment.interest, payment.penaltyPaise, payment.roundingPaise)
            && payment.type == "Both" && payment.principal == 0.0 && payment.interest == 0.0) {
            return ReplayPayment(date, 0L, 0L, InterestEngine.rupeesToPaise(payment.amount))
        }
        val principal = borrowerPrincipalAmount(payment)
        val interest = paymentInterestAmount(payment)
        val explicitCurrentInterest = isCurrentPeriodInterestPayment(
                payment.interestAllocationType,
                interest,
                payment.interestPeriodStartDate,
                currentStartDate,
            )
        val legacyCurrentInterest = (
            interest > 0.0 &&
                payment.interestAllocationType in currentPeriodAllocations &&
                payment.interestPeriodStartDate.isBlank()
            )
        val currentInterest = if (explicitCurrentInterest || legacyCurrentInterest) {
            interest
        } else {
            0.0
        }
        return ReplayPayment(date, InterestEngine.rupeesToPaise(principal), InterestEngine.rupeesToPaise(currentInterest))
    }

    private fun debtReplayPayment(
        debt: Debt,
        payment: DebtPayment,
        currentStartDate: String,
    ): ReplayPayment {
        val date = parseLedgerDate(payment.date) ?: LocalDate.MIN
        if (!isOnOrAfter(payment.date, debt.date)) return ReplayPayment(date, 0L, 0L)
        if (!hasSavedSplit(payment.amount, payment.principal, payment.interest, payment.penaltyPaise, payment.roundingPaise)
            && payment.type == "Both" && payment.principal == 0.0 && payment.interest == 0.0) {
            return ReplayPayment(date, 0L, 0L, InterestEngine.rupeesToPaise(payment.amount))
        }
        val principal = debtPrincipalAmount(payment)
        val interest = debtPaymentInterestAmount(payment)
        val explicitCurrentInterest = isCurrentPeriodInterestPayment(
                payment.interestAllocationType,
                interest,
                payment.interestPeriodStartDate,
                currentStartDate,
            )
        val legacyCurrentInterest = (
            interest > 0.0 &&
                payment.interestAllocationType in currentPeriodAllocations &&
                payment.interestPeriodStartDate.isBlank()
            )
        val currentInterest = if (explicitCurrentInterest || legacyCurrentInterest) {
            interest
        } else {
            0.0
        }
        return ReplayPayment(date, InterestEngine.rupeesToPaise(principal), InterestEngine.rupeesToPaise(currentInterest))
    }

    private fun paiseBalancesFromReplay(
        principalRupees: Double,
        ratePercent: Double,
        startDate: String,
        currentStartDate: String,
        waivedInterestRupees: Double,
        method: InterestEngine.PaiseMethod,
        asOf: String,
        payments: List<ReplayPayment>,
        compoundMonths: Int = 1,
        accrueThrough: String = asOf,
    ): PaiseCalculation {
        val originalStart = LocalDate.parse(startDate, ledgerFormatter)
        val start = LocalDate.parse(currentStartDate, ledgerFormatter)
        val asOfDate = LocalDate.parse(asOf, ledgerFormatter)
        val priorPrincipal = payments.filter { !it.date.isBefore(originalStart) && it.date.isBefore(start) }
            .sumOf { it.principal }
        val state = InterestEngine.openPaiseLoan(
            principalPaise = (InterestEngine.rupeesToPaise(principalRupees) - priorPrincipal).coerceAtLeast(0L),
            annualRateBps = InterestEngine.ratePercentToBps(ratePercent),
            startDate = start,
            // Personal loans accrue simple interest on principal still owed.
            // Keep the flat-rate engine/EMI contract unchanged outside this policy.
            method = if (method == InterestEngine.PaiseMethod.SIMPLE) InterestEngine.PaiseMethod.REDUCING else method,
            compoundMonths = compoundMonths,
        )
        val replay = replayPaiseToInclusive(state, payments, asOfDate, LocalDate.parse(accrueThrough, ledgerFormatter))
        val interestDue = (
            replay.state.interestDuePaise - InterestEngine.rupeesToPaise(waivedInterestRupees)
            ).coerceAtLeast(0L)
        return PaiseCalculation(InterestEngine.PaiseBalances(replay.state.outstandingPrincipalPaise, interestDue),
            replay.accrued, replay.paid)
    }

    /**
     * Fill an unclassified payment from the preview; preserve an explicit saved
     * split or interest-only/principal-only intent. Automatic excess stays on
     * [Payment.amount]. v3.3.0: settling within ₹1 (either side) closes the
     * loan with a signed [Payment.roundingPaise]; overpaying by ₹1+ closes it
     * with [Payment.penaltyPaise] = paid − rounded total. Invariant per row:
     * interest + principal + penaltyPaise + roundingPaise == amount (paise).
     * [priorPayments] must be existing rows only (exclude [payment] itself).
     */
    fun alignBorrowerPaymentToPaisePreview(
        borrower: Borrower,
        payment: Payment,
        priorPayments: List<Payment>? = null,
        asOf: String = payment.date.ifBlank { LocalDate.now().format(ledgerFormatter) },
    ): Payment {
        if (!usesPaiseMethod(borrower.intType)) return payment
        if (!isOnOrAfter(payment.date, borrower.date) ||
            hasSavedSplit(payment.amount, payment.principal, payment.interest, payment.penaltyPaise, payment.roundingPaise)) return payment
        if (payment.type == "Interest Only") return payment.copy(principal = 0.0, interest = payment.amount,
            penaltyPaise = 0L, roundingPaise = 0L)
        if (payment.type == "Principal Only") return payment.copy(principal = payment.amount, interest = 0.0,
            interestAllocationType = PRINCIPAL_REPAYMENT, penaltyPaise = 0L, roundingPaise = 0L)
        val paymentPaise = InterestEngine.rupeesToPaise(payment.amount)
        val priors = priorPayments?.filter { it.loanId == borrower.id && it.id != payment.id }
        val split = previewBorrowerPaymentPaise(borrower, paymentPaise, asOf, priors)
        val interest = InterestEngine.paiseToRupees(split.towardInterest)
        val principal = InterestEngine.paiseToRupees(split.towardPrincipal)
        val allocation = if (split.towardInterest > 0L) CURRENT_PERIOD_INTEREST else PRINCIPAL_REPAYMENT
        val currentStartDate = borrowerCurrentInterestStartDate(borrower, priors.orEmpty().filter { it.date <= asOf })
        val (periodStart, periodEnd) = periodRangeFor(allocation, currentStartDate, asOf)
        val type = when {
            split.towardInterest > 0L && split.towardPrincipal > 0L -> "Both"
            split.towardInterest > 0L -> "Interest Only"
            split.towardPrincipal > 0L -> "Principal Only"
            else -> payment.type
        }
        return payment.copy(
            type = type,
            principal = principal,
            interest = interest,
            interestAllocationType = allocation,
            interestPeriodStartDate = periodStart,
            interestPeriodEndDate = periodEnd,
            notes = notesWithEngineTags(payment.notes, split),
            penaltyPaise = split.penaltyPaise,
            roundingPaise = split.roundingPaise,
        )
    }

    fun alignDebtPaymentToPaisePreview(
        debt: Debt,
        payment: DebtPayment,
        priorPayments: List<DebtPayment>? = null,
        asOf: String = payment.date.ifBlank { LocalDate.now().format(ledgerFormatter) },
    ): DebtPayment {
        if (!usesPaiseMethod(debt.intType)) return payment
        if (!isOnOrAfter(payment.date, debt.date) ||
            hasSavedSplit(payment.amount, payment.principal, payment.interest, payment.penaltyPaise, payment.roundingPaise)) return payment
        if (payment.type == "Interest Only") return payment.copy(principal = 0.0, interest = payment.amount,
            penaltyPaise = 0L, roundingPaise = 0L)
        if (payment.type == "Principal Only") return payment.copy(principal = payment.amount, interest = 0.0,
            interestAllocationType = PRINCIPAL_REPAYMENT, penaltyPaise = 0L, roundingPaise = 0L)
        val paymentPaise = InterestEngine.rupeesToPaise(payment.amount)
        val priors = priorPayments?.filter { it.debtId == debt.id && it.id != payment.id }
        val split = previewDebtPaymentPaise(debt, paymentPaise, asOf, priors)
        val interest = InterestEngine.paiseToRupees(split.towardInterest)
        val principal = InterestEngine.paiseToRupees(split.towardPrincipal)
        val allocation = if (split.towardInterest > 0L) CURRENT_PERIOD_INTEREST else PRINCIPAL_REPAYMENT
        val currentStartDate = debtCurrentInterestStartDate(debt, priors.orEmpty().filter { it.date <= asOf })
        val (periodStart, periodEnd) = periodRangeFor(allocation, currentStartDate, asOf)
        val type = when {
            split.towardInterest > 0L && split.towardPrincipal > 0L -> "Both"
            split.towardInterest > 0L -> "Interest Only"
            split.towardPrincipal > 0L -> "Principal Only"
            else -> payment.type
        }
        return payment.copy(
            type = type,
            principal = principal,
            interest = interest,
            interestAllocationType = allocation,
            interestPeriodStartDate = periodStart,
            interestPeriodEndDate = periodEnd,
            notes = notesWithEngineTags(payment.notes, split),
            penaltyPaise = split.penaltyPaise,
            roundingPaise = split.roundingPaise,
        )
    }

    private fun hasSavedSplit(amount: Double, principal: Double, interest: Double, penalty: Long, rounding: Long): Boolean =
        amount > 0.0 && principal >= 0.0 && interest >= 0.0 &&
            InterestEngine.rupeesToPaise(amount) == InterestEngine.rupeesToPaise(principal) +
            InterestEngine.rupeesToPaise(interest) + penalty + rounding

    /**
     * Account penalty rupees derived from a posted row.
     * Round via integer paise so Double dust after paise→rupees never invents a penalty.
     * v3.3.0: an excess under ₹1 is rounding, not a penalty (returns 0).
     */
    fun khathaPenaltyRupees(amount: Double, principal: Double, interest: Double): Double {
        val penaltyPaise = (
            InterestEngine.rupeesToPaise(amount) -
                InterestEngine.rupeesToPaise(principal) -
                InterestEngine.rupeesToPaise(interest)
            ).coerceAtLeast(0L)
        return if (penaltyPaise < InterestEngine.ROUNDING_THRESHOLD_PAISE) 0.0
        else InterestEngine.paiseToRupees(penaltyPaise)
    }

    /**
     * v3.3.0 — penalty for display. Rows written by 3.3.0+ carry penaltyPaise /
     * roundingPaise; legacy rows (both 0) fall back to the derived value.
     */
    fun penaltyPaiseOf(payment: Payment): Long =
        if (payment.penaltyPaise != 0L || payment.roundingPaise != 0L) payment.penaltyPaise
        else InterestEngine.rupeesToPaise(khathaPenaltyRupees(payment.amount, payment.principal, payment.interest))

    fun penaltyPaiseOf(payment: DebtPayment): Long =
        if (payment.penaltyPaise != 0L || payment.roundingPaise != 0L) payment.penaltyPaise
        else InterestEngine.rupeesToPaise(khathaPenaltyRupees(payment.amount, payment.principal, payment.interest))

    // ── v3.3.0 ledger note tags (engine-written; re-derived on every re-split) ──

    const val PENALTY_NOTE_PREFIX = "Penalty on this account"
    const val ROUNDING_WRITE_OFF_NOTE_PREFIX = "Rounding write-off"
    const val ROUNDING_OVERPAY_NOTE_PREFIX = "Rounding adjustment"
    private val engineNotePrefixes = listOf(PENALTY_NOTE_PREFIX, ROUNDING_WRITE_OFF_NOTE_PREFIX, ROUNDING_OVERPAY_NOTE_PREFIX)

    /** User notes with previous engine tags removed, then current tags appended. */
    fun notesWithEngineTags(notes: String, split: InterestEngine.PaisePaymentSplit): String {
        val userLines = notes.lines().filterNot { line -> engineNotePrefixes.any { line.trimStart().startsWith(it) } }
        val tags = buildList {
            if (split.penaltyPaise > 0L) add("$PENALTY_NOTE_PREFIX ${InterestEngine.formatPenaltyRupees(split.penaltyPaise)}")
            if (split.roundingPaise > 0L) {
                add("$ROUNDING_OVERPAY_NOTE_PREFIX +${InterestEngine.formatPaiseRupees(split.roundingPaise)} (rounding, not a penalty)")
            }
            if (split.roundingPaise < 0L) {
                add("$ROUNDING_WRITE_OFF_NOTE_PREFIX ${InterestEngine.formatPaiseRupees(-split.roundingPaise)} (settled within ₹1, loan closed)")
            }
        }
        return (userLines + tags).joinToString("\n").trim('\n')
    }

    // ── v3.3.0 whole-rupee settlement quotes (UI helpers) ──

    fun settlementQuoteForBorrower(
        borrower: Borrower,
        asOf: String = LocalDate.now().format(ledgerFormatter),
        payments: List<Payment>? = null,
    ): InterestEngine.SettlementQuote =
        InterestEngine.settlementQuote(paiseBalancesForBorrower(borrower, asOf, payments))

    fun settlementQuoteForDebt(
        debt: Debt,
        asOf: String = LocalDate.now().format(ledgerFormatter),
        payments: List<DebtPayment>? = null,
    ): InterestEngine.SettlementQuote =
        InterestEngine.settlementQuote(paiseBalancesForDebt(debt, asOf, payments))

    // ── v3.3.0 payment-date validation ──

    /** Null when OK (future dates are allowed — UI confirms); otherwise a message the UI can show. */
    fun paymentDateError(startDate: String, paymentDate: String): String? =
        when (InterestEngine.checkPaymentDate(startDate, paymentDate)) {
            InterestEngine.PaymentDateCheck.BEFORE_START -> InterestEngine.PAYMENT_BEFORE_START_MESSAGE
            InterestEngine.PaymentDateCheck.INVALID -> "Payment date is not a valid date."
            else -> null
        }

    fun isFuturePaymentDate(paymentDate: String): Boolean = InterestEngine.isFutureDate(paymentDate)

    // ── v3.3.0 re-split after delete / undo / back-dated insert ──

    private fun <T> replayOrder(rows: List<T>, date: (T) -> String, createdAt: (T) -> Long, id: (T) -> String): List<T> =
        rows.sortedWith(compareBy<T>({ date(it) }, { createdAt(it) }, { id(it) }))

    /**
     * Re-aligns every payment of [borrower] in replay order (date, createdAt, id)
     * so each row's principal / interest / penalty / rounding tags match the
     * engine only when a row has no saved split. Never rewrite classified history.
     * Returns rows in replay order. Non-paise types are returned unchanged.
     */
    fun resplitBorrowerPayments(borrower: Borrower, payments: List<Payment>): List<Payment> {
        val rows = replayOrder(payments.filter { it.loanId == borrower.id }, { it.date }, { it.createdAt }, { it.id })
        if (!usesPaiseMethod(borrower.intType)) return rows
        // Rows are the only truth here: never let stale paid* aggregates leak in
        // through the no-prior-rows (terms) path for the first row.
        val base = borrower.copy(paid = 0.0, paidPrincipal = 0.0, paidInterest = 0.0)
        val done = mutableListOf<Payment>()
        for (row in rows) {
            done += alignBorrowerPaymentToPaisePreview(base, row, priorPayments = done.toList(), asOf = row.date)
        }
        return done
    }

    fun resplitDebtPayments(debt: Debt, payments: List<DebtPayment>): List<DebtPayment> {
        val rows = replayOrder(payments.filter { it.debtId == debt.id }, { it.date }, { it.createdAt }, { it.id })
        if (!usesPaiseMethod(debt.intType)) return rows
        val base = debt.copy(paid = 0.0, paidPrincipal = 0.0, paidInterest = 0.0)
        val done = mutableListOf<DebtPayment>()
        for (row in rows) {
            done += alignDebtPaymentToPaisePreview(base, row, priorPayments = done.toList(), asOf = row.date)
        }
        return done
    }

}
