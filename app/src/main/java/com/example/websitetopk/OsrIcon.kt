package com.example.websitetopk

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Small, resolution-independent 24dp outline icons for the native dashboard. */
class OsrIcon(private val name:String, color:Int, private val sizePx:Int):Drawable() {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        this.color=color;style=Paint.Style.STROKE;strokeWidth=1.65f
        strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
    }
    override fun draw(canvas:Canvas) {
        val b=bounds
        val side=minOf(b.width(),b.height()).toFloat()
        if(side<=0)return
        val save=canvas.save()
        canvas.translate(b.exactCenterX()-side/2,b.exactCenterY()-side/2)
        canvas.scale(side/24f,side/24f)
        fun line(x:Float,y:Float,x2:Float,y2:Float)=canvas.drawLine(x,y,x2,y2,pen)
        fun rect(l:Float,t:Float,r:Float,bt:Float,rad:Float=1.5f)=canvas.drawRoundRect(l,t,r,bt,rad,rad,pen)
        fun path(vararg xy:Float){
            val p=Path();p.moveTo(xy[0],xy[1]);for(i in 2 until xy.size step 2)p.lineTo(xy[i],xy[i+1])
            canvas.drawPath(p,pen)
        }
        when(name){
            "eye","eye_off"->{
                val shape=Path().apply{moveTo(2f,12f);cubicTo(7f,4f,17f,4f,22f,12f);cubicTo(17f,20f,7f,20f,2f,12f);close()}
                canvas.drawPath(shape,pen);canvas.drawCircle(12f,12f,3f,pen)
                if(name=="eye_off")line(4f,4f,20f,20f)
            }
            "file","pdf"->{path(6f,3f,14f,3f,20f,9f,20f,21f,6f,21f,6f,3f);path(14f,3f,14f,9f,20f,9f);line(9f,13f,17f,13f);line(9f,17f,17f,17f)}
            "image"->{rect(3f,4f,21f,20f,2f);canvas.drawCircle(8f,9f,2f,pen);path(4f,18f,10f,12f,14f,16f,17f,11f,20f,15f)}
            "info"->{canvas.drawCircle(12f,12f,9f,pen);line(12f,11f,12f,17f);canvas.drawCircle(12f,7f,.6f,pen)}
            "filter"->{path(3f,4f,21f,4f,14f,12f,14f,20f,10f,17f,10f,12f,3f,4f)}
            "calendar"->{rect(4f,5f,20f,21f);line(4f,10f,20f,10f);line(8f,3f,8f,7f);line(16f,3f,16f,7f)}
            "save"->{path(4f,3f,17f,3f,21f,7f,21f,21f,3f,21f,3f,3f,4f,3f);rect(7f,3f,16f,10f,0.5f);rect(7f,14f,17f,21f,0.5f)}
            "sun"->{canvas.drawCircle(12f,12f,4f,pen);for(i in 0..7){val a=i*Math.PI/4;line((12+7*kotlin.math.cos(a)).toFloat(),(12+7*kotlin.math.sin(a)).toFloat(),(12+10*kotlin.math.cos(a)).toFloat(),(12+10*kotlin.math.sin(a)).toFloat())}}
            "moon"->{val shape=Path().apply{moveTo(20f,15f);cubicTo(12f,17f,7f,9f,10f,3.5f);cubicTo(2f,5f,0.5f,14f,6f,19f);cubicTo(11f,24f,18f,21f,20f,15f);close()};canvas.drawPath(shape,pen)}
            "settings"->{canvas.drawCircle(12f,12f,4f,pen);canvas.drawCircle(12f,12f,8f,pen);for(i in 0..7){val a=i*Math.PI/4;line((12+8*kotlin.math.cos(a)).toFloat(),(12+8*kotlin.math.sin(a)).toFloat(),(12+11*kotlin.math.cos(a)).toFloat(),(12+11*kotlin.math.sin(a)).toFloat())}}
            "menu"->{for(y in listOf(6f,12f,18f))line(4f,y,20f,y)}
            "orders"->{rect(5f,3f,19f,21f);for(y in listOf(8f,12f,16f)){line(8f,y,10f,y);line(12f,y,16f,y)}}
            "gift"->{rect(3f,9f,21f,13f,1f);rect(5f,13f,19f,21f);line(12f,9f,12f,21f);canvas.drawOval(6f,3f,12f,9f,pen);canvas.drawOval(12f,3f,18f,9f,pen)}
            "bank"->{path(3f,9f,12f,3f,21f,9f,3f,9f);for(x in listOf(6f,12f,18f))line(x,12f,x,18f);line(3f,21f,21f,21f)}
            "card"->{rect(3f,5f,21f,19f,2f);line(3f,10f,21f,10f);line(6f,15f,10f,15f)}
            "clock"->{canvas.drawCircle(12f,12f,9f,pen);path(12f,6f,12f,12f,16f,14f)}
            "box"->{path(3f,7f,12f,3f,21f,7f,21f,17f,12f,21f,3f,17f,3f,7f,12f,11f,21f,7f);line(12f,11f,12f,21f)}
            "trend"->{path(3f,18f,9f,12f,13f,15f,21f,6f);path(15f,6f,21f,6f,21f,12f)}
            "money"->{canvas.drawCircle(12f,12f,9f,pen);line(8f,8f,16f,8f);line(8f,11f,16f,11f);path(12f,8f,14f,10f,14f,12f,12f,14f,8f,14f,15f,19f)}
            "logout"->{path(12f,4f,5f,4f,5f,20f,12f,20f);line(10f,12f,21f,12f);path(17f,8f,21f,12f,17f,16f)}
            "refresh"->{canvas.drawArc(4f,4f,20f,20f,30f,295f,false,pen);path(20f,3f,20f,9f,14f,9f)}
            "plus"->{line(12f,5f,12f,19f);line(5f,12f,19f,12f)}
            "copy"->{path(15f,3f,5f,3f,5f,17f);rect(9f,7f,21f,21f,2f)}
            "edit"->{path(4f,20f,5f,14f,16f,3f,21f,8f,10f,19f,4f,20f);line(14f,5f,19f,10f)}
            else->canvas.drawCircle(12f,12f,7f,pen)
        }
        canvas.restoreToCount(save)
    }
    override fun getIntrinsicWidth()=sizePx
    override fun getIntrinsicHeight()=sizePx
    override fun setAlpha(alpha:Int){pen.alpha=alpha;invalidateSelf()}
    override fun setColorFilter(colorFilter:ColorFilter?){pen.colorFilter=colorFilter;invalidateSelf()}
    @Deprecated("Deprecated in Android") override fun getOpacity()=PixelFormat.TRANSLUCENT
}
