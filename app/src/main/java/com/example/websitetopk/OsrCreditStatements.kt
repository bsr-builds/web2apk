package com.example.websitetopk

import java.util.Locale

internal object OsrCreditStatements {
    fun validMonth(value:String)=value.matches(Regex("20[0-9]{2}-(0[1-9]|1[0-2])"))
    fun iso(fy:Int,month:Int):String{
        require(month in 1..12)
        return String.format(Locale.US,"%04d-%02d",fy+(if(month<4)1 else 0),month)
    }
    fun label(value:String):String{
        if(!validMonth(value))return ""
        return java.text.DateFormatSymbols(Locale.US).months[value.substring(5).toInt()-1]+" "+value.substring(0,4)
    }
}
