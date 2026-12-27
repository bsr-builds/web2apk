package com.example.websitetopk

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface

/** Appearance affects only the device UI; no account or business records are changed. */
internal data class OsrPalette(val name:String,val primary:Int,val light:Int,val pale:Int,val deep:Int)
internal data class OsrAppearance(val dark:Boolean=false,val theme:Int=0,val size:Int=1,val style:Int=0){
    companion object{
        private fun c(v:Long)=v.toInt()
        val themes=listOf(
            OsrPalette("Golden",c(0xff955f08),c(0xfff4cf75),c(0xfffff7df),c(0xff33270f)),
            OsrPalette("Ocean Blue",c(0xff1859a7),c(0xff93c5fd),c(0xffeaf3ff),c(0xff172c46)),
            OsrPalette("Emerald",c(0xff166c46),c(0xff86efac),c(0xffe8faef),c(0xff143526)),
            OsrPalette("Royal Purple",c(0xff6840bc),c(0xffc4b5fd),c(0xfff2edff),c(0xff302440)),
            OsrPalette("Teal",c(0xff116d75),c(0xff80deea),c(0xffe5f8f9),c(0xff143237)),
            OsrPalette("Rose",c(0xff9d3658),c(0xfff9a8c6),c(0xfffcecf1),c(0xff40212d)),
            OsrPalette("Burnt Orange",c(0xffa64a15),c(0xfffdba74),c(0xfffff1e5),c(0xff422a19)),
            OsrPalette("Slate",c(0xff475569),c(0xffcbd5e1),c(0xffeef2f6),c(0xff293340)),
            OsrPalette("Ruby",c(0xff9b2828),c(0xfffca5a5),c(0xffffeded),c(0xff421e23)),
            OsrPalette("Indigo",c(0xff4338a0),c(0xffa5b4fc),c(0xffeef0ff),c(0xff292447)),
            OsrPalette("Cyan",c(0xff0e657a),c(0xffa5f3fc),c(0xffe7faff),c(0xff13333f)),
            OsrPalette("Mint",c(0xff0b6c5b),c(0xff99f6e4),c(0xffe6faf5),c(0xff123b34)),
            OsrPalette("Lime",c(0xff4d6b13),c(0xffd9f99d),c(0xfff4fbe7),c(0xff2d3a15)),
            OsrPalette("Olive",c(0xff646319),c(0xffe5e7a5),c(0xfff9f9e8),c(0xff373715)),
            OsrPalette("Forest",c(0xff2d5d3c),c(0xffb7e4c7),c(0xffeef8ee),c(0xff1d3527)),
            OsrPalette("Copper",c(0xff8a4e2b),c(0xfffdc9a4),c(0xfffff1e8),c(0xff402b22)),
            OsrPalette("Coffee",c(0xff795548),c(0xffe4cbbc),c(0xfff6eee8),c(0xff382a25)),
            OsrPalette("Lavender",c(0xff744287),c(0xffe9c6f5),c(0xfff8edfb),c(0xff382441)),
            OsrPalette("Magenta",c(0xff92275c),c(0xfffbcfe8),c(0xfffcecf5),c(0xff421b32)),
            OsrPalette("Royal Blue",c(0xff25449f),c(0xffb4c8ff),c(0xffedf2ff),c(0xff222b48)),
            OsrPalette("Plum",c(0xff783350),c(0xfff4b9d2),c(0xfffaedf3),c(0xff3b2231)),
            OsrPalette("Charcoal",c(0xff374151),c(0xffd1d5db),c(0xfff1f3f5),c(0xff262e38))
        )
        val sizes=listOf("Small · 90%","Default · 100%","Large · 110%","Extra large · 120%")
        val scales=listOf(0.90f,1f,1.10f,1.20f)
        val styles=listOf("System sans-serif","Condensed","Serif","Monospace","Roboto Light","Roboto Medium","Roboto Thin","Condensed Light","Serif Italic","Casual","Small Caps","Serif Monospace","Sans Black","Cursive")
        private data class FontSpec(val family:String,val regular:Int=400,val heading:Int=500,val italic:Boolean=false)
        private val fonts=listOf(
            FontSpec("sans-serif"),FontSpec("sans-serif-condensed"),FontSpec("serif"),FontSpec("monospace"),
            FontSpec("sans-serif-light",300,400),FontSpec("sans-serif-medium",500,600),FontSpec("sans-serif-thin",100,300),
            FontSpec("sans-serif-condensed-light",300,400),FontSpec("serif",400,600,true),FontSpec("casual"),
            FontSpec("sans-serif-smallcaps"),FontSpec("serif-monospace"),FontSpec("sans-serif-black",800,900),FontSpec("cursive")
        )
        fun load(context:Context):OsrAppearance{
            val p=context.getSharedPreferences("osr_appearance",Context.MODE_PRIVATE)
            return OsrAppearance(p.getBoolean("dark",false),p.getInt("theme",0).coerceIn(0,themes.lastIndex),p.getInt("size",1).coerceIn(0,sizes.lastIndex),p.getInt("style",0).coerceIn(0,styles.lastIndex))
        }
    }
    val palette get()=themes[theme.coerceIn(0,themes.lastIndex)]
    val scale get()=scales[size.coerceIn(0,scales.lastIndex)]
    fun save(context:Context){context.getSharedPreferences("osr_appearance",Context.MODE_PRIVATE).edit().putBoolean("dark",dark).putInt("theme",theme).putInt("size",size).putInt("style",style).apply()}
    fun font(medium:Boolean=false):Typeface{
        val spec=fonts[style.coerceIn(0,fonts.lastIndex)]
        return if(android.os.Build.VERSION.SDK_INT>=28)Typeface.create(Typeface.create(spec.family,Typeface.NORMAL),if(medium)spec.heading else spec.regular,spec.italic)
        else Typeface.create(if(medium&&style==0)"sans-serif-medium" else spec.family,if(spec.italic)Typeface.ITALIC else if(medium&&style!=0)Typeface.BOLD else Typeface.NORMAL)
    }
    fun blend(a:Int,b:Int,f:Float)=Color.rgb((Color.red(a)*(1-f)+Color.red(b)*f).toInt(),(Color.green(a)*(1-f)+Color.green(b)*f).toInt(),(Color.blue(a)*(1-f)+Color.blue(b)*f).toInt())
    fun chartColors():IntArray{
        if(theme==0&&!dark)return intArrayOf(0xffb77912.toInt(),0xffe8b84c.toInt(),0xff805012.toInt(),0xfff5d783.toInt(),0xffcb8d27.toInt(),0xff9a650e.toInt(),0xffeabf70.toInt(),0xff6f460b.toInt())
        val p=palette
        return if(dark)intArrayOf(blend(p.primary,Color.WHITE,.35f),p.light,blend(p.primary,Color.WHITE,.18f),blend(p.light,Color.WHITE,.5f),blend(p.primary,Color.WHITE,.57f),blend(p.light,p.primary,.35f),blend(p.light,Color.WHITE,.7f),blend(p.primary,Color.WHITE,.08f))
        else intArrayOf(p.primary,blend(p.primary,Color.WHITE,.43f),blend(p.primary,Color.BLACK,.22f),blend(p.primary,Color.WHITE,.67f),blend(p.primary,Color.WHITE,.2f),blend(p.primary,Color.BLACK,.1f),blend(p.primary,Color.WHITE,.54f),blend(p.primary,Color.BLACK,.35f))
    }
}
