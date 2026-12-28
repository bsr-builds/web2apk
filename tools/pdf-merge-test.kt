package com.example.websitetopk

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

fun main(args:Array<String>){
    val folder=File(args[0]).apply{mkdirs()}
    val colors=listOf(Color.RED,Color.GREEN,Color.BLUE,Color.YELLOW,Color.CYAN,Color.MAGENTA)
    for(count in listOf(2,3,4,6,30)){
        val sources=List(count){i->AttachmentLayout.Size(600+i%3*100,800+i%2*200)}
        val groups=sources.chunked(3)
        for(direction in AttachmentLayout.Direction.entries){
            val layouts=if(direction==AttachmentLayout.Direction.VERTICAL) AttachmentLayout.verticalSheets(groups,2400,4_000_000L)
                else groups.map{AttachmentLayout.plan(it,direction,2400,4_000_000L)}
            var visited=0
            val target=File(folder,"merge-$count-${direction.name}.pdf")
            target.outputStream().use{out->
                JpegPdfWriter(out,layouts,25L*1024*1024).write{sheet,slot,spot->
                    check(sheet*3+slot==visited)
                    val bitmap=BufferedImage(spot.width,spot.height,BufferedImage.TYPE_INT_RGB)
                    val g=bitmap.createGraphics()
                    g.color=colors[visited%colors.size];g.fillRect(0,0,spot.width,spot.height);g.dispose()
                    visited++
                    val bytes=ByteArrayOutputStream()
                    check(ImageIO.write(bitmap,"JPEG",bytes))
                    JpegPdfWriter.Image(spot.width,spot.height,bytes.toByteArray())
                }
            }
            check(visited==count)
            check(target.length() in 1..25L*1024*1024)
            val result=runCatching{JpegPdfWriter(ByteArrayOutputStream(),layouts,20).write{_,_,_->error("Should exceed budget before rendering")}}
            check(result.isFailure)
        }
    }
    println("2, 3, 4, 6, and 30 ordered pages; vertical and horizontal PDF writer tests passed")
}
