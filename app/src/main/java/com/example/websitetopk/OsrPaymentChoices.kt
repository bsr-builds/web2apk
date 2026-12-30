package com.example.websitetopk

/** Labels are presentation only: bank selectors keep record IDs, gift payments keep string payloads. */
internal object OsrPaymentChoices {
    data class Account(val id:String,val bank:String,val holder:String,val lastFour:String)
    data class Card(val bank:String,val holder:String,val type:String,val lastFour:String,val kind:String)
    data class BankItem(val id:String,val label:String)
    data class Banks(val items:List<BankItem>,val selectedIndex:Int){
        fun idAt(index:Int):String=items.getOrNull(index)?.id.orEmpty()
    }
    enum class GiftKind { BLANK, SAVED, KNOWN, CUSTOM }
    data class GiftItem(val kind:GiftKind,val label:String,val value:String="")
    data class Gifts(val items:List<GiftItem>,val selectedIndex:Int){
        fun isCustom(index:Int)=items.getOrNull(index)?.kind==GiftKind.CUSTOM
        fun payload(index:Int,custom:String):String?{
            val item=items.getOrNull(index)?:return null
            return if(item.kind==GiftKind.CUSTOM)custom.trim().takeUnless{unsafeCustom(it)} else item.value
        }
    }

    // Redact longer digit runs including conventional separators. Bank/card names
    // and legacy free-text can contain sensitive values; never display the raw run.
    private val longNumber=Regex("(?<!\\p{Nd})(?:\\p{Nd}[\\p{Z}\\s./()_-]*){4,}\\p{Nd}(?!\\p{Nd})")
    private fun normalized(value:String)=value.map{if(it.isWhitespace()||it.isISOControl()) ' ' else it}.joinToString("").trim()
    private fun safeText(value:String)=longNumber.replace(normalized(value)){m->
        "•••• "+m.value.filter{it.isDigit()}.takeLast(4)
    }.take(160)
    fun unsafeCustom(value:String)=longNumber.containsMatchIn(normalized(value))
    // Copy creates a new gift card: preserve safe legacy values verbatim, but do not duplicate a raw account/PAN.
    fun copyGiftPayment(value:String)=if(unsafeCustom(value))safeText(value) else value
    private fun suffix(value:String)=value.trim().takeIf{it.matches(Regex("[0-9]{4}"))}
    private fun bankName(value:String)=safeText(value).ifBlank{"Bank"}
    private fun cardName(value:String)=safeText(value).ifBlank{"Card"}

    private fun bankLabel(account:Account):String {
        val masked=suffix(account.lastFour)?.let{"•••• $it"} ?: "Account number unavailable"
        val holder=safeText(account.holder)
        return "$masked · ${bankName(account.bank)}"+if(holder.isNotBlank())"\n$holder" else ""
    }

    fun banks(accounts:List<Account>,existingId:String):Banks {
        val items=mutableListOf(BankItem("","Select Bank Account"))
        accounts.filter{it.id.isNotBlank()}.distinctBy{it.id}.forEach{items.add(BankItem(it.id,bankLabel(it)))}
        if(existingId.isNotBlank()&&items.none{it.id==existingId}){
            items.add(BankItem(existingId,"Existing selection · account unavailable"))
        }
        return Banks(items,items.indexOfFirst{it.id==existingId}.coerceAtLeast(0))
    }

    fun gifts(accounts:List<Account>,cards:List<Card>,savedValue:String,copying:Boolean=false):Gifts {
        val items=mutableListOf(GiftItem(GiftKind.BLANK,"Select Bank Account / Card"))
        // Never infer a stored free-text payment from name or suffix, even when a
        // single choice happens to look identical. The saved value stays exact.
        if(savedValue.isNotBlank())items.add(GiftItem(GiftKind.SAVED,(if(copying)"Copied payment\n" else "Keep saved payment\n")+safeText(savedValue),savedValue))
        val known=mutableListOf<GiftItem>()
        for(account in accounts){
            val last4=suffix(account.lastFour)?:continue
            val bank=bankName(account.bank);val holder=safeText(account.holder)
            val label="•••• $last4 · $bank · Bank Account"+if(holder.isNotBlank())"\n$holder" else ""
            val payload=listOf(bank,"Bank Account $last4",holder).filter{it.isNotBlank()}.joinToString(" · ")
            known.add(GiftItem(GiftKind.KNOWN,label,payload))
        }
        for(card in cards){
            val last4=suffix(card.lastFour)?:continue
            val bank=cardName(card.bank);val holder=safeText(card.holder)
            // Kind is supplied by the source section, not inferred from raw text.
            val kind=if(card.kind=="Debit Card")"Debit Card" else "Credit Card"
            val type=safeText(card.type).takeUnless{it.equals(kind,true)}.orEmpty()
            val secondary=listOf(holder,type).filter{it.isNotBlank()}.joinToString(" · ")
            val label="•••• $last4 · $bank · $kind"+if(secondary.isNotBlank())"\n$secondary" else ""
            val payload=listOf(bank,"$kind $last4",holder,type).filter{it.isNotBlank()}.joinToString(" · ")
            known.add(GiftItem(GiftKind.KNOWN,label,payload))
        }
        // Gift payment is text, not a record FK; identical text choices are
        // indistinguishable and are deduplicated without assigning an unrelated ID.
        items.addAll(known.distinctBy{it.value})
        items.add(GiftItem(GiftKind.CUSTOM,"Custom payment method"))
        return Gifts(items,if(savedValue.isNotBlank())1 else 0)
    }
}
