package app.fynlo

import app.fynlo.logic.CurrencyFormatter
import app.fynlo.logic.InterestEngine
import app.fynlo.ui.components.waiverToApply
import app.fynlo.ui.components.settlementRounding
import org.junit.Assert.*
import org.junit.Test

class InterestEngineTest {

    @Test fun `daysBetween same date returns 0`() = assertEquals(0L, InterestEngine.daysBetween("2024-01-01", "2024-01-01"))
    @Test fun `daysBetween 1 year returns 365`() = assertEquals(365L, InterestEngine.daysBetween("2023-01-01", "2024-01-01"))
    @Test fun `daysBetween end before start returns 0`() = assertEquals(0L, InterestEngine.daysBetween("2024-06-01", "2024-01-01"))
    @Test fun `daysBetween invalid date returns 0`() = assertEquals(0L, InterestEngine.daysBetween("bad-date", "2024-01-01"))

    @Test fun `zero rate returns 0`() = assertEquals(0.0, InterestEngine.calcIntAccrued(10000.0, 0.0, "2023-01-01", "Simple Interest", asOf = "2024-01-01"), 0.0)
    @Test fun `zero amount returns 0`() = assertEquals(0.0, InterestEngine.calcIntAccrued(0.0, 12.0, "2023-01-01", "Simple Interest", asOf = "2024-01-01"), 0.0)
    @Test fun `empty loanDate returns 0`() = assertEquals(0.0, InterestEngine.calcIntAccrued(10000.0, 12.0, "", "Simple Interest", asOf = "2024-01-01"), 0.0)
    @Test fun `asOf same as loanDate counts one personal ledger interest day`() = assertEquals(10000.0 * 0.12 / 365.0, InterestEngine.calcIntAccrued(10000.0, 12.0, "2024-01-01", "Simple Interest", asOf = "2024-01-01"), 0.01)
    @Test fun `fully paid loan returns 0 interest`() {
        // For SI, totalPaid only reduces principal in Reducing Balance mode
        // Fully paid SI loan: interest calculated on original amount by design
        val r = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Reducing Balance", totalPaid = 10000.0, asOf = "2024-01-01")
        assertEquals("Fully paid RB loan should have 0 interest", 0.0, r, 0.0)
    }
    @Test fun `overpaid loan returns 0 interest`() {
        // Overpaid on Reducing Balance should be 0
        val r = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Reducing Balance", totalPaid = 15000.0, asOf = "2024-01-01")
        assertEquals("Overpaid RB loan should have 0 interest", 0.0, r, 0.0)
    }

