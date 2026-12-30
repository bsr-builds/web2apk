package com.example.websitetopk

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/** The website's tap list is intentionally not the displayed Cash Pending stat. */
internal object OsrCashPendingFilter {
    private fun delivered(value:Any?):Boolean = when(value){
        is Boolean->value
        is Number->value.toDouble()==1.0
        else->false
    }
    // Python's "%.2f" uses the exact binary value and ties-to-even rounding.
    // This fallback mirrors the website's rendered cells on an older server.
    private fun displayed(value:Double):BigDecimal=
        if(value.isFinite())BigDecimal(value).setScale(2,RoundingMode.HALF_EVEN) else BigDecimal.ZERO
    fun matches(serverFlag:Boolean?,delivery:Any?,supply:String,sell:Double,received:Double):Boolean {
        // The current API sends its authoritative web-compatible click predicate
        // from the same period snapshot as the statistic.
        if(serverFlag!=null)return serverFlag
        val supplier=supply.trim().lowercase(Locale.ROOT)
        if(!delivered(delivery)||supplier.isBlank()||supplier in setOf("nil","no"))return false
        val sellCell=displayed(sell)
        return sellCell.signum()>0&&displayed(received)<sellCell
    }
}
