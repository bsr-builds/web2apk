package com.example.websitetopk

import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale

/** Website's attachment naming convention; presentation uses the requested dd-MMM-yyyy case. */
internal object OsrAttachmentNames {
    private val months=setOf("jan","feb","mar","apr","may","jun","jul","aug","sep","oct","nov","dec")
    private val datePrefix=Regex("^([0-9]{2})-([A-Za-z]{3})-([0-9]{4})(?=-|[.])")
    private val allowedExt=setOf("jpg","jpeg","png","gif","webp","bmp","heic","heif","pdf")
    fun slug(raw:String):String {
        var s=raw.lowercase(Locale.ROOT).trim()
        for(tld in listOf(".com",".net",".org",".in"))s=s.replace(tld,"")
        return s.replace(Regex("[^a-z0-9]+"),"-").trim('-')
    }
    private fun date(iso:String):String?=runCatching{
        if(!iso.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))return@runCatching null
        val d=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply{isLenient=false}.parse(iso)?:return@runCatching null
        SimpleDateFormat("dd-MMM-yyyy",Locale.ENGLISH).format(d)
    }.getOrNull()
    fun extension(name:String)=name.substringAfterLast('.',"").lowercase(Locale.ROOT).takeIf{it in allowedExt}
    fun stored(raw:String):String{
        val leaf=raw.replace('\\','/').substringAfterLast('/').trim().take(255)
        return datePrefix.replace(leaf){m->
            val month=m.groupValues[2].lowercase(Locale.ROOT)
            if(month in months)m.groupValues[1]+"-"+month.replaceFirstChar{it.uppercaseChar()}+"-"+m.groupValues[3] else m.value
        }
    }
    fun order(original:String,iso:String,number:String,platform:String,payment:String):String{
        val d=date(iso)?:return original
        val ext=extension(original)?:return original
        val order=slug(number);val store=slug(platform)
        if(order.isBlank()||store.isBlank())return original
        return checkedName(listOf(d,order,store,slug(payment)).filter{it.isNotBlank()}.joinToString("-")+"."+ext)
    }
    fun payment(original:String,iso:String,holder:String,bank:String,last4:String):String{
        val d=date(iso)?:return original;val ext=extension(original)?:return original
        if(holder.isBlank()||bank.isBlank()||last4.length!=4)return original
        return checkedName(listOf(d,slug(holder),slug(bank),slug(last4)).filter{it.isNotBlank()}.joinToString("-")+"."+ext)
    }
    fun headerFilename(value:String?):String?{
        if(value.isNullOrBlank())return null
        val encoded=Regex("(?i)filename\\*=UTF-8''([^;]+)").find(value)?.groupValues?.get(1)?.trim()?.trim('"')
        val plain=Regex("(?i)filename=(?:\"([^\"]+)\"|([^;]+))").find(value)?.let{it.groupValues[1].ifBlank{it.groupValues[2]}.trim()}
        val raw=encoded?.let{runCatching{URLDecoder.decode(it.replace("+","%2B"),"UTF-8")}.getOrNull()}?:plain
        return raw?.let{stored(it)}?.takeIf{extension(it)!=null}
    }
    /** Never yield directory components or a filename without its actual extension. */
    fun checkedName(raw:String,actualExt:String?=null):String{
        val leaf=stored(raw).replace(Regex("[\\u0000-\\u001f\\u007f<>:\"|?*]"),"-").trim(' ','.')
        val ext=actualExt?:extension(leaf)
        val base=if(extension(leaf)!=null)leaf.substringBeforeLast('.')else leaf
        return if(ext!=null)(base.take(180).ifBlank{"OSR-attachment"}+"."+ext)else leaf.take(180).ifBlank{"OSR-attachment"}
    }
}
