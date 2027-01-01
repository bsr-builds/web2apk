package com.example.websitetopk

import org.json.JSONObject
import org.json.JSONArray
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

/** Receipt form data is transient. Only masked, server-provided destination identifiers are accepted. */
internal object OsrCashReceipt {
    val tags=listOf("CC Bill","UPI","Cash","Paytm","PhonePe","GPay")
    enum class Destination { NONE, BANK, CREDIT }
    data class Supplier(val name:String,val pending:BigDecimal,val count:Int,val latestDate:String?)
    data class Choice(val label:String,val value:String)
    data class Options(val suppliers:List<Supplier>,val banks:List<Choice>,val cards:List<Choice>)
    data class Submission(val supplier:String,val amount:BigDecimal,val date:String,val tag:String,val requestId:String){
        fun toJson()=JSONObject().put("supplier",supplier).put("cash_amount",amount.toPlainString())
            .put("cash_date",date).put("tag",tag).put("request_id",requestId)
    }
    fun destination(tag:String)=when(tag){
        "CC Bill"->Destination.CREDIT
        "UPI","Paytm","PhonePe","GPay"->Destination.BANK
        else->Destination.NONE
    }
    private fun rows(array:JSONArray?)=if(array==null)emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
    private fun validDate(raw:String)=raw.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))&&runCatching{SimpleDateFormat("yyyy-MM-dd",Locale.US).apply{isLenient=false}.parse(raw)!=null}.getOrDefault(false)
    private fun safeDestination(raw:String,label:Boolean=false):Boolean{
        // Reject malformed or unexpectedly unmasked server data; do not display/store it.
        if(raw.isBlank()||raw.length>180||raw.any{it.isISOControl()})return false
        if(!Regex(if(label)".*(?:\\s|[•*])\\d{4}\\)?$" else ".*\\s\\d{4}$").matches(raw))return false
        return !Regex("\\d(?:[\\s-]*\\d){4,}").containsMatchIn(raw)
    }
    fun options(data:JSONObject):Options{
        val suppliers=rows(data.optJSONArray("suppliers")).mapNotNull{
            val name=it.optString("name");val pending=it.optString("pending_cash").toBigDecimalOrNull()
            if(name.isBlank()||pending==null||pending.signum()<=0)return@mapNotNull null
            Supplier(name,pending,it.optInt("order_count"),it.optString("latest_date").takeIf(::validDate))
        }
        fun choices(key:String)=rows(data.optJSONArray(key)).mapNotNull{
            val label=it.optString("label");val value=it.optString("value")
            if(safeDestination(label,true)&&safeDestination(value))Choice(label,value)else null
        }
        return Options(suppliers,choices("bank_accounts"),choices("credit_cards"))
    }
    fun submission(supplier:Supplier,rawAmount:String,date:String,today:String,tag:String,choice:Choice?):Submission{
        val amount=rawAmount.trim().takeIf{it.matches(Regex("[0-9]+(?:\\.[0-9]{1,2})?"))}?.toBigDecimalOrNull()
        require(amount!=null&&amount.signum()>0){"Enter a positive amount with up to two decimal places."}
        require(amount<=supplier.pending){"Cash amount exceeds pending cash."}
        require(validDate(date)&&validDate(today)&&date<=today){"Choose a valid cash receipt date."}
        require(tag.isEmpty()||tag in tags){"Choose a valid tag."}
        val tagText=when(destination(tag)){
            Destination.NONE->tag
            else->{require(choice!=null&&safeDestination(choice.value)){"Choose a bank account or credit card."};tag+" | "+choice.value}
        }
        return Submission(supplier.name,amount,date,tagText,UUID.randomUUID().toString())
    }
    fun latestDate(record:JSONObject):String{
        val raw=record.opt("cash_in_as_date")
        return if(raw is JSONArray)(0 until raw.length()).map{raw.optString(it)}.filter(::validDate).maxOrNull().orEmpty()
        else (raw as? String)?.takeIf(::validDate).orEmpty()
    }
    fun preservesHistory(record:JSONObject,amount:String,date:String):Boolean{
        val before=record.optString("cash_received").toBigDecimalOrNull()?:BigDecimal.ZERO
        val after=amount.toBigDecimalOrNull()?:BigDecimal.ZERO
        return before.compareTo(after)==0&&date==latestDate(record)
    }
}
