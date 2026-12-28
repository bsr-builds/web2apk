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
    check(OsrReminderRules.emiDeadline("2026-12-25")=="2026-12-28")
    check(OsrReminderRules.emiDeadline("2026-12-29")=="2027-01-01")
    check(OsrReminderRules.emiDeadline("2028-02-27")=="2028-03-01")
    check(OsrReminderRules.emiDeadline("2026-02-31")==null)
    check(OsrReminderRules.daysUntil(OsrReminderRules.emiDeadline("2026-12-25")!!,now)==0)
    check(OsrReminderRules.effectiveDate("emi","2026-12-31","2026-12-25")=="2026-12-28")
    check(OsrReminderRules.effectiveDate("due","2026-12-31","2026-12-25")=="2026-12-31")
    check(OsrReminderRules.cardLabel("HDFC Bank","1234")=="HDFC Bank · •••• 1234")
    check(OsrReminderRules.cardLabel("HDFC Bank","")=="HDFC Bank")
    check(OsrReminderRules.cardLabel("","1234")=="•••• 1234")
    check(OsrReminderRules.cardLabel("","1234567890123456")=="")
    println("Reminder rules: 20 tests passed")
}
