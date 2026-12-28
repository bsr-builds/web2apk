package com.example.websitetopk
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
fun main(){
    val f=SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.US).apply{timeZone=TimeZone.getTimeZone("Asia/Kolkata")}
    val now=f.parse("2026-12-28 22:00")!!.time
    check(OsrReminderRules.daysUntil("2026-12-28",now)==0)
    check(OsrReminderRules.daysUntil("2027-01-01",now)==4)
    check(OsrReminderRules.daysUntil("2026-02-31",now)==null)
    check(OsrReminderRules.isDue("emi",3)&&!OsrReminderRules.isDue("emi",4))
    check(OsrReminderRules.isDue("due",0)&&!OsrReminderRules.isDue("due",-1))
    check(OsrReminderRules.isDue("order_delivery",0)&&!OsrReminderRules.isDue("order_delivery",1))
    check(OsrReminderRules.isDue("statement",0)&&!OsrReminderRules.isDue("statement",1))
    check(OsrReminderRules.nextMorning(now)==f.parse("2026-12-29 09:00")!!.time)
    check(OsrReminderRules.firstOfMonth(f.parse("2027-01-01 09:00")!!.time))
    println("Reminder rules: 9 tests passed")
}
