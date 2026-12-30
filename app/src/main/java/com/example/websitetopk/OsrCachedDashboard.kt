package com.example.websitetopk

import org.json.JSONArray
import org.json.JSONObject

internal object OsrCachedDashboard {
    const val MAX_BYTES=2*1024*1024
    private val allowed=mapOf(
        "orders" to "order_number platform model_number purchase sell profit_loss tpc spent order_date order_delivered to_supply cash_received is_delivered cash_pending cash_pending_filter",
        "gift_cards" to "id brand expiry_date balance remaining_balance gc_platform gc_percent display_spent spent redeem_status created_date is_highlighted_group is_sum_row",
        "bank_accounts" to "id bank_account_name holder_name total_deposits deposit_count status updated_at",
        "cash_deposits" to "id bank_id deposit_amount deposit_date bank_name holder_name",
        "debit_cards" to "id bank_name holder_name card_type status total_spends updated_at",
        "credit_cards" to "id bank_name holder_name card_type card_limit status statement_date total_payments payment_count updated_at",
        "bill_payments" to "id card_id bank_name holder_name app_name payment_amount payment_date"
    )
    private val sensitiveDigits=Regex("(?<![0-9])(?:[0-9][ -]?){9,}[0-9](?![0-9])")
    internal fun maskText(value:String)=sensitiveDigits.replace(value.take(500)){ m->"••••"+m.value.filter{it.isDigit()}.takeLast(4)}
    private fun scalar(value:Any?):Any?=when(value){
        is Number,is Boolean->value
        is String->maskText(value)
        else->null
    }
    fun sanitized(section:String,metrics:JSONArray?,table:JSONArray):JSONObject?{
        val fields=allowed[section]?.split(" ")?:return null
        if(table.length()>2500)return null
        val safeMetrics=JSONArray()
        if(metrics!=null)for(i in 0 until minOf(metrics.length(),20)){
            val source=metrics.optJSONObject(i)?:continue;val item=JSONObject()
            for(k in listOf("label","value","kind","filter"))scalar(source.opt(k))?.let{item.put(k,it)}
            safeMetrics.put(item)
        }
        val rows=JSONArray()
        for(i in 0 until table.length()){
            val source=table.optJSONObject(i)?:continue;val item=JSONObject()
            for(k in fields){
                val raw=source.opt(k)
                val v=if(k in listOf("id","order_number","card_id","bank_id")&&raw is Number)maskText(raw.toString())else scalar(raw)
                v?.let{item.put(k,it)}
            }
            rows.put(item)
        }
        return JSONObject().put("ok",true).put("metrics",safeMetrics)
            .put("tables",JSONObject().put(section,rows)).put("charts",JSONArray()).put("alerts",JSONArray())
    }
}
