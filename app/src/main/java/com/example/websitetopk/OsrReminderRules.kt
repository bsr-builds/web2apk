package com.example.websitetopk

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal object OsrReminderRules {
    val zone:TimeZone get()=TimeZone.getTimeZone("Asia/Kolkata")
    private fun format()=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply{timeZone=zone;isLenient=false}
    fun today(now:Long=System.currentTimeMillis())=format().format(now)
    fun daysUntil(date:String,now:Long=System.currentTimeMillis()):Int?=runCatching{
        require(date.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
        val f=format();val start=requireNotNull(f.parse(today(now))).time;val end=requireNotNull(f.parse(date)).time
        ((end-start)/86_400_000L).toInt()
    }.getOrNull()
    fun emiDeadline(orderDate:String):String?=runCatching{
        require(orderDate.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
        val f=format()
        val date=requireNotNull(f.parse(orderDate))
        val calendar=Calendar.getInstance(zone).apply{time=date;add(Calendar.DAY_OF_YEAR,3)}
        f.format(calendar.time)
    }.getOrNull()
    fun effectiveDate(kind:String,serverDate:String,orderDate:String):String=
        if(type(kind)=="emi")emiDeadline(orderDate)?:serverDate else serverDate
    fun cardLabel(bank:String,lastFour:String):String{
        val suffix=lastFour.trim().takeIf{it.matches(Regex("[0-9]{4}"))}
        return listOfNotNull(bank.trim().takeIf{it.isNotEmpty()},suffix?.let{"•••• $it"}).joinToString(" · ")
    }
    fun type(value:String):String=value.trim().lowercase(Locale.ROOT).replace('-','_').replace(' ','_')
    fun isDue(kind:String,days:Int):Boolean{
        val t=type(kind)
        return when{
            "emi" in t->days in 0..3
            "delivery" in t||"statement" in t||"deposit" in t||"monthly" in t->days==0
            "due" in t->days in 0..3
            else->days==0
        }
    }
    fun nextMorning(now:Long=System.currentTimeMillis()):Long=Calendar.getInstance(zone).apply{
        timeInMillis=now;set(Calendar.HOUR_OF_DAY,9);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)
        if(timeInMillis<=now)add(Calendar.DAY_OF_YEAR,1)
    }.timeInMillis
    fun morningReached(now:Long)=Calendar.getInstance(zone).apply{timeInMillis=now}.get(Calendar.HOUR_OF_DAY)>=9
    fun firstOfMonth(now:Long)=Calendar.getInstance(zone).apply{timeInMillis=now}.get(Calendar.DAY_OF_MONTH)==1
}
