package app.fynlo.logic

import app.fynlo.data.model.Account
import app.fynlo.data.model.Borrower
import app.fynlo.data.model.Debt
import app.fynlo.data.model.DebtPayment
import app.fynlo.data.model.Payment
import app.fynlo.data.model.Transaction
import java.math.RoundingMode

enum class CashDirection { IN, OUT, INTERNAL, ADJUSTMENT }

enum class FlowType(val direction: CashDirection) {
    INCOME(CashDirection.IN), EXPENSE(CashDirection.OUT), TRANSFER(CashDirection.INTERNAL),
    LENDING(CashDirection.OUT), LOAN_RECEIPT(CashDirection.IN),
    DEBT_REPAY(CashDirection.OUT), DEBT_RECEIVED(CashDirection.IN),
    INVESTMENT(CashDirection.OUT), WITHDRAWAL(CashDirection.IN),
    CORRECTION(CashDirection.ADJUSTMENT)
}

data class FlowEntry(
    val from: String, val to: String, val amount: Double, val label: String,
    val date: String, val flowType: FlowType, val sourceId: String, val destinationId: String,
    val review: String = "",
)

data class AccountMovement(val name: String, val incoming: Double, val outgoing: Double)

internal fun List<FlowEntry>.cashTotal() = sumOf {
    it.amount.toBigDecimal().setScale(2, RoundingMode.HALF_UP)
}.toDouble()

