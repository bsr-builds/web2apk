package com.example.websitetopk

import org.junit.Assert.*
import org.junit.Test

class OsrPaymentChoicesTest {
    private val b1=OsrPaymentChoices.Account("11","Example Bank","Same Holder","1234")
    private val b2=OsrPaymentChoices.Account("22","Example Bank","Same Holder","5678")
    private val c1=OsrPaymentChoices.Card("Example Bank","Same Holder","Cashback Card","1234","Credit Card")
    private val c2=OsrPaymentChoices.Card("Example Bank","Same Holder","Debit Card","1234","Debit Card")

    @Test fun bankPickerAddAndEditKeepExactIdsForSameBankAndHolder(){
        val add=OsrPaymentChoices.banks(listOf(b1,b2),"")
        assertEquals(0,add.selectedIndex)
        assertEquals("",add.idAt(0))
        assertTrue(add.items[1].label.startsWith("•••• 1234 · Example Bank"))
        assertTrue(add.items[2].label.startsWith("•••• 5678 · Example Bank"))
        assertEquals("11",add.idAt(1))
        assertEquals("22",add.idAt(2))
        val edit=OsrPaymentChoices.banks(listOf(b1,b2.copy(lastFour="1234")),"22")
        assertEquals(2,edit.selectedIndex)
        assertEquals("22",edit.idAt(edit.selectedIndex))
    }

    @Test fun missingBankSuffixDoesNotInferFromIdAndKeepsMissingHistory(){
        val missing=b1.copy(id="9999",lastFour="invalid")
        val existing=OsrPaymentChoices.banks(listOf(missing),"old-404")
        assertEquals("9999",existing.idAt(1))
        assertTrue(existing.items[1].label.contains("Account number unavailable"))
        assertFalse(existing.items[1].label.contains("9999"))
        assertEquals("old-404",existing.idAt(existing.selectedIndex))
        assertFalse(existing.items[existing.selectedIndex].label.contains("old-404"))
        assertEquals("",existing.idAt(999))
    }

    @Test fun giftListsDistinctBankDebitAndCreditChoicesWithSameSuffix(){
        val gift=OsrPaymentChoices.gifts(listOf(b1),listOf(c1,c2),"")
        val known=gift.items.filter{it.kind==OsrPaymentChoices.GiftKind.KNOWN}
        assertEquals(3,known.size)
        assertEquals(3,known.map{it.value}.distinct().size)
        assertTrue(known.all{it.label.startsWith("•••• 1234")&&it.value.contains("1234")})
        assertTrue(known.any{it.value.contains("Bank Account")})
        assertTrue(known.any{it.value.contains("Credit Card")})
        assertTrue(known.any{it.value.contains("Debit Card")})
    }

    @Test fun giftSavedValueRetainedEvenWithMatchingOrAmbiguousSuffix(){
        val saved="Old HDFC 1234 UPI"
        val gift=OsrPaymentChoices.gifts(listOf(b1),listOf(c1,c2),saved)
        assertEquals(1,gift.selectedIndex)
        assertEquals(OsrPaymentChoices.GiftKind.SAVED,gift.items[gift.selectedIndex].kind)
        assertEquals(saved,gift.payload(gift.selectedIndex,"ignored"))
        // A new choice is only submitted after the user explicitly selects it.
        val newIndex=gift.items.indexOfFirst{it.kind==OsrPaymentChoices.GiftKind.KNOWN}
        assertNotEquals(saved,gift.payload(newIndex,""))
    }

    @Test fun legacyNumberMaskedInLabelButOriginalPayloadPreserved(){
        val saved="Legacy account 0011-2222-3333-4444"
        val gift=OsrPaymentChoices.gifts(listOf(b1),listOf(c1),saved)
        assertTrue(gift.items[gift.selectedIndex].label.contains("•••• 4444"))
        assertFalse(gift.items[gift.selectedIndex].label.contains("0011-2222-3333-4444"))
        assertEquals(saved,gift.payload(gift.selectedIndex,""))
    }

    @Test fun giftCustomAllowsMeaningfulTextOrBlankAndRejectsFullNumbers(){
        val gift=OsrPaymentChoices.gifts(emptyList(),emptyList(),"")
        val custom=gift.items.indexOfFirst{it.kind==OsrPaymentChoices.GiftKind.CUSTOM}
        assertEquals("",gift.payload(0,"unused"))
        assertTrue(gift.isCustom(custom))
        assertEquals("UPI / Wallet",gift.payload(custom," UPI / Wallet "))
        assertEquals("Bank 1234",gift.payload(custom,"Bank 1234"))
        assertEquals("",gift.payload(custom,""))
        assertNull(gift.payload(custom,"1234567890123456"))
        assertNull(gift.payload(custom,"Bank 1234 5678 9012"))
        assertNull(gift.payload(custom,"Bank (1234)/(5678)"))
    }

    @Test fun missingOrInvalidGiftSuffixIsNotShownAsKnownChoice(){
        val gift=OsrPaymentChoices.gifts(listOf(b1.copy(lastFour=""),b2.copy(lastFour="123456")),listOf(c1.copy(lastFour="not-a-card")),"legacy")
        assertFalse(gift.items.any{it.kind==OsrPaymentChoices.GiftKind.KNOWN})
        assertEquals("legacy",gift.payload(gift.selectedIndex,""))
    }

    @Test fun duplicateLiteralGiftChoicesDoNotGuessAnIdentity(){
        val gift=OsrPaymentChoices.gifts(listOf(b1,b1.copy(id="22")),listOf(c1,c1),"")
        assertEquals(2,gift.items.count{it.kind==OsrPaymentChoices.GiftKind.KNOWN})
        assertEquals("",gift.payload(gift.selectedIndex,""))
    }
}
