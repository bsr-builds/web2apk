package com.example.websitetopk

internal object OsrTablePdfRules {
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