    @Test fun `SI exact year counts final date`() {
        val expected = 10000.0 * 0.12 * (InterestEngine.daysBetweenInclusive("2023-01-01", "2024-01-01").toDouble() / 365.0)
        assertEquals(expected, InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Simple Interest", asOf = "2024-01-01"), 0.01)
    }
    @Test fun `SI 2 years 10 percent on 50000 equals 10000`() {
        val r = InterestEngine.calcIntAccrued(50000.0, 10.0, "2022-01-01", "Simple Interest", asOf = "2024-01-01")
        assertTrue("Expected ~10000 got $r", r in 9900.0..10100.0)
    }
    @Test fun `Reducing Balance partial payment reduces interest`() {
        // For RB, totalPaid reduces outstanding principal, so interest is lower
        val rbFull = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Reducing Balance", totalPaid = 0.0, asOf = "2024-01-01")
        val rbHalf = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Reducing Balance", totalPaid = 5000.0, asOf = "2024-01-01")
        assertTrue("RB with half paid should be less than full", rbHalf < rbFull)
    }
    @Test fun `SI 6 months is roughly half of annual`() {
        val annual = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Simple Interest", asOf = "2024-01-01")
        val half   = InterestEngine.calcIntAccrued(10000.0, 12.0, "2024-01-01", "Simple Interest", asOf = "2024-07-01")
        assertTrue("6m SI ($half) should be ~half of annual ($annual)", half in (annual * 0.45)..(annual * 0.55))
    }

    @Test fun `CI exact year counts final date`() {
        assertEquals(1203.68, InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Compound Interest", asOf = "2024-01-01"), 0.01)
    }
    @Test fun `CI 2 years 12 percent on 10000 equals 2544`() {
        val r = InterestEngine.calcIntAccrued(10000.0, 12.0, "2022-01-01", "Compound Interest", asOf = "2024-01-01")
        assertTrue("Expected 2530-2560 got $r", r in 2530.0..2560.0)
    }
    @Test fun `CI 3 years 10 percent on 50000 equals 16550`() {
        val r = InterestEngine.calcIntAccrued(50000.0, 10.0, "2021-01-01", "Compound Interest", asOf = "2024-01-01")
        assertTrue("Expected 16400-16700 got $r", r in 16400.0..16700.0)
    }
    @Test fun `CI always greater than SI beyond 1 year`() {
        val si = InterestEngine.calcIntAccrued(10000.0, 12.0, "2021-01-01", "Simple Interest", asOf = "2024-01-01")
        val ci = InterestEngine.calcIntAccrued(10000.0, 12.0, "2021-01-01", "Compound Interest", asOf = "2024-01-01")
        assertTrue("CI ($ci) must be > SI ($si)", ci > si)
    }
    @Test fun `CI equals SI at exactly 1 year`() {
        val si = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Simple Interest", asOf = "2024-01-01")
        val ci = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Compound Interest", asOf = "2024-01-01")
        assertEquals(si, ci, 1.0)
    }

    @Test fun `Reducing Balance interest is less than Simple Interest`() {
        val si = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Simple Interest", asOf = "2024-01-01")
        val rb = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Reducing Balance", asOf = "2024-01-01")
        assertTrue("Reducing ($rb) should be less than Simple ($si)", rb < si)
    }

    @Test fun `Reducing Balance returns positive interest`() {
        val rb = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Reducing Balance", asOf = "2024-01-01")
        assertTrue("Reducing balance interest should be > 0, got $rb", rb > 0.0)
    }

    @Test fun `overdue Simple Interest stays as simple interest`() {
        // Simple Interest type should NOT switch to compound even when overdue
        val overdueSI = InterestEngine.calcIntAccrued(10000.0, 12.0, "2022-01-01", "Simple Interest", dueDate = "2023-01-01", asOf = "2024-01-01")
        val plainSI   = InterestEngine.calcIntAccrued(10000.0, 12.0, "2022-01-01", "Simple Interest", asOf = "2024-01-01")
        assertEquals("Overdue SI should stay as SI", plainSI, overdueSI, 1.0)
    }

    @Test fun `Both type switches to compound when overdue`() {
        val both = InterestEngine.calcIntAccrued(10000.0, 12.0, "2022-01-01", "Both", dueDate = "2023-01-01", asOf = "2024-01-01")
        val ci   = InterestEngine.calcIntAccrued(10000.0, 12.0, "2022-01-01", "Compound Interest", asOf = "2024-01-01")
        assertEquals(ci, both, 1.0)
    }
    @Test fun `not yet overdue keeps simple interest`() {
        val withFutureDue = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Simple Interest", dueDate = "2030-01-01", asOf = "2024-01-01")
        val plainSI       = InterestEngine.calcIntAccrued(10000.0, 12.0, "2023-01-01", "Simple Interest", asOf = "2024-01-01")
        assertEquals(plainSI, withFutureDue, 0.0)
    }

    @Test fun `short-period small principal accrues non-zero interest`() {
        val accrued = InterestEngine.calcIntAccrued(
            500.0,
            18.0,
            "2026-07-01",
            "Simple Interest",
            asOf = "2026-07-03",
        )

        assertTrue("Expected fresh accrual for 3 personal-ledger days, got $accrued", accrued > 0.0)
        assertEquals(0.74, accrued, 0.01)
    }

    @Test fun `small non-zero interest is not displayed as zero`() {
        assertEquals("₹0.49", CurrencyFormatter.interest(0.493, "INR", java.util.Locale.forLanguageTag("en-IN")))
    }

    // v3.3.0 whole-rupee lending display and Amount prefill (half-up, consistent).
    @Test fun `whole rupee prefill rounds half up`() {
        assertEquals("99", CurrencyFormatter.wholeRupeesInput(98.63))
        assertEquals("99", CurrencyFormatter.wholeRupeesInput(98.5))
        assertEquals("98", CurrencyFormatter.wholeRupeesInput(98.49))
        assertEquals("10099", CurrencyFormatter.wholeRupeesInput(10098.63))
    }
    @Test fun `whole rupee suggestions match every paise for loans and debts`() {
        for (rupees in listOf(0, 59, 98, 12059, 20098)) {
            for (paise in 0..99) {
                val exact = (rupees * 100 + paise) / 100.0
                val expected = rupees + if (paise >= 50) 1 else 0
                assertEquals(expected.toString(), CurrencyFormatter.wholeRupeesInput(exact))
            }
        }
    }

    @Test fun `rounded settlements show the signed adjustment and exact payments show none`() {
        val locale = java.util.Locale.forLanguageTag("en-IN")
        for ((principal, interest, label) in listOf(
            Triple(2000000L, 9863L, "+₹0.37"),
            Triple(1200000L, 5917L, "−₹0.17"),
            Triple(1200000L, 5900L, "")
        )) {
            val exact = InterestEngine.paiseToRupees(principal + interest)
            val paid = CurrencyFormatter.wholeRupeesInput(exact).toLong() * 100L
            val split = InterestEngine.allocatePaymentPaise(principal, interest, paid)
            assertTrue(split.closesLoan)
            assertEquals(paid, split.towardInterest + split.towardPrincipal + split.penaltyPaise + split.roundingPaise)
            assertEquals(label, settlementRounding(split.roundingPaise, "INR", locale))
        }
    }

    @Test fun `waiver review and save cannot exceed exact unpaid interest`() {
        assertEquals(98.63, waiverToApply(99.0, 98.63)!!, 0.0)
        assertEquals(59.0, waiverToApply(59.0, 59.17)!!, 0.0)
        assertEquals(0.01, waiverToApply(0.01, 0.49)!!, 0.0)
        assertNull(waiverToApply(99.01, 98.63))
        assertNull(waiverToApply(98.64, 98.63))
        assertNull(waiverToApply(1.0, 0.0))
        assertNull(waiverToApply(0.0, 1.0))
    }

    @Test fun `whole rupee display matches prefill`() {
        val inLocale = java.util.Locale.forLanguageTag("en-IN")
        assertEquals("₹99", CurrencyFormatter.detail(98.5, "INR", inLocale))
        assertEquals("₹10,099", CurrencyFormatter.detail(10098.63, "INR", inLocale))
    }
    @Test fun `edit prefill keeps exact stored values`() {
        assertEquals("13.5", CurrencyFormatter.plainInput(13.5))
        assertEquals("10000", CurrencyFormatter.plainInput(10000.0))
        assertEquals("10000.5", CurrencyFormatter.plainInput(10000.5))
        assertEquals("", CurrencyFormatter.plainInput(0.0))
    }

    @Test fun `outstanding principal plus interest minus paid`() = assertEquals(6200.0, InterestEngine.calcOutstanding(10000.0, 1200.0, 5000.0), 0.0)
    @Test fun `outstanding never below 0`() = assertEquals(0.0, InterestEngine.calcOutstanding(10000.0, 500.0, 20000.0), 0.0)
    @Test fun `outstanding fully paid is 0`() = assertEquals(0.0, InterestEngine.calcOutstanding(10000.0, 1200.0, 11200.0), 0.0)
    @Test fun `outstanding no payments equals principal plus interest`() = assertEquals(11200.0, InterestEngine.calcOutstanding(10000.0, 1200.0, 0.0), 0.0)
}
