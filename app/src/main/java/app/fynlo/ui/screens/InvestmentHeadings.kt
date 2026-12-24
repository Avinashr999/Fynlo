package app.fynlo.ui.screens

import app.fynlo.data.archived
import app.fynlo.data.groupId
import app.fynlo.data.model.Investment

internal class InvestmentHeading(val key: String, val entries: List<Investment>) {
    val name = entries.first().name.trim()
    val value = entries.sumOf { it.currentVal.toBigDecimal() }.toDouble()
    private val holdings = entries.distinctBy { it.groupId }.size
    val details = when {
        holdings == 1 -> "${entries.size} funding lines"
        holdings == entries.size -> "$holdings investments"
        else -> "$holdings investments · ${entries.size} funding lines"
    }
}

// Group for display only. Preserve saved split funding, even if one line was renamed.
internal fun investmentHeadings(rows: List<Investment>): List<InvestmentHeading> {
    val headings = linkedMapOf<String, MutableList<Investment>>()
    rows.groupBy { it.projectId to it.archived }.forEach { (scope, entries) ->
        val prefix = "${scope.first.length}:${scope.first}:${scope.second}:"
        entries.groupBy { it.groupId }.forEach { (id, holding) ->
            val name = holding.first().name.trim().lowercase()
            val key = prefix + if (name.isEmpty()) "id:$id" else "name:$name"
            headings.getOrPut(key) { mutableListOf() }.addAll(holding)
        }
    }
    return headings.map { (key, entries) -> InvestmentHeading(key, entries) }
}
