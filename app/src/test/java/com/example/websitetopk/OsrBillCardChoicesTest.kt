package com.example.websitetopk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OsrBillCardChoicesTest {
    private val first=OsrBillCardChoices.Card("101","Example Bank","Same Holder","Cashback Card","1234")
    private val second=OsrBillCardChoices.Card("202","Example Bank","Same Holder","Cashback Card","5678")

    @Test fun addSelectionUsesOriginalIdsForSameBankAndHolder(){
        val choices=OsrBillCardChoices.build(listOf(first,second),"")
        assertEquals(0,choices.selectedIndex)
        assertEquals("Select Credit Card",choices.items[0].label)
        assertTrue(choices.items[1].label.startsWith("•••• 1234 · Example Bank"))
        assertTrue(choices.items[2].label.startsWith("•••• 5678 · Example Bank"))
        assertEquals("101",choices.idAt(1))
        assertEquals("202",choices.idAt(2))
        assertEquals("",choices.idAt(-1))
        assertEquals("",choices.idAt(choices.items.size))
        val empty=OsrBillCardChoices.build(emptyList(),"")
        assertEquals(1,empty.items.size)
        assertEquals("",empty.idAt(empty.selectedIndex))
    }

    @Test fun editPreselectsSavedIdNotBankNameOrCardDigits(){
        val choices=OsrBillCardChoices.build(listOf(first,second),"202")
        assertEquals(2,choices.selectedIndex)
        assertEquals("202",choices.idAt(choices.selectedIndex))
        assertTrue(choices.items[choices.selectedIndex].label.contains("•••• 5678"))
        // Both labels can match and selection still remains distinct by ID.
        val duplicateNumber=second.copy(number="1234")
        val both=OsrBillCardChoices.build(listOf(first,duplicateNumber),"202")
        assertEquals(2,both.selectedIndex)
        assertEquals("202",both.idAt(both.selectedIndex))
    }

    @Test fun missingOrMalformedSuffixIsNotInferredFromRecordId(){
        val card=first.copy(id="9999",number="not a card")
        val selected=OsrBillCardChoices.build(listOf(card),"9999")
        assertTrue(selected.items[1].label.contains("Card number unavailable"))
        assertFalse(selected.items[1].label.contains("9999"))
        assertEquals("9999",selected.idAt(selected.selectedIndex))
    }

    @Test fun missingHistoricalCardKeepsExactSavedId(){
        val choices=OsrBillCardChoices.build(listOf(first),"old-404")
        assertEquals(2,choices.selectedIndex)
        assertEquals("old-404",choices.idAt(2))
        assertEquals("Existing selection · card unavailable",choices.items[2].label)
        assertFalse(choices.items[2].label.contains("old-404"))
    }

    @Test fun fullPanAndLegacyMaskedValuesNeverAppearUnmasked(){
        val pan="1234567890123456"
        val label=OsrBillCardChoices.label(first.copy(number=pan,holder="Owner 1234-5678-9012-3456"))
        assertTrue(label.startsWith("•••• 3456"))
        assertFalse(label.contains(pan))
        assertFalse(label.contains("1234-5678-9012-3456"))
        assertTrue(OsrBillCardChoices.label(first.copy(number="**** 3456")).contains("•••• 3456"))
    }
}
