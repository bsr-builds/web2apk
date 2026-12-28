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
        val vertical=direction==Direction.VERTICAL
        val rawWidth=if(vertical)sizes.maxOf{it.width}.toLong() else sizes.sumOf{it.width.toLong()}
        val rawHeight=if(vertical)sizes.sumOf{it.height.toLong()} else sizes.maxOf{it.height}.toLong()
        val scale=minOf(1.0,maxEdge.toDouble()/rawWidth,maxEdge.toDouble()/rawHeight,
            sqrt(maxPixels.toDouble()/rawWidth.toDouble()/rawHeight.toDouble()))
        val resized=sizes.map{Size(floor(it.width*scale).toInt().coerceAtLeast(1),floor(it.height*scale).toInt().coerceAtLeast(1))}
        val width=if(vertical)resized.maxOf{it.width} else resized.sumOf{it.width}
        val height=if(vertical)resized.sumOf{it.height} else resized.maxOf{it.height}
        require(width<=maxEdge&&height<=maxEdge&&width.toLong()*height<=maxPixels){"Combined layout is too large. Merge fewer files."}
        var offset=0
        val spots=resized.map{size->
            val spot=if(vertical)Placement((width-size.width)/2,offset,size.width,size.height)
            else Placement(offset,(height-size.height)/2,size.width,size.height)
            offset+=if(vertical)size.height else size.width
            spot
        }
        return Strip(width,height,spots)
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
