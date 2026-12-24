package app.fynlo.ui.screens

import app.fynlo.data.model.Account
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountPickerTest {
    private val bank = Account("private-id","Everyday","Bank",125.0)

    @Test fun uniqueNameStandsAlone() {
        assertEquals("Everyday", bank.pickerName(listOf(bank)))
    }

    @Test fun sameNameUsesTypeThenStableOrdinal() {
        val cash = bank.copy(id="cash-id",type="Cash")
        val other = bank.copy(id="another-id",createdAt=10)
        val rows = listOf(bank,cash,other)
        assertEquals("Everyday · Cash", cash.pickerName(rows))
        assertEquals("Everyday · Bank 1", bank.pickerName(rows.reversed()))
        assertEquals("Everyday · Bank 2", other.pickerName(rows))
    }
}
