package com.example.websitetopk

fun main(){
    for(n in 1..80){
        val groups=OsrTablePdfRules.groups(n)
        check(groups.flatten()==(0 until n).toList())
        check(groups.all{it.size in 1..8})
    }
    check(OsrTablePdfRules.groups(18).map{it.size}==listOf(8,8,2))
    check(OsrTablePdfRules.privateValue("card_number","1234567890123456")=="•••• 3456")
    check(OsrTablePdfRules.privateValue("card_number","•••• 3456")=="•••• 3456")
    check(OsrTablePdfRules.privateValue("account_number","000123")=="•••• 0123")
    check(OsrTablePdfRules.privateValue("voucher_pin","1234")=="••••")
    check(OsrTablePdfRules.privateValue("voucher_number","1234")=="••••")
    check(OsrTablePdfRules.privateValue("account_number","")=="—")
    check(OsrTablePdfRules.privateValue("purchase","₹1,23,456.00")=="₹1,23,456.00")
    check(OsrTablePdfRules.privateValue("memo","Original line\nSecond line")=="Original line\nSecond line")
    check(OsrTablePdfRules.cashbackPeriod(2026,"2026-12")=="December 2026")
    check(OsrTablePdfRules.cashbackPeriod(2026,"2027-02")=="February 2027")
    check(OsrTablePdfRules.cashbackPeriod(2026,"")=="Financial year 2026–2027")
    check(OsrTablePdfRules.cashbackPeriod(2026,"2026-99")=="Financial year 2026–2027")
    check(OsrTablePdfRules.CASHBACK_NOTE.contains("not verified"))
    println("80 column counts and 14 privacy/display/period checks passed")
}
