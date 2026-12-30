package com.example.websitetopk

/** The payment editor displays a masked label but always reads the original card's ID. */
internal object OsrBillCardChoices {
    data class Card(val id:String,val bank:String,val holder:String,val type:String,val number:String)
    data class Item(val id:String,val label:String)
    data class Choices(val items:List<Item>,val selectedIndex:Int){
        fun idAt(index:Int):String=items.getOrNull(index)?.id.orEmpty()
    }

    private val panPattern=Regex("(?<![0-9])(?:[0-9][ -]?){11,}[0-9](?![0-9])")
    private fun safeName(value:String):String=panPattern.replace(value.map{if(it.isWhitespace()||it.isISOControl()) ' ' else it}.joinToString(""),"[redacted]")
        .trim().take(120)

    // API normally sends exactly four digits. Defensively mask a legacy full number or
    // already-masked value, and never use the raw number as a visible label.
    private fun suffix(value:String):String? {
        val raw=value.trim()
        if(!raw.matches(Regex("[0-9*•xX -]{4,40}")))return null
        return raw.takeLast(4).takeIf{it.matches(Regex("[0-9]{4}"))}
    }

    fun label(card:Card):String{
        val masked=suffix(card.number)?.let{"•••• $it"} ?: "Card number unavailable"
        val bank=safeName(card.bank).ifBlank{"Credit Card"}
        val secondary=listOf(safeName(card.holder),safeName(card.type)).filter{it.isNotBlank()}.joinToString(" · ")
        val primary="$masked · $bank"
        return if(secondary.isBlank())primary else "$primary\n$secondary"
    }

    fun build(cards:List<Card>,existingId:String):Choices {
        val items=mutableListOf(Item("","Select Credit Card"))
        // IDs are not altered or inferred from digits in the visible label.
        cards.filter{it.id.isNotBlank()}.distinctBy{it.id}.forEach{items.add(Item(it.id,label(it)))}
        if(existingId.isNotBlank()&&items.none{it.id==existingId}){
            items.add(Item(existingId,"Existing selection · card unavailable"))
        }
        return Choices(items,items.indexOfFirst{it.id==existingId}.coerceAtLeast(0))
    }
}
