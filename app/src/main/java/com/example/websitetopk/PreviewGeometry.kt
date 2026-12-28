package com.example.websitetopk
import kotlin.math.roundToInt

/** Fit an original-aspect page inside the fixed viewer, never stretch or scroll horizontally. */
internal object PreviewGeometry {
    data class Size(val width:Int,val height:Int)
    fun fit(viewWidth:Int,viewHeight:Int,ratio:Double,zoom:Double=1.0):Size{
        require(viewWidth>0&&viewHeight>0&&ratio.isFinite()&&ratio>0&&zoom.isFinite()&&zoom>0)
        val fitWidth=minOf(viewWidth.toDouble(),viewHeight/ratio)
        val width=minOf(viewWidth.toDouble(),fitWidth*zoom,16000.0/ratio).coerceAtLeast(1.0)
        return Size(width.roundToInt().coerceIn(1,viewWidth),(width*ratio).roundToInt().coerceIn(1,16000))
    }
}
