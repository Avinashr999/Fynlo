package app.fynlo.data

import kotlinx.serialization.json.*

internal data class CorrectionRow(val collection: String, val id: String,
    val before: JsonObject?, val after: JsonObject?) {
    fun accepts(remote: JsonObject?): Boolean {
        if (remote == null) return before == null || after == null
        fun matches(expected: JsonObject?): Boolean = expected != null && expected.all { (key, value) ->
            val actual = remote[key]
            when {
                actual == value -> true
                actual == null -> value.toString() in setOf("\"\"", "0", "0.0", "false") ||
                    (key == "projectId" && value == JsonPrimitive("personal")) || key == "id"
                actual is JsonPrimitive && value is JsonPrimitive && !actual.isString && !value.isString ->
                    actual.doubleOrNull != null && actual.doubleOrNull == value.doubleOrNull
                else -> false
            }
        }
        return matches(before) || matches(after)
    }
}

internal fun CorrectionPlan.cloudRows(): List<CorrectionRow> = buildList {
    val json = BackupIntegrity.exportJson
    val a = json.encodeToJsonElement(before).jsonObject
    val b = json.encodeToJsonElement(after).jsonObject
    for (name in listOf("accounts", "transactions", "borrowers", "debts", "investments", "payments", "debtPayments", "auditEvents")) {
        fun rows(root: JsonObject) = root.getValue(name).jsonArray.map { it.jsonObject }
        val collection = when (name) {
            "debtPayments" -> "debt_payments"
            "auditEvents" -> "audit_events"
            else -> name
        }
        for ((old, new) in changes(rows(a), rows(b)) { it.getValue("id").jsonPrimitive.content }) {
            check(name != "auditEvents" || old == null)
            add(CorrectionRow(collection, (new ?: old!!).getValue("id").jsonPrimitive.content, old, new))
        }
    }
}

// A committed receipt is authoritative even if a later edit superseded the correction.
// Without one, validate the complete group before issuing the first write.
internal fun List<CorrectionRow>.pendingWrites(id: String, receipt: JsonObject?,
    read: (CorrectionRow) -> JsonObject?): List<CorrectionRow> {
    check(any { it.collection == "audit_events" && it.id == id })
    if (receipt?.get("correctionCommit") == JsonPrimitive(id)) {
        check(receipt["entityId"] == JsonPrimitive(id) && receipt["entityType"] == JsonPrimitive("correction"))
        return emptyList()
    }
    for (row in this) {
        check(row.accepts(read(row))) { "Competing edit in ${row.collection}. Review before retrying." }
    }
    return this
}
