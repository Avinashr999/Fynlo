package app.fynlo.ui.screens

import app.fynlo.data.model.Investment
import org.junit.Assert.*
import org.junit.Test

class InvestmentHeadingsTest {
    private fun row(id: String, name: String, value: Double = 100.0) =
        Investment(id, name, "Business", invested = value, currentVal = value, date = "2026-01-01")

    @Test fun sameNameShowsEveryOriginalInvestmentExactlyOnce() {
        val rows = listOf(row("1", "BBS"), row("2", "BBS Line"), row("3", " bbs "), row("4", "Bbs"))
        val groups = investmentHeadings(rows)
        assertEquals(2, groups.size)
        assertEquals(listOf(rows[0], rows[2], rows[3]), groups.first().entries)
        assertEquals("3 investments", groups.first().details)
        assertEquals(300.0, groups.first().value, 0.0)
        assertEquals(rows.sumOf { it.currentVal }, groups.sumOf { it.value }, 0.0)
        assertSame(rows[1], groups.last().entries.single())
    }

    @Test fun splitFundingIsOneHoldingAndCanShareAHeadingWithANewInvestment() {
        val a = row("1", "CLX", 202356.17).copy(subtype = "fynlo:group:one")
        val b = row("2", "CLX", 484958.91).copy(subtype = a.subtype)
        val heading = investmentHeadings(listOf(a,b)).single()
        assertEquals(687315.08, heading.value, 0.0)
        assertEquals("2 funding lines", heading.details)
        val combined = investmentHeadings(listOf(a,row("3","clx"),b)).single()
        assertEquals("2 investments · 3 funding lines", combined.details)
        assertEquals(687415.08, combined.value, 0.0)
        assertEquals(heading.key, combined.key)
    }

    @Test fun separateLedgersArchivedAndUnnamedRecordsStaySeparate() {
        val a = row("1","BBS")
        val groups = investmentHeadings(listOf(a, a.copy(id="2", projectId="parents"),
            a.copy(id="3", subtype="fynlo:archived:", currentVal=0.0), row("4",""), row("5"," ")))
        assertEquals(5, groups.map { it.key }.distinct().size)
    }
}
