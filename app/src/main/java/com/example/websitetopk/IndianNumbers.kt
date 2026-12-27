package com.example.websitetopk

import java.util.Locale

/** Indian grouping: last group of three digits, then groups of two (lakh/crore). */
internal object IndianNumbers{
    fun group(value:String):String{
        val raw=value.replace(",","")
        val sign=if(raw.startsWith("-"))"-" else ""
        val unsigned=raw.removePrefix("-")
        val parts=unsigned.split(".",limit=2)
        val whole=parts[0]
        if(whole.any{!it.isDigit()}||parts.getOrNull(1)?.any{!it.isDigit()}==true)return value
        val grouped=if(whole.length<=3)whole else {
            val head=whole.dropLast(3);val tail=whole.takeLast(3)
            head.reversed().chunked(2).joinToString(",").reversed()+","+tail
        }
        return sign+grouped+(if(parts.size==2)"."+parts[1] else "")
    }
    fun money(amount:Double):String="₹"+group(String.format(Locale.US,"%.2f",if(amount.isFinite())amount else 0.0))
    fun units(value:String):String=if(value.matches(Regex("-?[0-9]+")))group(value) else value
    fun raw(value:String)=value.replace(",","")
}
