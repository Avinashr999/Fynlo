package app.fynlo.logic

import app.fynlo.data.model.Transaction
import java.math.RoundingMode
import java.security.MessageDigest

/** A match invites comparison. It never establishes that an entry should be removed. */
data class DuplicatePair(val original: Transaction, val candidate: Transaction) {
    // Retain only a device-local fingerprint. Changing either record's substance reopens the question.
    val key: String by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        for (t in listOf(original, candidate).sortedBy { it.id }) {
            listOf(t.id, t.projectId.ifBlank { "personal" }, t.date, t.type.lowercase(),
                t.amount.toString(), t.fromAcct, t.toAcct, t.category, t.ref, t.desc, t.notes).forEach {
                digest.update("${it.length}:$it".toByteArray())
            }
        }
        java.util.Base64.getEncoder().encodeToString(digest.digest())
    }
}

class DuplicateReview(history: List<Transaction> = emptyList()) {
    private data class Bucket(val project: String, val date: String, val type: String, val amount: Long)
    private val index = mutableMapOf<Bucket, MutableList<Transaction>>()

    init { history.forEach(::add) }

    private fun bucket(t: Transaction): Bucket? {
        val type = t.type.trim().lowercase()
        if (type !in listOf("income", "expense", "transfer") || t.isGeneratedJournalEntry() ||
            !t.amount.isFinite() || t.amount <= 0 || t.date.isBlank()) return null
        return Bucket(t.projectId.ifBlank { "personal" }, t.date, type,
            t.amount.toBigDecimal().movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong())
    }

    fun add(t: Transaction) {
        bucket(t)?.let { index.getOrPut(it) { mutableListOf() }.add(t) }
    }

    private fun account(a: String, b: String, idA: String, idB: String): Boolean =
        if (idA.isNotBlank() && idB.isNotBlank()) idA == idB
        else a.isNotBlank() && a.trim().equals(b.trim(), ignoreCase = true)

    fun matches(t: Transaction, separate: Set<String> = emptySet()): List<DuplicatePair> {
        val k = bucket(t) ?: return emptyList()
        return index[k].orEmpty().mapNotNull { old ->
            if (old.id == t.id ||
                (k.type != "income" && !account(t.fromAcct, old.fromAcct, t.fromAcctId, old.fromAcctId)) ||
                (k.type != "expense" && !account(t.toAcct, old.toAcct, t.toAcctId, old.toAcctId))) return@mapNotNull null
            DuplicatePair(old, t).takeUnless { separate.isNotEmpty() && it.key in separate }
        }
    }

    companion object {
        fun scan(rows: List<Transaction>, separate: Set<String> = emptySet()): List<DuplicatePair> {
            val index = DuplicateReview()
            return buildList {
                rows.sortedWith(compareBy<Transaction> { it.createdAt }.thenBy { it.id }).forEach {
                    addAll(index.matches(it, separate))
                    index.add(it)
                }
            }
        }
    }
}
