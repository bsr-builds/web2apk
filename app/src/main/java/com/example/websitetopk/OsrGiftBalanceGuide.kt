package com.example.websitetopk

import java.math.BigDecimal
import java.util.Locale

/** Official links only. No credentials or card values are passed to the browser. */
internal object OsrGiftBalanceGuide {
    data class Route(val label:String,val url:String)
    fun routes(brand:String,platform:String):List<Route>{
        val issuer=brand.trim().lowercase(Locale.ROOT)
        val source=platform.trim().lowercase(Locale.ROOT)
        val woohoo=Route("Woohoo (existing account gift cards)","https://www.woohoo.in/BALENQ")
        val routes=mutableListOf<Route>()
        when(issuer){
            "flipkart"->routes.add(Route("Check on Flipkart","https://www.flipkart.com/rv/egv"))
            "amazon","amazon pay","amazon.in"->routes.add(Route("Check on Amazon Pay issuer portal","https://amazonpaybalanceenquiry.woohoo.in/en-gb/checkbal"))
            "myntra"->routes.add(Route("Check on Myntra","https://www.myntra.com/giftcard?rawQuery=giftcard"))
            "woohoo"->routes.add(woohoo)
        }
        if(issuer=="flipkart"||source=="woohoo")if(woohoo !in routes)routes.add(woohoo)
        return routes
    }
    fun reportedAmount(raw:String,confirmed:Boolean):String?{
        if(!confirmed||!raw.matches(Regex("[0-9]{1,12}(\\.[0-9]{1,2})?")))return null
        return runCatching{BigDecimal(raw).toPlainString()}.getOrNull()
    }
}
