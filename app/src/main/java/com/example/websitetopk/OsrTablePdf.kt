package com.example.websitetopk

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.OutputStream
import kotlin.math.max

/** Exports an immutable, already filtered native table; no network or broad storage access. */
internal object OsrTablePdf {
    data class Snapshot(val title:String,val period:String,val headers:List<String>,val rows:List<List<String>>,val note:String="") {
        init {
            require(headers.isNotEmpty() && headers.size <= 80)
            require(rows.isNotEmpty() && rows.size <= 10000){"Select a smaller date range or apply filters (maximum 10,000 rows)."}
            require(rows.all{it.size==headers.size})
        }
    }
    private const val WIDTH=1191
    private const val HEIGHT=842
    private const val MARGIN=30
    private const val TOP=110
    private const val END=786
    private const val NUMBER=52
    private const val MAX_PAGES=500
    private val gold=Color.rgb(160,112,20)
    private val ink=Color.rgb(25,35,48)
    private val border=Color.rgb(220,225,230)
    private val tinted=Color.rgb(248,246,240)
    private val body=TextPaint(Paint.ANTI_ALIAS_FLAG).apply {color=ink;textSize=12f;typeface=Typeface.DEFAULT}
    private val bold=TextPaint(Paint.ANTI_ALIAS_FLAG).apply {color=ink;textSize=12f;typeface=Typeface.DEFAULT_BOLD}
    private fun layout(value:String,width:Int,paint:TextPaint=body)=StaticLayout.Builder.obtain(value,0,value.length,paint,width.coerceAtLeast(1))
        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
    private fun drawLayout(c:Canvas,l:StaticLayout,x:Float,y:Float){
        c.save();c.translate(x,y);l.draw(c);c.restore()
    }
    fun write(snapshot:Snapshot,out:OutputStream){
        val doc=PdfDocument()
        val brush=Paint(Paint.ANTI_ALIAS_FLAG)
        var pageNo=0
        var page:PdfDocument.Page?=null
        var canvas:Canvas?=null
        var y=0
        var tableStart=0
        val groups=OsrTablePdfRules.groups(snapshot.headers.size)
        fun rect(c:Canvas,l:Int,t:Int,r:Int,b:Int,color:Int){
            brush.color=color;brush.style=Paint.Style.FILL;c.drawRect(l.toFloat(),t.toFloat(),r.toFloat(),b.toFloat(),brush)
        }
        fun text(c:Canvas,s:String,x:Float,baseline:Float,size:Float,color:Int,bold:Boolean=false){
            brush.color=color;brush.style=Paint.Style.FILL;brush.textSize=size;brush.typeface=if(bold)Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            c.drawText(s,x,baseline,brush)
        }
        fun finish(){
            val old=page?:return
            text(old.canvas,"OSR  •  Private table export",MARGIN.toFloat(),815f,11f,ink)
            text(old.canvas,"Page "+pageNo,(WIDTH-MARGIN-75).toFloat(),815f,11f,ink)
            doc.finishPage(old);page=null;canvas=null
        }
        try{
            groups.forEachIndexed{groupIndex,columns->
                val available=WIDTH-2*MARGIN-NUMBER
                val widths=columns.mapIndexed{i,_->available/columns.size+(if(i<available%columns.size)1 else 0)}
                val labels=listOf("#")+columns.map{snapshot.headers[it]}
                val allWidths=listOf(NUMBER)+widths
                val headingLayouts=labels.mapIndexed{i,s->layout(s,allWidths[i]-14,bold)}
                val headHeight=max(38,(headingLayouts.maxOfOrNull{it.height}?:0)+14)
                fun begin(){
                    finish()
                    require(pageNo<MAX_PAGES){"PDF would exceed 500 pages. Narrow the table filters and retry."}
                    val fresh=doc.startPage(PdfDocument.PageInfo.Builder(WIDTH,HEIGHT,++pageNo).create())
                    page=fresh;val c=fresh.canvas;canvas=c
                    rect(c,MARGIN,24,WIDTH-MARGIN,64,gold)
                    text(c,snapshot.title.take(110),MARGIN+12f,50f,19f,Color.WHITE,true)
                    text(c,snapshot.period.take(150)+"  •  "+snapshot.rows.size+" records",MARGIN.toFloat(),84f,12f,ink)
                    text(c,"Columns "+(groupIndex+1)+" of "+groups.size,MARGIN.toFloat(),101f,11f,ink)
                    y=TOP
                    if(snapshot.note.isNotBlank()){
                        val n=layout(snapshot.note,WIDTH-2*MARGIN-14)
                        drawLayout(c,n,MARGIN+7f,y+5f);y+=n.height+12
                    }
                    rect(c,MARGIN,y,WIDTH-MARGIN,y+headHeight,tinted)
                    var x=MARGIN
                    headingLayouts.forEachIndexed{i,l->drawLayout(c,l,x+7f,y+7f);x+=allWidths[i]}
                    rect(c,MARGIN,y+headHeight-1,WIDTH-MARGIN,y+headHeight,border)
                    y+=headHeight;tableStart=y
                }
                begin()
                snapshot.rows.forEachIndexed{index,row->
                    if(Thread.currentThread().isInterrupted)throw InterruptedException("PDF export cancelled")
                    val values=columns.mapIndexed{i,col->layout(row[col].ifBlank{"—"},widths[i]-14)}
                    val lines=IntArray(values.size)
                    var continued=false
                    do{
                        if(END-y<36)begin()
                        val room=END-y-14
                        val ends=values.mapIndexed{i,l->
                            var end=lines[i]
                            val startTop=if(end<l.lineCount)l.getLineTop(end) else l.height
                            while(end<l.lineCount&&l.getLineBottom(end)-startTop<=room)end++
                            end
                        }
                        if(ends.indices.none{ends[it]>lines[it]}){
                            if(y==tableStart)throw IllegalArgumentException("A table cell is too large to export.")
                            begin();continue
                        }
                        val partHeights=values.mapIndexed{i,l->if(ends[i]>lines[i])l.getLineBottom(ends[i]-1)-l.getLineTop(lines[i]) else 0}
                        val h=max(32,(partHeights.maxOrNull()?:0)+14)
                        val c=checkNotNull(canvas)
                        if(index%2==1)rect(c,MARGIN,y,WIDTH-MARGIN,y+h,tinted)
                        text(c,if(continued)"↪ "+(index+1) else (index+1).toString(),MARGIN+7f,y+19f,11f,ink,true)
                        var x=MARGIN+NUMBER
                        values.forEachIndexed{i,l->
                            if(ends[i]>lines[i]){
                                val startTop=l.getLineTop(lines[i])
                                c.save();c.clipRect(x+7,y+7,x+widths[i]-7,y+7+partHeights[i])
                                drawLayout(c,l,x+7f,(y+7-startTop).toFloat());c.restore()
                            }
                            x+=widths[i]
                        }
                        rect(c,MARGIN,y+h-1,WIDTH-MARGIN,y+h,border);y+=h
                        ends.forEachIndexed{i,e->lines[i]=e}
                        continued=true
                        if(values.indices.any{lines[it]<values[it].lineCount})begin()
                    }while(values.indices.any{lines[it]<values[it].lineCount})
                }
                finish()
            }
            doc.writeTo(out)
        }finally{
            if(page!=null)finish()
            doc.close()
        }
    }
}
