package com.example.websitetopk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.ceil

/** Native chart surface. Exact values are also visible through accessible legend / data list. */
class DashboardChart(context:Context, private val labels:JSONArray, private val series:List<JSONObject>,
                     private val mode:String, private val accent:Int, private val ink:Int, private val muted:Int):View(context) {
    companion object {
        // Alternating light/dark gold shades preserve a clear distinction between series.
        val palette=intArrayOf(0xffb77912.toInt(),0xffe8b84c.toInt(),0xff805012.toInt(),0xfff5d783.toInt(),0xffcb8d27.toInt(),0xff9a650e.toInt(),0xffeabf70.toInt(),0xff6f460b.toInt())
    }
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{typeface=Typeface.create("sans-serif",Typeface.NORMAL)}
    private val scale=resources.displayMetrics.density
    private fun d(v:Float)=v*scale
    private val values=series.map{it.optJSONArray("data")?:JSONArray()}
    init {contentDescription="Data chart with ${labels.length()} categories; see data values below";importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES}
    private fun label(c:Canvas,s:String,x:Float,y:Float,size:Float,color:Int,center:Boolean=false){
        p.color=color;p.style=Paint.Style.FILL;p.textSize=size*resources.displayMetrics.scaledDensity;p.textAlign=if(center)Paint.Align.CENTER else Paint.Align.LEFT;c.drawText(s,x,y,p)
    }
    override fun onDraw(canvas:Canvas){
        super.onDraw(canvas)
        val n=labels.length()
        if(n==0||series.isEmpty()){label(canvas,"No chart data",width/2f,height/2f,13f,muted,true);return}
        if(mode=="donut"){
            val a=values[0];val total=(0 until a.length()).sumOf{max(0.0,a.optDouble(it,0.0))}
            if(total<=0){label(canvas,"No chart data",width/2f,height/2f,13f,muted,true);return}
            val radius=min(width,height)*0.40f
            val box=RectF(width/2f-radius,height/2f-radius,width/2f+radius,height/2f+radius)
            var angle=-90f
            for(i in 0 until a.length()){
                val sweep=(max(0.0,a.optDouble(i,0.0))/total*360).toFloat()
                p.style=Paint.Style.FILL;p.color=palette[i%palette.size];canvas.drawArc(box,angle,sweep,true,p);angle+=sweep
            }
            p.color=Color.WHITE;canvas.drawCircle(width/2f,height/2f,radius*0.58f,p)
            label(canvas,"₹"+formatCompact(total),width/2f,height/2f+d(5f),18f,ink,true);return
        }
        val all=values.flatMap{a->(0 until a.length()).map{a.optDouble(it,0.0)}}
        val top=max(1.0,all.maxOrNull()?:1.0)
        val low=min(0.0,all.minOrNull()?:0.0)
        val left=d(58f);val right=width-d(8f);val yTop=d(16f);val yBottom=height-d(35f)
        val span=(top-low).coerceAtLeast(1.0);val plotW=(right-left).coerceAtLeast(1f);val plotH=(yBottom-yTop).coerceAtLeast(1f)
        fun yy(v:Double)=yBottom-((v-low)/span*plotH).toFloat()
        for(i in 0..4){
            val amount=low+span*i/4
            val y=yy(amount);p.color=0xffe2e8f0.toInt();p.strokeWidth=d(1f);canvas.drawLine(left,y,right,y,p)
            label(canvas,"₹"+formatCompact(amount),d(2f),y-d(2f),10f,muted)
        }
        val steps=ceil(n/6.0).toInt().coerceAtLeast(1)
        for(i in 0 until n step steps){val x=left+(i+0.5f)*plotW/n;val text=labels.optString(i);label(canvas,if(text.length>10)text.take(9)+"…" else text,x,height-d(12f),9f,muted,true)}
        if(mode=="line"){
            for((idx,a) in values.withIndex()){
                val path=Path();val points=(0 until n).map{i->(left+(i+0.5f)*plotW/n) to yy(a.optDouble(i,0.0))}
                points.forEachIndexed{i,(x,y)->if(i==0)path.moveTo(x,y) else path.lineTo(x,y)}
                p.style=Paint.Style.STROKE;p.strokeWidth=d(1.8f);p.color=palette[idx%palette.size];canvas.drawPath(path,p)
                p.style=Paint.Style.FILL;points.forEach{(x,y)->canvas.drawCircle(x,y,d(2.8f),p)}
            }
        }else{
            val group=plotW/n
            val barWidth=(group*0.72f/values.size.coerceAtLeast(1)).coerceAtLeast(1f)
            for(i in 0 until n){
                for((j,a) in values.withIndex()){
                    val x=left+i*group+group*0.14f+j*barWidth
                    val y=yy(a.optDouble(i,0.0));val z=yy(0.0)
                    p.color=palette[j%palette.size];p.style=Paint.Style.FILL
                    canvas.drawRoundRect(RectF(x,min(y,z),x+barWidth*0.86f,max(y,z)),d(2f),d(2f),p)
                }
            }
        }
    }
    private fun formatCompact(v:Double):String=when{
        kotlin.math.abs(v)>=100000.0->String.format(java.util.Locale.US,"%.1fL",v/100000)
        kotlin.math.abs(v)>=1000.0->String.format(java.util.Locale.US,"%.1fk",v/1000)
        else->String.format(java.util.Locale.US,"%.0f",v)
    }
}