data class MoneyFlowReport(
    val entries: List<FlowEntry>,
    val accounts: List<AccountMovement>,
    val unlinked: List<String>,
) {
    val totalIn = entries.filter { it.flowType.direction == CashDirection.IN }.cashTotal()
    val totalOut = entries.filter { it.flowType.direction == CashDirection.OUT }.cashTotal()
    val lentOut = entries.filter { it.flowType == FlowType.LENDING }.cashTotal()
    val net get() = (totalIn.toBigDecimal() - totalOut.toBigDecimal()).toDouble()

    companion object {
        private data class Parent(val project: String, val id: String)
        private data class Receipt(val parent: Parent, val kind: FlowType, val date: String, val paise: Long)
        private fun parent(project: String, id: String) = Parent(project.ifBlank { "personal" }, id)
        private fun receipt(owner: Parent, kind: FlowType, date: String, amount: Double) =
            Receipt(owner, kind, date, amount.toBigDecimal().movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong())

        // Only posted transactions move cash. Payment records provide link checks, never a second posting.
        fun build(
            transactions: List<Transaction>, accounts: List<Account>,
            borrowers: List<Borrower> = emptyList(), debts: List<Debt> = emptyList(),
            payments: List<Payment> = emptyList(), debtPayments: List<DebtPayment> = emptyList(),
        ): MoneyFlowReport {
            val loans = borrowers.associateBy { parent(it.projectId, it.id) }
            val liabilities = debts.associateBy { parent(it.projectId, it.id) }
            val byId = accounts.associateBy { parent(it.projectId, it.id) }
            val byName = accounts.groupBy { parent(it.projectId, it.name) }
            val linked = mutableMapOf<String, Receipt>()
            val history = mutableListOf<Pair<Receipt, String>>()
            payments.forEach {
                history += receipt(parent(it.projectId, it.loanId), FlowType.LOAN_RECEIPT, it.date, it.amount) to it.name
                linked["loan-payment-${it.id}"] = history.last().first
            }
            val externalDebts = debtPayments.filter { it.id.startsWith("external-") }
                .mapTo(hashSetOf()) { parent(it.projectId, it.debtId) }
            debtPayments.filterNot { it.id.startsWith("external-") }.forEach {
                history += receipt(parent(it.projectId, it.debtId), FlowType.DEBT_REPAY, it.date, it.amount) to it.name
                linked["debt-payment-${it.id}"] = history.last().first
            }
            val expected = history.groupBy({ it.first }, { it.second })
            val posted = mutableMapOf<Receipt, Int>()
            val disbursed = mutableSetOf<Parent>()
            val borrowed = mutableSetOf<Parent>()
            transactions.filter { it.category == "Lending" && it.isGeneratedJournalEntry() &&
                "outside_funding" in it.tags.split(",") }.forEach { disbursed += parent(it.projectId, it.ref) }
            val entries = transactions.distinctBy { parent(it.projectId, it.id) }.mapNotNull { t ->
                if (t.isGeneratedJournalEntry() || !t.amount.isFinite() || t.amount <= 0) return@mapNotNull null
                val category = t.category.trim().lowercase()
                val type = t.type.trim().lowercase()
                val kind = when (type) {
                    "transfer" -> FlowType.TRANSFER
                    "income" -> when (category) {
                        "loan repayment", "loan recovery" -> FlowType.LOAN_RECEIPT
                        "debt received" -> FlowType.DEBT_RECEIVED
                        "investment returns" -> FlowType.WITHDRAWAL
                        "balance correction" -> FlowType.CORRECTION
                        else -> FlowType.INCOME
                    }
                    "expense" -> when (category) {
                        "lending" -> FlowType.LENDING
                        "debt repayment" -> FlowType.DEBT_REPAY
                        "investment" -> FlowType.INVESTMENT
                        "balance correction" -> FlowType.CORRECTION
                        else -> FlowType.EXPENSE
                    }
                    "investment" -> FlowType.INVESTMENT
                    else -> return@mapNotNull null
                }
                fun resolve(id: String, name: String) = if (id.isNotBlank()) byId[parent(t.projectId, id)]
                    else byName[parent(t.projectId, name)]?.singleOrNull()
                val source = if (type != "income") resolve(t.fromAcctId, t.fromAcct) else null
                val destination = if (type == "income" || type == "transfer") resolve(t.toAcctId, t.toAcct) else null
                val owner = parent(t.projectId, t.ref)
                val loan = loans[owner]
                val debt = liabilities[owner]
                val issues = mutableListOf<String>()
                if ((type != "income" && source == null) ||
                    ((type == "income" || type == "transfer") && destination == null)) issues += "Check account"
                val party = when (kind) {
                    FlowType.LENDING, FlowType.LOAN_RECEIPT -> loan?.name
                    FlowType.DEBT_REPAY, FlowType.DEBT_RECEIVED -> debt?.name
                    else -> t.category
                }
                if (party == null) issues += "Unlinked history"
                when (kind) {
                    FlowType.LENDING -> disbursed += owner
                    FlowType.DEBT_RECEIVED -> borrowed += owner
                    FlowType.LOAN_RECEIPT, FlowType.DEBT_REPAY -> {
                        val key = receipt(owner, kind, t.date, t.amount)
                        val identified = t.id.startsWith("loan-payment-") || t.id.startsWith("debt-payment-")
                        if (identified && linked[t.id] != key) {
                            issues += "Check payment ID"
                        } else {
                            val count = (posted[key] ?: 0) + 1
                            posted[key] = count
                            if (count > expected[key].orEmpty().size) issues += "Check payment link"
                        }
                    }
                    else -> Unit
                }
                val external = party.orEmpty().ifBlank { t.category.ifBlank { t.type } }
                val from = if (type == "income") external else source?.name ?: t.fromAcct.ifBlank { "Unknown" }
                val to = if (type == "income" || type == "transfer") destination?.name ?: t.toAcct.ifBlank { "Unknown" }
                    else external
                FlowEntry(from, to, t.amount, t.desc.ifBlank { t.category.ifBlank { t.type } }, t.date, kind,
                    source?.id.orEmpty(), destination?.id.orEmpty(), issues.joinToString(" · "))
            }.sortedByDescending { it.date }

            val review = buildList {
                expected.forEach { (key, names) ->
                    val missing = names.size - (posted[key] ?: 0)
                    if (missing > 0) {
                        val kind = if (key.kind == FlowType.LOAN_RECEIPT) "Loan" else "Debt"
                        val noun = if (missing == 1) "payment" else "payments"
                        add("$kind · ${names.first()} · ${key.date} · $missing $noun without a matching cash entry")
                    }
                }
                val recorded = expected.keys.mapTo(hashSetOf()) { it.parent to it.kind }
                loans.forEach { (key, loan) ->
                    if (key !in disbursed) add("${loan.name} · No linked lending entry")
                    if (loan.paid > 0 && (key to FlowType.LOAN_RECEIPT) !in recorded)
                        add("${loan.name} · Collection history missing")
                }
                liabilities.forEach { (key, debt) ->
                    if (key !in borrowed && !debt.id.startsWith("reimburse-external-")) add("${debt.name} · No linked borrowing entry")
                    if (debt.paid > 0 && key !in externalDebts && (key to FlowType.DEBT_REPAY) !in recorded)
                        add("${debt.name} · Repayment history missing")
                }
            }
            val cash = entries.filter { it.flowType != FlowType.CORRECTION }
            val incoming = cash.groupBy { it.destinationId }
            val outgoing = cash.groupBy { it.sourceId }
            val activity = accounts.map { account ->
                AccountMovement(account.name, incoming[account.id].orEmpty().cashTotal(),
                    outgoing[account.id].orEmpty().cashTotal())
            }.sortedByDescending { it.incoming + it.outgoing }
            return MoneyFlowReport(entries, activity, review)
        }
    }
}
