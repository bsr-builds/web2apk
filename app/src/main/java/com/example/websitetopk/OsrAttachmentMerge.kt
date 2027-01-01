package com.example.websitetopk

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.sqrt

/** Local-only preparation. Never rewrites original documents or uploads anything. */
internal object OsrAttachmentMerge {
    const val MAX_FILES=40
    const val MAX_BYTES=25L*1024L*1024L
    private const val MAX_IMAGE_PIXELS=12_000_000L
    private const val MAX_DECODE_PIXELS=8_000_000L
    private const val MAX_IMAGE_EDGE=16000
    private const val MAX_PDF_PAGES=30
    const val PDF_PAGES_PER_SHEET=3
    private val mimeExtensions=mapOf("application/pdf" to "pdf","image/jpeg" to "jpg","image/png" to "png","image/gif" to "gif")
    data class UploadInfo(val name:String,val mime:String)
    private fun root(context:Context)=File(context.cacheDir,"osr-attachment-merges")
    private fun ownedFile(context:Context,uri:Uri):File? {
        if(uri.scheme!="file")return null
        val file=File(uri.path?:error("Invalid temporary file.")).canonicalFile
        val parent=file.parentFile?:error("Invalid temporary file.")
        require(parent.parentFile==root(context).canonicalFile&&file.name.matches(Regex("merged-(vertical|horizontal)\\.(jpg|pdf)"))){
            "Invalid temporary attachment."
        }
        return file
    }
    fun delete(context:Context,uri:Uri) {
        runCatching{ownedFile(context,uri)?.parentFile?.deleteRecursively()}
    }
    fun prune(context:Context) {
        val cutoff=System.currentTimeMillis()-24L*60*60*1000
        root(context).listFiles()?.filter{it.lastModified() in 1..cutoff}?.forEach{runCatching{it.deleteRecursively()}}
    }
    private fun input(context:Context,uri:Uri)=if(uri.scheme=="file"){
        ownedFile(context,uri)?.inputStream()?:error("Cannot open temporary attachment.")
    }else{
        require(uri.scheme=="content"){"Choose a document from your phone."}
        context.contentResolver.openInputStream(uri)?:error("Cannot open selected file.")
    }
    fun uploadInfo(activity:Activity,uri:Uri,field:String):UploadInfo {
        val file=ownedFile(activity,uri)
        val raw=file?.name?:OsrAttachmentPreview.displayName(activity,uri)
        val declared=if(file!=null)if(file.extension=="pdf")"application/pdf" else "image/jpeg"
        else runCatching{activity.contentResolver.getType(uri)}.getOrNull()?.lowercase(Locale.ROOT)
        val ext=OsrAttachmentNames.extension(raw)
        val inferred=when(ext){"pdf"->"application/pdf";"jpeg","jpg"->"image/jpeg";"png"->"image/png";"gif"->"image/gif";else->null}
        val type=declared?.takeIf{it in mimeExtensions}?:if(declared.isNullOrBlank()||declared=="application/octet-stream")inferred else null
        require(type!=null){"Upload JPG, PNG, GIF or PDF files. Other images can be merged to JPG first."}
        require(if(field in setOf("pdfs","statement_file"))type=="application/pdf" else type.startsWith("image/")){
            if(field in setOf("pdfs","statement_file"))"Choose PDF documents for PDF Files." else "Choose images for Screenshots."
        }
        val targetExt=if(type=="image/jpeg"&&ext=="jpeg")"jpeg" else mimeExtensions.getValue(type)
        val basename=raw.substringBeforeLast('.',raw).replace(Regex("[^A-Za-z0-9._-]"),"_").take(110).ifBlank{"attachment"}
        return UploadInfo("$basename.$targetExt",type)
    }
    fun openUpload(context:Context,uri:Uri)=input(context,uri)
    private fun interrupted(){if(Thread.currentThread().isInterrupted)error("Merge cancelled.")}
    private fun copyInputs(context:Context,uris:List<Uri>,folder:File):List<File>{
        var total=0L
        return uris.mapIndexed{index,uri->
            interrupted()
            File(folder,"input-$index").also{file->
                input(context,uri).use{source->file.outputStream().use{out->
                    val buffer=ByteArray(65536)
                    var bytes=0L
                    while(true){interrupted();val n=source.read(buffer);if(n<0)break
                        bytes+=n;total+=n;require(total<=MAX_BYTES){"Merge inputs exceed 25 MB. Select fewer files."}
                        out.write(buffer,0,n)
                    }
                    require(bytes>0){"Selected file is empty."}
                }}
            }
        }
    }
    private data class ImageSource(val file:File,val width:Int,val height:Int,val orientation:Int){
        val swaps get()=orientation in 5..8
        fun size()=AttachmentLayout.Size(if(swaps)height else width,if(swaps)width else height)
    }
    private fun imageSource(file:File):ImageSource {
        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.absolutePath,opts)
        require(opts.outWidth>0&&opts.outHeight>0){"Unsupported or damaged screenshot."}
        val orientation=runCatching{ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)}.getOrDefault(1)
        return ImageSource(file,opts.outWidth,opts.outHeight,orientation)
    }
    private fun decode(source:ImageSource,placement:AttachmentLayout.Placement):Bitmap{
        val targetW=if(source.swaps)placement.height else placement.width
        val targetH=if(source.swaps)placement.width else placement.height
        var sample=1
        while(sample<(1 shl 29) &&
            ((source.width/(sample*2)>=targetW&&source.height/(sample*2)>=targetH)||
                (source.width.toLong()/sample)*(source.height.toLong()/sample)>MAX_DECODE_PIXELS))sample*=2
        val bitmap=BitmapFactory.decodeFile(source.file.absolutePath,BitmapFactory.Options().apply{
            inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888;inScaled=false
        })?:error("Cannot decode screenshot.")
        val matrix=Matrix()
        when(source.orientation){
            2->matrix.setScale(-1f,1f)
            3->matrix.setRotate(180f)
            4->matrix.setScale(1f,-1f)
            5->{matrix.setRotate(90f);matrix.postScale(-1f,1f)}
            6->matrix.setRotate(90f)
            7->{matrix.setRotate(-90f);matrix.postScale(-1f,1f)}
            8->matrix.setRotate(-90f)
        }
        if(matrix.isIdentity)return bitmap
        try{
            val rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,matrix,true)
            if(rotated!==bitmap)bitmap.recycle()
            return rotated
        }catch(t:Throwable){bitmap.recycle();throw t}
    }
    private fun mergeImages(inputs:List<File>,output:File,direction:AttachmentLayout.Direction){
        val sources=inputs.map{interrupted();imageSource(it)}
        val layout=AttachmentLayout.plan(sources.map{it.size()},direction,MAX_IMAGE_EDGE,MAX_IMAGE_PIXELS)
        val merged=Bitmap.createBitmap(layout.width,layout.height,Bitmap.Config.ARGB_8888)
        try{
            val canvas=Canvas(merged);canvas.drawColor(Color.WHITE)
            val paint=Paint(Paint.FILTER_BITMAP_FLAG)
            sources.zip(layout.placements).forEach{(source,spot)->
                interrupted()
                val bitmap=decode(source,spot)
                try{val ratio=minOf(spot.width.toFloat()/bitmap.width,spot.height.toFloat()/bitmap.height)
                    val w=bitmap.width*ratio;val h=bitmap.height*ratio
                    val left=spot.left+(spot.width-w)/2f;val top=spot.top+(spot.height-h)/2f
                    canvas.drawBitmap(bitmap,null,android.graphics.RectF(left,top,left+w,top+h),paint)}
                finally{bitmap.recycle()}
            }
            output.outputStream().use{out->require(merged.compress(Bitmap.CompressFormat.JPEG,94,out)){"Cannot save merged screenshot."}}
        }finally{merged.recycle()}
    }
    private fun openPdf(file:File):PdfRenderer{
        val fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
        try{return PdfRenderer(fd)}catch(t:Throwable){fd.close();throw t}
    }
    private data class PdfPage(val file:File,val index:Int,val width:Int,val height:Int)
    private fun renderJpeg(source:PdfPage,spot:AttachmentLayout.Placement,budget:Int,pixelBudget:Double):JpegPdfWriter.Image{
        var scale=minOf(2.0,sqrt(pixelBudget/spot.width/spot.height),2000.0/maxOf(spot.width,spot.height))
        repeat(8){
            interrupted()
            val width=floor(spot.width*scale).toInt().coerceAtLeast(1)
            val height=floor(spot.height*scale).toInt().coerceAtLeast(1)
            val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            try{
                bitmap.eraseColor(Color.WHITE)
                openPdf(source.file).use{pdf->pdf.openPage(source.index).use{src->
                    val uniform=minOf(width.toFloat()/src.width,height.toFloat()/src.height)
                    val transform=Matrix().apply{setScale(uniform,uniform);postTranslate((width-src.width*uniform)/2f,(height-src.height*uniform)/2f)}
                    src.render(bitmap,null,transform,PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                }}
                for(quality in listOf(94,86,76,65)){
                    interrupted()
                    val bytes=ByteArrayOutputStream()
                    require(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,bytes)){"Cannot encode merged PDF page."}
                    if(bytes.size()<=budget)return JpegPdfWriter.Image(width,height,bytes.toByteArray())
                }
            }finally{bitmap.recycle()}
            scale*=0.75
        }
        error("PDF page is too large to merge within 25 MB.")
    }
    private fun mergePdfs(inputs:List<File>,output:File,direction:AttachmentLayout.Direction){
        // Stream compressed images into a single PDF rather than retaining rasterized
        // page canvases until writeTo(). This bounds output size and peak memory.
        val pages=mutableListOf<PdfPage>()
        inputs.forEachIndexed{index,file->
            interrupted()
            try{openPdf(file).use{pdf->
                require(pdf.pageCount>0){"PDF ${index+1} has no pages."}
                require(pages.size+pdf.pageCount<=MAX_PDF_PAGES){"Selected PDFs contain more than 30 pages in total."}
                for(i in 0 until pdf.pageCount){interrupted();pdf.openPage(i).use{page->pages.add(PdfPage(file,i,page.width,page.height))}}
            }}catch(e:SecurityException){throw IllegalArgumentException("PDF ${index+1} is password protected.",e)}
            catch(e:java.io.IOException){throw IllegalArgumentException("Cannot open PDF ${index+1}. Check that the file is complete.",e)}
        }
        val groups=pages.chunked(PDF_PAGES_PER_SHEET)
        val sizes=groups.map{group->group.map{AttachmentLayout.Size(it.width,it.height)}}
        val layouts=if(direction==AttachmentLayout.Direction.VERTICAL) AttachmentLayout.verticalSheets(sizes,2400,4_000_000L)
            else sizes.map{AttachmentLayout.plan(it,direction,2400,4_000_000L)}
        val byteBudget=((MAX_BYTES-256*1024)/pages.size).toInt()
        output.outputStream().buffered().use{out->
            JpegPdfWriter(out,layouts,MAX_BYTES).write{sheet,slot,spot->
                renderJpeg(groups[sheet][slot],spot,byteBudget,minOf(3_000_000.0,30_000_000.0/pages.size))
            }
        }
        // Never replace selected originals with a malformed or incomplete result.
        openPdf(output).use{pdf->require(pdf.pageCount==groups.size){"Merged PDF could not be verified."}}
    }
    fun merge(context:Context,field:String,uris:List<Uri>,direction:AttachmentLayout.Direction):Uri{
        require(uris.size in 2..MAX_FILES){"Choose at least 2 files to merge."}
        val pdf=field in setOf("pdfs","statement_file")
        require(field in setOf("screenshots","payment_screenshots","pdfs")){"Unsupported attachment field."}
        val folder=File(root(context),UUID.randomUUID().toString())
        require(folder.mkdirs()){"Cannot create temporary attachment."}
        try{
            val inputs=copyInputs(context,uris,folder)
            val output=File(folder,"merged-"+direction.name.lowercase(Locale.ROOT)+if(pdf)".pdf" else ".jpg")
            if(pdf)mergePdfs(inputs,output,direction)else mergeImages(inputs,output,direction)
            require(output.length() in 1L..MAX_BYTES){"Merged file exceeds 25 MB. Merge fewer files."}
            inputs.forEach{it.delete()}
            return Uri.fromFile(output)
        }catch(t:Throwable){
            folder.deleteRecursively()
            if(t is OutOfMemoryError)throw IllegalArgumentException("Not enough memory. Merge a smaller group of files.",t)
            throw t
        }
    }
}
