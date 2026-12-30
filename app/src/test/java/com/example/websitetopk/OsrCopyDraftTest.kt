package com.example.websitetopk

import org.junit.Assert.*
import org.junit.Test

class OsrCopyDraftTest {
    private val today="2026-12-30"
    @Test fun orderUsesWebsiteAllowlistAndFreshIdentity() {
        val source=mapOf("id" to "old-id","order_number" to "OLD","imei_number" to "OLD-IMEI","platform" to "Amazon","model_number" to "Model A","mobile_number" to "0123456789","purchase" to "1200.00","sell" to "1500.00","tpc" to "₹ 10,000.00","payment_mode" to "Card 1234","spent" to "25","to_supply" to "Vendor A","cash_received" to "100","memo" to "Example","order_date" to "2020-01-01","order_delivered" to "2020-01-03","is_delivered" to "1","stock_out_as_date" to "2020-01-02","cash_in_as_date" to "2020-01-03","screenshots" to "OLD-SCREENSHOT","pdfs" to "OLD-PDF","profit_loss" to "999")
        val draft=OsrCopyDraft.build("orders",today){source[it].orEmpty()}
        assertEquals(mapOf("platform" to "Amazon","model_number" to "Model A","mobile_number" to "0123456789","purchase" to "1200.00","sell" to "1500.00","tpc" to "10000.00","payment_mode" to "Card 1234","spent" to "25","to_supply" to "Vendor A","cash_received" to "100","memo" to "Example","order_number" to "","imei_number" to "","order_date" to today,"order_delivered" to "","is_delivered" to "0"),draft)
    }
    @Test fun orderPlaceholderAndInvalidAmountsAreReset() {
        val source=mapOf("model_number" to "N/A","mobile_number" to "N/A","to_supply" to "Nil","memo" to "No memo","tpc" to "-","sell" to "NaN","purchase" to "","cash_received" to "Infinity")
        val draft=OsrCopyDraft.build("orders",today){source[it].orEmpty()}
        for(key in listOf("model_number","mobile_number","to_supply","memo","tpc")) assertEquals("",draft[key])
        for(key in listOf("sell","purchase","cash_received","spent")) assertEquals("0",draft[key])
    }
    @Test fun giftCopiesWebsiteFieldsNotVoucherOrStatus() {
        val source=mapOf("id" to "old-id","brand" to "Demo","balance" to "500","remaining_balance" to "250","gc_platform" to "Website","gc_percent" to "5","mobile_number" to "0123456789","gc_payment_mode" to "Demo Bank · Credit Card 1234","spent" to "475","display_spent" to "900","highlight_match" to "true","voucher_number" to "OLD-VOUCHER","voucher_pin" to "OLD-PIN","expiry_date" to "2027-01-01","redeem_status" to "Redeemed","created_date" to "2020-01-01")
        val draft=OsrCopyDraft.build("gift_cards",today){source[it].orEmpty()}
        assertEquals(mapOf("brand" to "Demo","balance" to "500","remaining_balance" to "250","gc_platform" to "Website","gc_percent" to "5","mobile_number" to "0123456789","gc_payment_mode" to "Demo Bank · Credit Card 1234","spent" to "475","highlight_match" to "1","voucher_number" to "","voucher_pin" to "","expiry_date" to ""),draft)
    }
    @Test fun giftPaymentLegacyMaskedOnCopyAndSafeLabelPreserved() {
        val raw="Example 1111 2222 3333 4444"
        val draft=OsrCopyDraft.build("gift_cards",today){if(it=="gc_payment_mode")raw else ""}
        assertEquals("Example •••• 4444",draft["gc_payment_mode"])
        assertFalse(OsrPaymentChoices.unsafeCustom(draft.getValue("gc_payment_mode")))
        val choice=OsrPaymentChoices.gifts(emptyList(),emptyList(),draft.getValue("gc_payment_mode"),copying=true)
        assertTrue(choice.items[choice.selectedIndex].label.startsWith("Copied payment"))
        assertEquals("Example •••• 4444",choice.payload(choice.selectedIndex,""))
        val safe="Legacy Wallet 1234"
        val safeDraft=OsrCopyDraft.build("gift_cards",today){if(it=="gc_payment_mode")safe else ""}
        assertEquals(safe,safeDraft["gc_payment_mode"])
    }
    @Test fun copyUnsupportedSectionAndMissingGiftData() {
        assertTrue(OsrCopyDraft.build("cash_deposits",today){error("must not read")}.isEmpty())
        val gift=OsrCopyDraft.build("gift_cards",today){""}
        assertEquals("",gift["highlight_match"]);assertEquals("0",gift["balance"]);assertEquals("0",gift["remaining_balance"])
        assertEquals("",gift["gc_payment_mode"]);assertEquals("",gift["expiry_date"])
    }
}
