package com.example.websitetopk

import java.util.Locale

/** Read-only filters over the current dashboard snapshot. Never fetch or change records. */
object OsrTableFilters {
    data class Facet(val key:String,val label:String)
    data class State(
        val selections:MutableMap<String,MutableSet<String>> = linkedMapOf(),
        var month:String="",
        var from:String="",
        var to:String=""
    ){
        fun copyState()=State(selections.mapValuesTo(linkedMapOf()){it.value.toMutableSet()},month,from,to)
        fun count()=selections.count{it.value.isNotEmpty()}+(if(month.isNotBlank()||from.isNotBlank()||to.isNotBlank())1 else 0)
        fun clear(){selections.clear();month="";from="";to=""}
        fun matches(section:String, row:(String)->String):Boolean{
            if(selections.any{(key,choices)->choices.isNotEmpty()&&values(key,row).none{actual->choices.any{it.equals(actual,true)}}})return false
            if(month.isBlank()&&from.isBlank()&&to.isBlank())return true
            val d=date(section,row)
            if(d.length!=10)return false
            return (month.isBlank()||d.startsWith(month))&&(from.isBlank()||d>=from)&&(to.isBlank()||d<=to)
        }
    }
    fun facets(section:String):List<Facet>{
        val list=when(section){
            "orders"->listOf("platform" to "Platform","to_supply" to "To Supply","payment_mode" to "Payment Mode","date" to "Date Range","payment_type" to "Payment Type","rewards" to "Rewards","delivery" to "Delivery Status","model_number" to "Model")
            "gift_cards"->listOf("brand" to "Brand","gc_platform" to "App/Website","gc_payment_mode" to "Bank Account/Card","mobile_number" to "Mobile Number","date" to "Month / Year","gift_status" to "Redeem Status")
            "bank_accounts"->listOf("bank_account_name" to "Bank Name","holder_name" to "Account Holder","status" to "Status","account_number" to "Account Number","date" to "Updated Date")
            "cash_deposits"->listOf("bank_name" to "Bank Name","holder_name" to "Holder","account_number" to "Account Number","date" to "Deposit Date")
            "debit_cards"->listOf("bank_name" to "Bank Name","holder_name" to "Card Holder","card_type" to "Card Type","card_number" to "Card Number","status" to "Status","date" to "Updated Date")
            "credit_cards"->listOf("bank_name" to "Bank Name","holder_name" to "Card Holder","card_type" to "Card Type","card_number" to "Card Number","status" to "Status","date" to "Updated Date")
            "bill_payments"->listOf("bank_name" to "Bank Name","holder_name" to "Card Holder","card_number" to "Card Number","debit_by" to "Debit By","app_name" to "App","date" to "Payment Date")
            "cash_analytics"->listOf("to_supply_val" to "To Supply","model_names" to "Models","cash_state" to "Cash Status","date" to "Stock Out Date")
            else->emptyList()
        }
        return list.map{Facet(it.first,it.second)}
    }
    private fun clean(raw:String)=raw.trim().takeUnless{it.isBlank()||it=="null"||it=="-"}?:"—"
    private fun mask(raw:String)=raw.replace(Regex("\\d{6,}")){"****"+it.value.takeLast(4)}
    private fun suffix(raw:String)=raw.filter{it.isDigit()}.takeLast(4).let{if(it.isBlank())clean(raw) else "****"+it}
    private fun norm(s:String)=s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"),"")
    private fun number(s:String)=s.replace(",","").toDoubleOrNull()?:0.0
    fun date(section:String,row:(String)->String):String{
        val key=when(section){
            "orders"->"order_date";"gift_cards"->"created_date";"cash_deposits"->"deposit_date";"bill_payments"->"payment_date";"cash_analytics"->"stock_out_as_date";else->"updated_at"
        }
        return row(key).ifBlank{if(section=="gift_cards")row("expiry_date") else ""}.take(10).takeIf{it.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))}.orEmpty()
    }
    fun values(key:String,row:(String)->String):List<String> = when(key){
        "payment_mode","gc_payment_mode"->{
            val raw=row(key);val masked=clean(mask(raw));val suffixes=Regex("\\d{4,}").findAll(raw).map{"****"+it.value.takeLast(4)}.toList()
            (listOf(masked)+suffixes).distinct()
        }
        "payment_type"->{val mode=row("payment_mode").lowercase(Locale.ROOT);val types=mutableListOf<String>();if("emi" in mode)types.add("EMI");if("voucher" in mode||"gift" in mode)types.add("Voucher");if(types.isEmpty())types.add("Flat");types}
        "rewards"->{val merged=norm(row("platform")+" "+row("payment_mode")+" "+row("memo"));listOf("Zingoy","PaisaWapas","CashKaro").filter{norm(it) in merged}}
        "mobile_number"->listOf(clean(mask(row(key))))
        "account_number","card_number","debit_by"->listOf(if(key=="debit_by")clean(mask(row(key))) else suffix(row(key)))
        "delivery"->listOf(if(row("is_delivered") in setOf("1","1.0","true","True"))"Delivered" else "Pending")
        "gift_status"->listOf(if(row("redeem_status").equals("Redeemed",true)||number(row("remaining_balance"))<=0)"Redeemed" else "Available")
        "status"->listOf(row("status").ifBlank{"Active"})
        "cash_state"->listOf(if(number(row("cash_pending"))>0)"Cash Pending" else "Cleared")
        else->listOf(clean(row(key)))
    }
}
