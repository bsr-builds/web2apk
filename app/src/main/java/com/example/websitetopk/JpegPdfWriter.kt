package com.example.websitetopk

import java.io.OutputStream
import java.util.Locale

/** Small PDF writer for raster visual merges. Writes each RGB JPEG exactly once. */
internal class JpegPdfWriter(
    private val out:OutputStream,
    private val sheets:List<AttachmentLayout.Strip>,
    private val maxBytes:Long
){
    data class Image(val width:Int,val height:Int,val jpeg:ByteArray)
    private val totalObjects=2+sheets.sumOf{2+it.placements.size}
    private val offsets=LongArray(totalObjects+1)
    private var position=0L
    private fun bytes(value:ByteArray){
        check(!Thread.currentThread().isInterrupted){"Merge cancelled."}
        require(position+value.size<=maxBytes){"Merged PDF exceeds 25 MB."}
        out.write(value);position+=value.size
    }
    private fun ascii(value:String)=bytes(value.toByteArray(Charsets.US_ASCII))
    private fun begin(id:Int){check(offsets[id]==0L);offsets[id]=position;ascii("$id 0 obj\n")}
    private fun end(){ascii("endobj\n")}
    private fun obj(id:Int,value:String){begin(id);ascii("$value\n");end()}
    private fun stream(id:Int,dictionary:String,payload:ByteArray){
        begin(id);ascii("<< $dictionary /Length ${payload.size} >>\nstream\n")
        bytes(payload);ascii("\nendstream\n");end()
    }
    private fun format(value:Double)=String.format(Locale.ROOT,"%.4f",value)
    fun write(render:(sheet:Int,slot:Int,spot:AttachmentLayout.Placement)->Image){
        require(sheets.isNotEmpty()&&sheets.all{it.placements.isNotEmpty()})
        ascii("%PDF-1.4\n")
        bytes(byteArrayOf(37,-30,-29,-49,-45,10))
        obj(1,"<< /Type /Catalog /Pages 2 0 R >>")
        var id=3
        val pageIds=sheets.map{sheet->id.also{id+=2+sheet.placements.size}}
        obj(2,"<< /Type /Pages /Count ${sheets.size} /Kids [${pageIds.joinToString(" "){"$it 0 R"}}] >>")
        sheets.forEachIndexed{sheetIndex,sheet->
            val pageId=pageIds[sheetIndex]
            val contentId=pageId+1
            val imageIds=sheet.placements.indices.map{pageId+2+it}
            val resources=imageIds.mapIndexed{i,n->"/Im$i $n 0 R"}.joinToString(" ")
            obj(pageId,"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${sheet.width} ${sheet.height}] /Resources << /XObject << $resources >> >> /Contents $contentId 0 R >>")
            val drawing=StringBuilder("1 1 1 rg 0 0 ${sheet.width} ${sheet.height} re f\n")
            sheet.placements.forEachIndexed{slot,spot->
                val img=render(sheetIndex,slot,spot)
                require(img.width>0&&img.height>0&&img.jpeg.size>2)
                stream(imageIds[slot],"/Type /XObject /Subtype /Image /Width ${img.width} /Height ${img.height} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode",img.jpeg)
                val scale=minOf(spot.width.toDouble()/img.width,spot.height.toDouble()/img.height)
                val width=img.width*scale;val height=img.height*scale
                val left=spot.left+(spot.width-width)/2
                val bottom=sheet.height-spot.top-(spot.height+height)/2
                drawing.append("q ${format(width)} 0 0 ${format(height)} ${format(left)} ${format(bottom)} cm /Im$slot Do Q\n")
            }
            stream(contentId,"",drawing.toString().toByteArray(Charsets.US_ASCII))
        }
        val xref=position
        ascii("xref\n0 ${offsets.size}\n0000000000 65535 f \n")
        offsets.drop(1).forEach{offset->check(offset>0);ascii(String.format(Locale.ROOT,"%010d 00000 n \n",offset))}
        ascii("trailer\n<< /Size ${offsets.size} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }
}
