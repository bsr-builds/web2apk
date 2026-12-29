package com.example.websitetopk

fun main(){
    for(n in 1..80){
        val requested=List(n){i->listOf(95,140,165,200,120)[i%5]}
        val wide=OsrTablePdfRules.widePage(requested)
        check(wide.widths.size==n)
        check(wide.width==wide.widths.sum()+112)
        check(wide.width in 842..14400)
        check(wide.widths.indices.all{wide.widths[it]>=requested[it].coerceIn(88,176)})
        if(requested.sum()>=842)check(wide.widths==requested.map{it.coerceIn(88,176)})
    }
    val orders=OsrTablePdfRules.widePage(listOf(120,140,165,155,120,120,130,100,165,120,125,125,145,115,120,145,190,135))
    check(orders.widths.size==18)
    check(orders.width>2400)
    check(orders.widths.first()==120&&orders.widths.last()==135)
    check(OsrTablePdfRules.widePage(List(80){999}).width==14192)
    check(OsrTablePdfRules.widePage(listOf(88)).width==842)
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
    println("80 full-width layouts, 5 geometry cases and 14 privacy/display/period checks passed")
}
