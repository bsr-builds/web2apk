package com.example.websitetopk

import kotlin.math.floor
import kotlin.math.sqrt

/** Calculates the same ordered, aspect-ratio-preserving strip for images and PDF sheets. */
internal object AttachmentLayout {
    enum class Direction { VERTICAL, HORIZONTAL }
    data class Size(val width:Int,val height:Int)
    data class Placement(val left:Int,val top:Int,val width:Int,val height:Int)
    data class Strip(val width:Int,val height:Int,val placements:List<Placement>)
    fun plan(sizes:List<Size>,direction:Direction,maxEdge:Int,maxPixels:Long):Strip {
        require(sizes.isNotEmpty()&&sizes.all{it.width>0&&it.height>0}){"File has an invalid page or image size."}
        require(maxEdge>0&&maxPixels>0)
        if(direction==Direction.VERTICAL){
            return verticalSheets(listOf(sizes),maxEdge,maxPixels).single()
        }
        val rawWidth=sizes.sumOf{it.width.toLong()}
        val rawHeight=sizes.maxOf{it.height}.toLong()
        val scale=minOf(1.0,maxEdge.toDouble()/rawWidth,maxEdge.toDouble()/rawHeight,
            sqrt(maxPixels.toDouble()/rawWidth.toDouble()/rawHeight.toDouble()))
        val resized=sizes.map{Size(floor(it.width*scale).toInt().coerceAtLeast(1),floor(it.height*scale).toInt().coerceAtLeast(1))}
        val width=resized.sumOf{it.width}
        val height=resized.maxOf{it.height}
        require(width<=maxEdge&&height<=maxEdge&&width.toLong()*height<=maxPixels){"Combined layout is too large. Merge fewer files."}
        var offset=0
        val spots=resized.map{size->Placement(offset,(height-size.height)/2,size.width,size.height).also{offset+=size.width}}
        return Strip(width,height,spots)
    }
    /** A common output width on every vertical strip/sheet, with proportional height for every source. */
    fun verticalSheets(groups:List<List<Size>>,maxEdge:Int,maxPixels:Long):List<Strip>{
        require(groups.isNotEmpty()&&groups.all{it.isNotEmpty()&&it.all{size->size.width>0&&size.height>0}}){"Invalid page dimensions."}
        require(maxEdge>0&&maxPixels>0)
        val nominalWidth=groups.flatten().maxOf{it.width}
        val tallestRatio=groups.maxOf{g->g.sumOf{it.height.toDouble()/it.width}}
        var width=floor(minOf(nominalWidth.toDouble(),maxEdge.toDouble(),maxEdge/tallestRatio,
            sqrt(maxPixels.toDouble()/tallestRatio))).toInt().coerceAtLeast(1)
        fun height(s:Size,w:Int)=floor(s.height.toDouble()*w/s.width).toLong().coerceAtLeast(1)
        fun valid(w:Int)=groups.all{g->val h=g.sumOf{height(it,w)};h<=maxEdge&&h*w<=maxPixels}
        while(width>1&&!valid(width))width--
        require(valid(width)){"Combined layout is too large. Merge fewer files."}
        return groups.map{group->
            var offset=0
            val spots=group.map{size->
                val h=height(size,width).toInt()
                Placement(0,offset,width,h).also{offset+=h}
            }
            Strip(width,offset,spots)
        }
    }
    fun <T> append(current:List<T>,incoming:List<T>,limit:Int):List<T> {
        val combined=(current+incoming).distinct()
        require(combined.size<=limit){"Select up to $limit files per attachment field."}
        return combined
    }
    fun <T> move(items:List<T>,index:Int,step:Int):List<T> {
        val to=index+step
        if(index !in items.indices||to !in items.indices)return items
        return items.toMutableList().apply{val item=removeAt(index);add(to,item)}
    }
}
