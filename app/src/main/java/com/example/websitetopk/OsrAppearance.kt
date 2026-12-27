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
            OsrPalette("Slate",c(0xff475569),c(0xffcbd5e1),c(0xffeef2f6),c(0xff293340))
        )
        val sizes=listOf("Small · 90%","Default · 100%","Large · 110%","Extra large · 120%")
        val scales=listOf(0.90f,1f,1.10f,1.20f)
        val styles=listOf("System sans-serif","Condensed","Serif","Monospace")
        val families=listOf("sans-serif","sans-serif-condensed","serif","monospace")
        fun load(context:Context):OsrAppearance{
            val p=context.getSharedPreferences("osr_appearance",Context.MODE_PRIVATE)
            return OsrAppearance(p.getBoolean("dark",false),p.getInt("theme",0).coerceIn(0,themes.lastIndex),p.getInt("size",1).coerceIn(0,sizes.lastIndex),p.getInt("style",0).coerceIn(0,styles.lastIndex))
        }
    }
    val palette get()=themes[theme.coerceIn(0,themes.lastIndex)]
    val scale get()=scales[size.coerceIn(0,scales.lastIndex)]
    fun save(context:Context){context.getSharedPreferences("osr_appearance",Context.MODE_PRIVATE).edit().putBoolean("dark",dark).putInt("theme",theme).putInt("size",size).putInt("style",style).apply()}
    fun font(medium:Boolean=false):Typeface{
        val family=families[style.coerceIn(0,families.lastIndex)]
        return if(android.os.Build.VERSION.SDK_INT>=28)Typeface.create(Typeface.create(family,Typeface.NORMAL),if(medium)500 else 400,false)
        else Typeface.create(if(medium&&style==0)"sans-serif-medium" else family,if(medium&&style!=0)Typeface.BOLD else Typeface.NORMAL)
    }
    fun blend(a:Int,b:Int,f:Float)=Color.rgb((Color.red(a)*(1-f)+Color.red(b)*f).toInt(),(Color.green(a)*(1-f)+Color.green(b)*f).toInt(),(Color.blue(a)*(1-f)+Color.blue(b)*f).toInt())
    fun chartColors():IntArray{
        if(theme==0&&!dark)return intArrayOf(0xffb77912.toInt(),0xffe8b84c.toInt(),0xff805012.toInt(),0xfff5d783.toInt(),0xffcb8d27.toInt(),0xff9a650e.toInt(),0xffeabf70.toInt(),0xff6f460b.toInt())
        val p=palette
        return if(dark)intArrayOf(blend(p.primary,Color.WHITE,.35f),p.light,blend(p.primary,Color.WHITE,.18f),blend(p.light,Color.WHITE,.5f),blend(p.primary,Color.WHITE,.57f),blend(p.light,p.primary,.35f),blend(p.light,Color.WHITE,.7f),blend(p.primary,Color.WHITE,.08f))
        else intArrayOf(p.primary,blend(p.primary,Color.WHITE,.43f),blend(p.primary,Color.BLACK,.22f),blend(p.primary,Color.WHITE,.67f),blend(p.primary,Color.WHITE,.2f),blend(p.primary,Color.BLACK,.1f),blend(p.primary,Color.WHITE,.54f),blend(p.primary,Color.BLACK,.35f))
    }
}
