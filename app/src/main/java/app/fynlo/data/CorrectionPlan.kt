package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.NetWorthTotals
import app.fynlo.logic.isOperatingCashEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

internal data class RowChange<T>(val old: T?, val new: T?)

internal fun <T : Any> changes(old: List<T>, new: List<T>, key: (T) -> String): List<RowChange<T>> {
    val a = old.associateBy(key)
    val b = new.associateBy(key)
    return (a.keys + b.keys).filter { a[it] != b[it] }.map { RowChange(a[it], b[it]) }
}

internal fun BackupData.totals(project: String, date: String): FinancialSummary {
    fun include(id: String) = ProjectScope.belongsToSelectedProject(id, project)
    val operating = transactions.filter { include(it.projectId) && it.isOperatingCashEntry() }
    return NetWorthTotals.calculate(
        accounts.filter { include(it.projectId) }, investments.filter { include(it.projectId) },
        borrowers.filter { include(it.projectId) }, debts.filter { include(it.projectId) },
        payments.filter { include(it.projectId) }, debtPayments.filter { include(it.projectId) }, date
    ).copy(
        totalIncome = operating.filter { it.type.equals("Income", true) }.sumOf { it.amount },
        totalExpenses = operating.filter { it.type.equals("Expense", true) }.sumOf { it.amount },
    )
}

@Serializable
internal data class CorrectionPlan(
    val id: String,
    val title: String,
    val date: String,
    val before: BackupData,
    val after: BackupData,
    val recovery: Boolean = false,
) {
    fun entries(): List<Pair<String, String>> = buildList {
        val json = BackupIntegrity.exportJson
        val a = json.encodeToJsonElement(before).jsonObject
        val b = json.encodeToJsonElement(after).jsonObject
        val known = before.auditEvents.mapTo(hashSetOf()) { it.id }
        after.auditEvents.filter { it.id !in known && it.entityType == "loan_review" }.forEach {
            add(it.projectId to it.title + " · " + it.reason)
        }
        for (table in listOf("accounts", "transactions", "investments", "borrowers", "debts", "payments", "debtPayments")) {
            fun rows(obj: JsonObject) = obj.getValue(table).jsonArray.map { it.jsonObject }
            for ((old, new) in changes(rows(a), rows(b)) { it.getValue("id").jsonPrimitive.content }) {
                val row = new ?: old!!
                fun field(k: String) = row[k]?.jsonPrimitive?.content.orEmpty()
                val kind = when (table) {
                    "transactions" -> field("type")
                    "investments" -> "Investment"
                    "accounts" -> "Account"
                    "borrowers" -> "Loan"
                    "payments" -> "Loan payment"
                    "debtPayments" -> "Debt payment"
                    else -> "Debt"
                }
                val label = listOf(kind, field("date"), field("name"), field("category"),
                    field("amount").ifBlank { field("invested") }, field("fundingSource"), field("id").takeLast(8)).filter { it.isNotBlank() }.joinToString(" · ")
                fun readable(key: String) = when (key) {
                    "fromAcctId" -> "Source account link"
                    "toAcctId" -> "Destination account link"
                    "fromAcct" -> "From"
                    "toAcct" -> "To"
                    "ref" -> "Linked record"
                    "desc" -> "Description"
                    else -> key.replace(Regex("([A-Z])"), " $1").replaceFirstChar { it.uppercase() }
                }
                fun value(record: JsonObject, key: String) =
                    record[key]?.jsonPrimitive?.content.orEmpty().ifBlank { "None" }
                val detail = when {
                    old == null -> "Add"
                    new == null -> "Remove"
                    else -> (old.keys + new.keys).filter { it != "updatedAt" && old[it] != new[it] }.joinToString("\n") {
                        "${readable(it)}  ${value(old, it)} → ${value(new, it)}"
                    }.ifBlank { "Refresh timestamp only" }
                }
                add(field("projectId").ifBlank { "personal" } to "$label\n$detail")
            }
        }
    }

    fun validate(current: BackupData, today: String) {
        check(date == today && current == before) { "Records or date changed. Preview again." }
        check(entries().isNotEmpty()) { "No corrections needed." }
    }
}

// A separate private file per approval keeps the previous recovery point intact on failure.
// A file is eligible for recovery only if its matching audit event committed in Room.
internal class CorrectionStore(private val folder: File, private val cipher: CorrectionCipher? = null) {
    private val header = "FYNLO-C1".toByteArray()
    private val json = BackupIntegrity.exportJson
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun file(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        return File(folder, "$id.fynlo")
    }

    fun save(plan: CorrectionPlan) {
        check(folder.isDirectory || folder.mkdirs()) { "Cannot create backup folder." }
        val target = file(plan.id)
        val bytes = json.encodeToString(plan).toByteArray()
        val protected = if (cipher != null) header + cipher.seal(plan.id, bytes) else digest(bytes) + bytes
        check(target.createNewFile()) { "Preview already used. Preview again." }
        FileOutputStream(target).use {
            it.write(protected)
            it.fd.sync()
        }
        check(load(plan.id) == plan) { "Backup verification failed." }
    }

    fun load(id: String): CorrectionPlan {
        val bytes = file(id).readBytes()
        val payload = if (bytes.take(header.size) == header.toList()) {
            requireNotNull(cipher).open(id, bytes.copyOfRange(header.size, bytes.size))
        } else {
            bytes.copyOfRange(32, bytes.size).also {
                check(digest(it).contentEquals(bytes.copyOfRange(0, 32))) { "Backup verification failed." }
            }
        }
        return json.decodeFromString<CorrectionPlan>(payload.decodeToString()).also { check(it.id == id) }
    }
}

internal suspend fun approveCorrection(
    plan: CorrectionPlan, current: BackupData, today: String, store: CorrectionStore,
    commit: suspend () -> Unit,
) {
    plan.validate(current, today)
    store.save(plan)
    commit()
}
