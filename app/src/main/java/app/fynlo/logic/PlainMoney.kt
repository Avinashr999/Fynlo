package app.fynlo.logic

import app.fynlo.data.model.Transaction
import java.time.LocalDate

internal data class MoneyQuery(val amount: Double, val terms: List<String>, val outgoing: Boolean, val incoming: Boolean) {
    fun matches(t: Transaction): Boolean {
        if (t.isGeneratedJournalEntry() || kotlin.math.abs(t.amount - amount) >= .005) return false
        if (outgoing && t.fromAcct.isBlank() && !t.type.equals("expense",true)) return false
        if (incoming && t.toAcct.isBlank() && !t.type.equals("income",true)) return false
        val text = listOf(t.desc,t.notes,t.person,t.category,t.fromAcct,t.toAcct,t.date).joinToString(" ")
        return terms.all { text.contains(it,true) }
    }
}

internal data class EntryDraft(val income: Boolean, val amount: Double, val date: String, val category: String?)

internal object PlainMoney {
    private val number = Regex("""(?<![\w.,+-])(\d[\d,]*(?:\.\d+)?)\s*(lakhs?|lacs?|crores?|thousand|k|లక్షలు|లక్ష|కోట్లు|కోటి|వేలు|వెయ్యి)?(?![\d.,a-z])""")
    private val grouping = Regex("""(?:\d+|\d{1,3}(?:,\d{3})+|\d{1,2}(?:,\d{2})+,\d{3})(?:\.\d+)?""")
    private val filler = setOf("where","did","my","go","went","to","the","from","on","in","show","me","of","rs","inr","rupees","ఎక్కడికి","వెళ్ళాయి","నా")
    private val out = setOf("spent","paid","expense","go","went","ఖర్చు","చెల్లించాను")
    private val into = setOf("received","earned","income","వచ్చింది","వచ్చాయి","ఆదాయం")
    fun query(text: String): MoneyQuery? {
        val normalized = text.lowercase().map { if (it in '౦'..'౯') '0' + (it - '౦') else it }.joinToString("")
            .replace('₹',' ').trim().trimEnd('?','!','.')
        if (normalized.length > 300 || normalized.contains('%')) return null
        val match = number.find(normalized) ?: return null
        val rest = normalized.removeRange(match.range)
        if (rest.any { it.isDigit() || it in "+-/" }) return null
        val raw = match.groupValues[1]
        if (!grouping.matches(raw)) return null
        val factor = when(match.groupValues[2]) {
            "" -> 1
            "k","thousand","వేలు","వెయ్యి" -> 1000
            "crore","crores","కోటి","కోట్లు" -> 10000000
            else -> 100000
        }
        val value = raw.replace(",","").toBigDecimal() * factor.toBigDecimal()
        if (value.signum() <= 0 || value.stripTrailingZeros().scale() > 2 || value.precision() - value.scale() > 12) return null
        val words = rest.split(Regex("""[\s,?!.]+""")).filter { it.isNotBlank() }
        return MoneyQuery(value.toDouble(), words.filterNot { it in filler || it in out || it in into },
            words.any { it in out }, words.any { it in into })
    }

    private val linked = Regex("loan|borrow|lend|lent|debt|repay|invest|transfer|withdraw|principal|interest|profit|అప్పు|రుణ|వడ్డీ|పెట్టుబడి|బదిలీ")
    fun draft(text: String, today: LocalDate): EntryDraft? {
        val q = query(text) ?: return null
        val s = text.lowercase()
        if (q.terms.any { it in setOf("million","billion","hundred","lakh","crore","thousand","lakhs","crores") } ||
            q.incoming == q.outgoing || linked.containsMatchIn(s) ||
            Regex("""\b(go|went|tomorrow|last|next|not|never|minus)\b|రేపు|లేదు""").containsMatchIn(s)) return null
        val yesterday = "yesterday" in s || "నిన్న" in s
        if (yesterday && ("today" in s || "ఈరోజు" in s)) return null
        val category = when {
            q.incoming -> if ("salary" in s || "జీత" in s) "Salary" else null
            "food" in s || "భోజన" in s -> "Food"
            "fuel" in s || "petrol" in s || "పెట్రోల్" in s -> "Fuel"
            "rent" in s || "అద్దె" in s -> "Rent"
            else -> null
        }
        return EntryDraft(q.incoming,q.amount,(if (yesterday) today.minusDays(1) else today).toString(),category)
    }
}

internal fun shareLabel(part: Double, total: Double): String =
    if (total <= 0 || !total.isFinite() || !part.isFinite()) "Unavailable"
    else java.lang.String.format(java.util.Locale.ROOT,"%.1f%%",100 * part / total)

internal fun Transaction.plainExplanation() = when {
    isGeneratedJournalEntry() -> "This is a journal entry. It does not move cash again."
    type.equals("Transfer",true) -> "Money moved between accounts. The transfer itself adds no income."
    category == "Loan Repayment" -> "Principal replaces money owed to you with cash. Only the interest portion is earnings."
    category == "Debt Repayment" -> "Principal reduces both cash and debt. Interest is a separate cost."
    category == "Investment Returns" -> "A withdrawal can include returned capital. The full receipt is not necessarily profit."
    category == "Debt Received" -> "Borrowing adds cash and a matching debt."
    category == "Lending" -> "Cash went out and a borrower now owes you money."
    category == "Investment" -> "The money went into an investment. Check its current value in Investments."
    else -> "Follow the accounts below to see where this entry was recorded."
}
