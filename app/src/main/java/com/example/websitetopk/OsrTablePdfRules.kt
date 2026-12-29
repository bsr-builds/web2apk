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
    const val MARGIN=30
    const val NUMBER_WIDTH=52
    const val MIN_PAGE_WIDTH=842
    const val MAX_PAGE_WIDTH=14400
    data class WidePage(val widths:List<Int>,val width:Int)
    /** Preserve every column in order on every page, at readable widths. */
    fun widePage(requested:List<Int>):WidePage {
        require(requested.size in 1..80)
        val widths=requested.map{it.coerceIn(88,176)}
        val minTable=MIN_PAGE_WIDTH-2*MARGIN-NUMBER_WIDTH
        val extra=(minTable-widths.sum()).coerceAtLeast(0)
        val actual=widths.mapIndexed{i,w->w+extra/widths.size+if(i<extra%widths.size)1 else 0}
        val width=actual.sum()+2*MARGIN+NUMBER_WIDTH
        require(width in MIN_PAGE_WIDTH..MAX_PAGE_WIDTH)
        return WidePage(actual,width)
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
