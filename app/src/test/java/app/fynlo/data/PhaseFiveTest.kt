package app.fynlo.data

import app.fynlo.data.model.*
import app.fynlo.logic.*
import app.fynlo.ui.screens.settings.changedFields
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PhaseFiveTest {
    private val day = "2026-12-23"
    private val purchase = Transaction("a", "2026-07-08", "Expense", 4695.0, fromAcct = "Cash",
        category = "Shopping", desc = "Sandals", createdAt = 123456789L)
    private val before = BackupData(accounts = listOf(Account("cash", "Cash", "Cash", 610.01)),
        transactions = listOf(purchase, purchase.copy(id = "b")))
    private val after = before.copy(accounts = listOf(before.accounts.single().copy(balance = 5305.01)),
        transactions = listOf(purchase), auditEvents = listOf(AuditEvent("fix", 10, "APPLY", "correction", "fix", "Duplicate")))
    private val plan = CorrectionPlan("fix", "Duplicate", day, before, after)

    @Test fun lateDuplicateRetainsPurchaseAndBothTotals() {
        val history = plan.periodHistory(20)
        val period = history.single { it.entityType == "period_review" }
        assertTrue(period.title.startsWith("2026-07"))
        assertTrue(period.beforeValue.endsWith("Expense 9390.00"))
        assertTrue(period.afterValue.endsWith("Expense 4695.00"))
        assertTrue(history.last().beforeValue.contains("Entered"))
        assertEquals(20L, history.last().timestamp)
        assertEquals(0.0, after.totals("personal", day).totalIncome, 0.0)
        assertEquals(purchase, after.transactions.single())
    }

    @Test fun closedMonthProtectsBothSidesAndRespectsOwner() {
        val lock = MonthlyClose("personal:2026-07", month = "2026-07")
        val locked = before.copy(monthlyCloses = listOf(lock))
        assertThrows(FinanceRepository.ClosedPeriodException::class.java) { plan.copy(before = locked).periodHistory(20) }
        val moved = after.copy(transactions = listOf(purchase.copy(date = day)), monthlyCloses = listOf(lock))
        assertThrows(FinanceRepository.ClosedPeriodException::class.java) { plan.copy(before = moved).periodHistory(20) }
        plan.copy(before = before.copy(monthlyCloses = listOf(lock.copy(projectId = "parents")))).periodHistory(20)
    }

    @Test fun interruptedGroupThenLostReplyAndRestartOnlyReverseOnce() {
        val store = CorrectionStore(kotlin.io.path.createTempDirectory().toFile())
        store.save(plan)
        val rows = plan.cloudRows()
        val server = rows.associate { (it.collection to it.id) to it.before }.toMutableMap()
        server["transactions" to "b"] = null
        repeat(2) {
            val restored = store.load("fix")
            val pending = restored.cloudRows().pendingWrites("fix", server["audit_events" to "fix"]) {
                server[it.collection to it.id]
            }
            assertEquals(if (it == 0) 3 else 0, pending.size)
            pending.forEach { row ->
                server[row.collection to row.id] = if (row.id == "fix")
                    JsonObject(row.after!! + ("correctionCommit" to JsonPrimitive("fix"))) else row.after
            }
            assertNull(server["transactions" to "b"])
            assertEquals(5305.01, server["accounts" to "cash"]!!.getValue("balance").jsonPrimitive.double, 0.0)
        }
    }

    @Test fun competingEditRejectsEntireGroup() {
        val rows = plan.cloudRows()
        assertThrows(IllegalStateException::class.java) {
            rows.pendingWrites("fix", null) {
                if (it.collection == "accounts") JsonObject(it.before!! + ("balance" to JsonPrimitive(999))) else it.before
            }
        }
        assertEquals("Balance · 1 → 2", changedFields("""{"balance":1}""", """{"balance":2}"""))
    }

    @Test fun fundingDatesAreEvidenceOnly() {
        for (name in listOf("BBS", "KKD")) {
            val debt = Debt("d", name, amount = 200000.0, date = day, rate = 0.0)
            val inv = Investment("i", name, "Business", invested = debt.amount, currentVal = debt.amount,
                date = "2025-09-10", fundingSource = name, sourceType = "existing_debt", linkedDebtId = debt.id)
            val report = LedgerAccountability.inspect(emptyList(), emptyList(), emptyList(), listOf(debt),
                listOf(inv), emptyList(), emptyList(), SyncStatus.Synced)
            val issue = report.issues.single { it.title == "Funding recorded after investment" }
            assertEquals(ReviewImpact.EVIDENCE, issue.impact())
            assertNotEquals(issue.reviewKey(), issue.copy(detail = "changed").reviewKey())
            assertEquals("2025-09-10", inv.date)
        }
    }

    @Test fun splitFundingRetainedProfitFamilyAndExternalSettlementSurviveReplay() {
        val debt = Debt("d", "Lender", amount = 500000.0, date = day, rate = 0.0)
        val site = Investment("i", "Site", "Business", invested = 500000.0, currentVal = 500000.0,
            date = day, linkedDebtId = debt.id, sourceType = "existing_debt")
        val personal = site.copy(id = "cash-part", invested = 400000.0, currentVal = 400000.0,
            sourceType = "account", linkedDebtId = "")
        val profits = listOf(300000.0, 500000.0).map {
            Investment("clx$it", "CLX", "Business", invested = it, withdrawn = it, currentVal = it, date = day)
        }
        val ledger = after.copy(investments = profits + site + personal,
            debts = listOf(debt, debt.copy(id = "external", status = "Cleared", paid = debt.amount, paidPrincipal = debt.amount)),
            debtPayments = listOf(DebtPayment("paid", "external", debt.name, day, "Principal Only",
                debt.amount, principal = debt.amount, mode = "Outside")),
            accounts = after.accounts + Account("p", "Cash", "Cash", 50000.0, projectId = "parents"))
        repeat(2) {
            val restored = BackupIntegrity.exportJson.decodeFromString<BackupData>(
                BackupIntegrity.exportJson.encodeToString(BackupData.serializer(), ledger))
            assertEquals(ledger, restored)
            val totals = restored.totals("personal", day)
            assertEquals(1205305.01, totals.netWorth, 0.001)
            assertEquals(50000.0, restored.totals("parents", day).netWorth, 0.001)
            assertEquals(4695.0, totals.totalExpenses, 0.001)
        }
    }

    @Test fun rolloverUsesLoanIdAndPreservesOnePaisa() {
        val loan = Borrower("one", "Same", amount = 100.0, rate = 0.0, date = day)
        val p = Payment("p", loan.id, loan.name, day, "Interest Only", 0.01)
        repeat(2) {
            val result = LoanCollections.calculate(loan,
                listOf(p, p.copy(id = "old", date = "2026-01-01"), p.copy(id = "other", loanId = "two")), day)
            assertEquals(LoanCollections(0.02, 0.01), result)
        }
    }
}
