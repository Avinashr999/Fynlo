package app.fynlo.logic

import app.fynlo.data.SyncStatus
import app.fynlo.data.model.Transaction
import org.junit.Assert.*
import org.junit.Test

class DuplicateReviewTest {
    private val blank = Transaction("a", "2026-12-01", "Expense", 4695.0, fromAcct = "Cash",
        category = "Shopping", fromAcctId = "cash", createdAt = 100)
    private val sandals = blank.copy(id = "b", desc = "Sandals", notes = "One pair", createdAt = 200)
    private val review = DuplicateReview(listOf(blank))

    @Test fun shoppingWithDifferentNotesAppearsOnEntryEditAndBookCheck() {
        val draft = sandals.copy(fromAcctId = "")
        assertEquals(blank, review.matches(draft).single().original)
        val edited = DuplicateReview(listOf(blank, sandals.copy(amount = 10.0)))
        assertEquals(blank, edited.matches(sandals).single().original)
        val rows = listOf(sandals, blank)
        fun report(keys: Set<String>) = LedgerAccountability.inspect(emptyList(), rows, emptyList(),
            emptyList(), emptyList(), emptyList(), emptyList(), SyncStatus.Initialising, separate = keys)
        val pair = report(emptySet()).duplicates.single().pair
        assertEquals(blank, pair.original)
        assertEquals(sandals, pair.candidate)
        assertEquals(0, report(setOf(pair.key)).duplicateCount)
        assertEquals(listOf(sandals, blank), rows)
    }

    @Test fun honoringOnePairNeverSuppressesAThirdPurchase() {
        val key = review.matches(sandals).single().key
        val third = sandals.copy(id = "c")
        assertEquals(2, DuplicateReview.scan(listOf(blank, sandals, third), setOf(key)).size)
        assertEquals(key, DuplicatePair(sandals, blank).key)
        assertNotEquals(key, DuplicatePair(blank, sandals.copy(desc = "New details")).key)
    }

    @Test fun excludesSelfDifferentAccountDifferentDayProjectDirectionAndOnePaisa() {
        for (other in listOf(blank, sandals.copy(fromAcctId = "bank"),
            sandals.copy(projectId = "parents"), sandals.copy(date = "2026-12-02"),
            sandals.copy(amount = 4695.01), sandals.copy(type = "Income", toAcct = "Cash"),
            sandals.copy(tags = "journal_only"), sandals.copy(type = "Info"))) {
            assertTrue(review.matches(other).isEmpty())
        }
        assertEquals(1, review.matches(sandals.copy(fromAcct = "Renamed")).size)
        assertEquals(1, review.matches(sandals.copy(fromAcctId = "", fromAcct = " cash ")).size)
    }

    @Test fun transfersRequireBothAccounts() {
        val first = blank.copy(type = "Transfer", toAcct = "Bank")
        val index = DuplicateReview(listOf(first))
        assertTrue(index.matches(first.copy(id = "b", toAcct = "Savings")).isEmpty())
        assertEquals(1, index.matches(first.copy(id = "b")).size)
    }

    @Test fun csvChecksEntireFileAndPreviousRowsUsingTheSameRule() {
        val rows = listOf(listOf("Date", "Details", "Amount"),
            listOf(blank.date, "A", "-10"), listOf(blank.date, "B", "-20"),
            listOf(blank.date, "C", "-30"), listOf(blank.date, "Sandals", "-4695"),
            listOf(blank.date, "Different narration", "-10"))
        val results = BankStatementImport.mapRows(rows, BankStatementImport.ColumnMap(0,1,2),
            "Cash", listOf(blank)).filterIsInstance<BankStatementImport.RowResult.Ok>()
        assertEquals(listOf(false, false, false, true, true), results.map { it.isDuplicate })
        assertEquals(blank, results[3].matches.single().original)
        assertEquals(results.first().transaction, results.last().matches.single().original)
    }
}
