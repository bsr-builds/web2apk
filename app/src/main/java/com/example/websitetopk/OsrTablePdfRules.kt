package com.example.websitetopk

internal object OsrTablePdfRules {
    const val CASHBACK_NOTE="Calculated cashback from matching orders; actual bank credit is not verified."
    fun cashbackPeriod(fy:Int,month:String):String{
        val fallback="Financial year $fy–"+(fy+1)
        val match=Regex("^(\\d{4})-(\\d{2})$").matchEntire(month)?:return fallback
        val year=match.groupValues[1].toIntOrNull()?:return fallback
        val m=match.groupValues[2].toIntOrNull()?:return fallback
        return if(m in 1..12)java.text.DateFormatSymbols(java.util.Locale.US).months[m-1]+" "+year else fallback
    }
    /** All column indices are included exactly once, with a stable row index in each group. */
    fun groups(count:Int):List<List<Int>> {
        require(count in 1..80)
        return (0 until count).chunked(8)
    }
    fun privateValue(key:String,raw:String):String=when(key){
        "voucher_pin"->if(raw.isBlank()||raw=="—")"—" else "••••"
        "voucher_number","card_number","account_number" -> if(raw.isBlank()||raw=="—")"—" else {
            val compact=raw.filter{it.isLetterOrDigit()}
            val alreadyMasked=raw.any{it=='•'||it=='*'}||raw.contains("xxxx",true)
            if(compact.length<4||(compact.length==4&&!alreadyMasked))"••••" else "•••• "+compact.takeLast(4)
        }
        else->raw.ifBlank{"—"}
    }
}
