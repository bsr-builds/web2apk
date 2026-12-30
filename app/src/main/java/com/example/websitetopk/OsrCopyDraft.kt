package com.example.websitetopk

/** Website copy buttons open a fresh Add form. Only allowlisted fields enter the draft. */
internal object OsrCopyDraft {
    private fun text(v:String)=v.trim()
    private fun money(v:String):String {
        val cleaned=v.trim().replace("₹","").replace(",","").trim()
        return cleaned.takeIf{it.toDoubleOrNull()?.isFinite()==true}?:"0"
    }
    fun build(section:String,today:String,read:(String)->String):Map<String,String> {
        fun field(name:String)=text(read(name))
        fun amount(name:String)=money(read(name))
        return when(section){
            "orders"->linkedMapOf(
                "platform" to field("platform"),
                "model_number" to field("model_number").takeUnless{it=="N/A"}.orEmpty(),
                "mobile_number" to field("mobile_number").takeUnless{it=="N/A"}.orEmpty(),
                "purchase" to amount("purchase"),
                "sell" to amount("sell"),
                "tpc" to field("tpc").takeUnless{it=="-"}.orEmpty().replace(Regex("[₹,\\s]"),""),
                "payment_mode" to field("payment_mode"),
                "spent" to amount("spent"),
                "to_supply" to field("to_supply").takeUnless{it=="N/A"||it.equals("nil",true)}.orEmpty(),
                "cash_received" to amount("cash_received"),
                "memo" to field("memo").takeUnless{it=="No memo"}.orEmpty(),
                "order_number" to "",
                "imei_number" to "",
                "order_date" to today,
                "order_delivered" to "",
                "is_delivered" to "0"
            )
            "gift_cards"->linkedMapOf(
                "brand" to field("brand"),
                "balance" to amount("balance"),
                "remaining_balance" to amount("remaining_balance"),
                "gc_platform" to field("gc_platform"),
                "gc_percent" to field("gc_percent"),
                "mobile_number" to field("mobile_number"),
                "gc_payment_mode" to OsrPaymentChoices.copyGiftPayment(read("gc_payment_mode")),
                "spent" to amount("spent"),
                "highlight_match" to if(field("highlight_match").equals("true",true)||field("highlight_match") in setOf("1","1.0"))"1" else "",
                "voucher_number" to "",
                "voucher_pin" to "",
                "expiry_date" to ""
            )
            else->emptyMap()
        }
    }
}
