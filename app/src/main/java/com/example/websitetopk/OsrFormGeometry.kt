package com.example.websitetopk

/** Pixel-space geometry for the rounded form card's safe viewport. No mutable padding. */
internal object OsrFormGeometry {
    data class Bounds(val left:Int,val top:Int,val right:Int,val bottom:Int){
        val width get()=right-left
        val height get()=bottom-top
        val valid get()=width>0&&height>0
        fun intersect(other:Bounds):Bounds? {
            val result=Bounds(maxOf(left,other.left),maxOf(top,other.top),minOf(right,other.right),minOf(bottom,other.bottom))
            return result.takeIf{it.valid}
        }
    }
    data class Edges(val left:Int=0,val top:Int=0,val right:Int=0,val bottom:Int=0){
        fun apply(bounds:Bounds)=Bounds(bounds.left+left,bounds.top+top,bounds.right-right,bounds.bottom-bottom)
    }
    data class Plan(val left:Int,val top:Int,val width:Int,val height:Int,val hideHeader:Boolean,val inlineFooter:Boolean)
    fun plan(root:Bounds,visibleFrame:Bounds?,windowBounds:Bounds?,occlusion:Edges,density:Float):Plan? {
        if(!root.valid)return null
        fun dp(v:Int)=(v*density).toInt().coerceAtLeast(1)
        // Both sources are absolute screen coordinates. Intersect, never subtract
        // IME twice if adjustResize has already shrunk the root.
        var safe=root
        visibleFrame?.takeIf{it.valid}?.let{safe=safe.intersect(it)?:safe}
        windowBounds?.takeIf{it.valid}?.let{bounds->
            val inset=occlusion.apply(bounds)
            if(inset.valid)safe=safe.intersect(inset)?:safe
        }
        val width=minOf(dp(620),(safe.width-dp(24)).coerceAtLeast(1))
        val height=minOf(dp(850),if(safe.height<dp(260))(safe.height-dp(8)).coerceAtLeast(1) else (safe.height*0.90f).toInt().coerceAtLeast(1))
        // Very short landscape/split-screen viewports need the controls at the
        // end of the scroll instead of consuming the entire editable area.
        return Plan(safe.left-root.left+(safe.width-width)/2,safe.top-root.top+(safe.height-height)/2,
            width,height,height<dp(216),height<dp(144))
    }
    data class VerticalRange(val top:Int,val bottom:Int)
    /** Reveal the whole field when it fits; otherwise the currently focused caret rectangle. */
    fun revealRange(fieldHeight:Int,viewportHeight:Int,focusTop:Int,focusBottom:Int,gap:Int):VerticalRange {
        val margin=gap.coerceIn(0,(viewportHeight/4).coerceAtLeast(0))
        if(fieldHeight+margin*2<=viewportHeight)return VerticalRange(-margin,fieldHeight+margin)
        val top=focusTop.coerceIn(0,fieldHeight.coerceAtLeast(0))
        val bottom=focusBottom.coerceIn(top,fieldHeight.coerceAtLeast(top))
        val maxSpan=(viewportHeight-margin*2).coerceAtLeast(1)
        return VerticalRange((bottom-minOf(bottom-top,maxSpan))-margin,bottom+margin)
    }
}
