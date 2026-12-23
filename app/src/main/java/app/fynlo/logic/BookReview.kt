package app.fynlo.logic

internal enum class ReviewImpact(val label: String, val action: String) {
    CASH("Potential cash impact", "Compare the amount and both accounts with the statement."),
    EVIDENCE("Missing evidence", "Check the original receipt and funding source before linking."),
    REPORT("Report only", "Check the reporting period and classification.")
}

internal fun LedgerIssue.impact() = when {
    severity == LedgerIssueSeverity.CRITICAL || title.contains("duplicate", true) ||
        title.contains("amount", true) || title.contains("balance", true) ||
        title.contains("value", true) -> ReviewImpact.CASH
    title.contains("missing", true) || title.contains("link", true) -> ReviewImpact.EVIDENCE
    title.contains("start date", true) || title.contains("source name changed", true) -> ReviewImpact.REPORT
    else -> ReviewImpact.EVIDENCE
}

internal fun LedgerIssue.reviewKey() = java.util.UUID.nameUUIDFromBytes(
    listOf(recordType, recordId, title, detail).joinToString("\u0000").toByteArray()
).toString()
