package com.example.websitetopk

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.*
import android.widget.*
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.*

/** Read-only in-app viewer. Neither the uploaded file nor the original URI is modified. */
internal class OsrAttachmentPreview(
    private val activity:Activity,
    private val accent:Int,
    private val font:android.graphics.Typeface
){
    companion object{
        private const val MAX_BYTES=64L*1024*1024
        private val driveId=Regex("[A-Za-z0-9_-]{8,200}")
        private val linkHosts=setOf("drive.google.com","docs.google.com")
        fun isDriveLink(link:String):Boolean=runCatching{
            val u=Uri.parse(link)
            u.scheme=="https"&&u.host in linkHosts&&u.userInfo==null&&u.port in listOf(-1,443)&&extractId(u)!=null
        }.getOrDefault(false)
        private fun extractId(u:Uri):String?{
            val id=u.getQueryParameter("id")?:u.pathSegments.let{parts->
                val i=parts.indexOf("d");if(i>=0)parts.getOrNull(i+1)else null
            }
            return id?.takeIf{driveId.matches(it)}
        }
        fun displayName(activity:Activity,uri:Uri):String=runCatching{
            activity.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
                if(it.moveToFirst())it.getString(0)else null
            }?.take(160)
        }.getOrNull()?.takeIf{it.isNotBlank()}?:uri.lastPathSegment?.substringAfterLast('/')?.take(160)?:"Attachment"
    }

    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var closed=false
    private var file:File?=null
    private var activeDialog:Dialog?=null
    fun close(){activeDialog?.dismiss()}
    private var pageCount=0
    private var pageIndex=0
    private var showingBitmap:Bitmap?=null
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density).roundToInt()
    private fun text(s:String,size:Float=14f)=TextView(activity).apply{
        text=s;textSize=size;typeface=font;setTextColor(Color.WHITE);gravity=Gravity.CENTER
    }
    private fun control(s:String,action:()->Unit)=Button(activity).apply{
        text=s;typeface=font;isAllCaps=false;textSize=13f;setTextColor(Color.WHITE)
        backgroundTintList=android.content.res.ColorStateList.valueOf(0xff314155.toInt())
        setOnClickListener{action()}
    }
    private fun copy(input:InputStream,target:File){
        input.use{src->target.outputStream().use{out->
            val bytes=ByteArray(65536);var total=0L
            while(true){
                if(closed)throw IllegalStateException("Preview closed.")
                val n=src.read(bytes);if(n<0)break
                total+=n;require(total<=MAX_BYTES){"Preview limit is 64 MB."};out.write(bytes,0,n)
            }
            require(total>0){"File is empty."}
        }}
    }
    private fun publicDriveFile(link:String,target:File){
        require(isDriveLink(link)){"Invalid Google Drive attachment."}
        val original=Uri.parse(link)
        val id=extractId(original)?:error("Missing Drive file ID.")
        val uri=Uri.Builder().scheme("https").authority("drive.usercontent.google.com").path("download")
            .appendQueryParameter("id",id).appendQueryParameter("export","download")
        original.getQueryParameter("resourcekey")?.takeIf{it.matches(Regex("[A-Za-z0-9_-]{1,200}"))}
            ?.let{uri.appendQueryParameter("resourcekey",it)}
        var url=URL(uri.build().toString())
        repeat(6){
            val host=url.host.lowercase(Locale.ROOT)
            require(url.protocol=="https"&&url.userInfo==null&&url.port in listOf(-1,443)&&
                (host in setOf("drive.usercontent.google.com","drive.google.com","docs.google.com")||host.endsWith(".googleusercontent.com"))){"Drive redirect blocked."}
            val c=(url.openConnection() as HttpURLConnection).apply{
                instanceFollowRedirects=false;connectTimeout=15000;readTimeout=30000
                setRequestProperty("Accept","application/pdf,image/*,application/octet-stream")
                setRequestProperty("Cache-Control","no-store")
            }
            try{
                val status=c.responseCode
                if(status in 300..399){
                    val location=c.getHeaderField("Location")?:error("Invalid Drive redirect.")
                    url=URL(url,location)
                }else{
                    require(status==200){"Drive file unavailable (HTTP $status)."}
                    require(c.contentType?.lowercase(Locale.ROOT)?.contains("text/html")!=true){"Drive requires sign-in or download confirmation. Open original in Drive."}
                    require(c.contentLengthLong<=MAX_BYTES){"Preview limit is 64 MB."}
                    copy(c.inputStream,target)
                    return
                }
            }finally{c.disconnect()}
        }
        error("Too many Drive redirects.")
    }
    private fun isPdf(f:File):Boolean=f.inputStream().use{input->
        val buffer=ByteArray(1024);val n=input.read(buffer)
        n>0&&String(buffer,0,n,Charsets.ISO_8859_1).contains("%PDF-")
    }
    private fun decodeImage(f:File):Bitmap{
        val b=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(f.absolutePath,b)
        require(b.outWidth>0&&b.outHeight>0){"Unsupported or damaged file."}
        var sample=1
        while(max(b.outWidth,b.outHeight)/sample>2560)sample*=2
        return BitmapFactory.decodeFile(f.absolutePath,BitmapFactory.Options().apply{inSampleSize=sample})
            ?:error("Could not decode image.")
    }
    private fun <T> pdf(f:File,block:(PdfRenderer)->T):T{
        val fd=ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer=try{PdfRenderer(fd)}catch(e:Exception){fd.close();throw e}
        return renderer.use(block)
    }
    private fun renderPage(f:File,index:Int):Bitmap=pdf(f){renderer->
        require(index in 0 until renderer.pageCount){"Invalid page."}
        renderer.openPage(index).use{page->
            val scale=(2200.0/max(page.width,page.height)).coerceAtMost(4.0)
            val w=(page.width*scale).roundToInt().coerceIn(1,2200);val h=(page.height*scale).roundToInt().coerceIn(1,2200)
            Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply{
                eraseColor(Color.WHITE)
                try{page.render(this,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)}catch(e:Exception){recycle();throw e}
            }
        }
    }
    /** Use content from the picker or an already-shared Drive file, never account cookies. */
    fun show(name:String,local:Uri?=null,driveLink:String?=null){
        if(activity.isDestroyed||activity.isFinishing)return
        val dialog=Dialog(activity);activeDialog=dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val shell=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(0xff101923.toInt())}
        val header=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(5),dp(8),dp(5));setBackgroundColor(accent)}
        header.addView(text(name,16f).apply{gravity=Gravity.START or Gravity.CENTER_VERTICAL;maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
        header.addView(control("Close"){dialog.dismiss()},LinearLayout.LayoutParams(-2,dp(48)));shell.addView(header)
        val frame=FrameLayout(activity)
        val image=PreviewZoomView(activity)
        frame.addView(image,FrameLayout.LayoutParams(-1,-1))
        val message=text("Preparing preview…").apply{setPadding(dp(22),dp(14),dp(22),dp(14))}
        frame.addView(message,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
        val spinner=ProgressBar(activity)
        frame.addView(spinner,FrameLayout.LayoutParams(dp(34),dp(34),Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply{topMargin=dp(16)})
        shell.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        val footer=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;setPadding(dp(6),dp(5),dp(6),dp(5))}
        val pager=text("",13f)
        lateinit var prev:Button;lateinit var next:Button
        fun loading(on:Boolean){spinner.visibility=if(on)View.VISIBLE else View.GONE;prev.isEnabled=!on&&pageIndex>0;next.isEnabled=!on&&pageIndex+1<pageCount}
        fun setBitmap(bitmap:Bitmap){
            image.showBitmap(bitmap)
            showingBitmap?.recycle();showingBitmap=bitmap
            message.visibility=View.GONE
        }
        fun displayError(e:Throwable){
            message.text=when(e){is SecurityException->"This PDF or file is protected. Use Open original if available.";else->e.message?.take(180)?:"Unable to preview file."}
            message.visibility=View.VISIBLE;loading(false)
        }
        fun page(index:Int){
            if(closed||index !in 0 until pageCount)return
            loading(true);pager.text="Page "+(index+1)+" / "+pageCount
            worker.execute{
                val res=runCatching{renderPage(requireNotNull(file),index)}
                activity.runOnUiThread{
                    if(closed||activity.isDestroyed){res.getOrNull()?.recycle();return@runOnUiThread}
                    res.onSuccess{pageIndex=index;setBitmap(it);pager.text="Page "+(pageIndex+1)+" / "+pageCount;loading(false)}
                        .onFailure{displayError(it)}
                }
            }
        }
        prev=control("‹ Previous"){page(pageIndex-1)}
        next=control("Next ›"){page(pageIndex+1)}
        footer.addView(prev,LinearLayout.LayoutParams(0,dp(44),1f));footer.addView(pager,LinearLayout.LayoutParams(0,-2,1f));footer.addView(next,LinearLayout.LayoutParams(0,dp(44),1f))
        footer.visibility=View.GONE;shell.addView(footer)
        val tools=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;setPadding(dp(6),0,dp(6),dp(5))}
        tools.addView(control("−"){image.zoomBy(.8f)},LinearLayout.LayoutParams(0,dp(44),1f))
        tools.addView(control("Fit"){image.resetZoom()},LinearLayout.LayoutParams(0,dp(44),1f))
        tools.addView(control("+"){image.zoomBy(1.25f)},LinearLayout.LayoutParams(0,dp(44),1f))
        if(driveLink!=null&&isDriveLink(driveLink)){
            tools.addView(control("Open original"){
                runCatching{activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(driveLink)))}
                    .onFailure{Toast.makeText(activity,"No Drive viewer available.",Toast.LENGTH_SHORT).show()}
            },LinearLayout.LayoutParams(0,dp(44),1.5f))
        }
        shell.addView(tools)
        dialog.setContentView(shell)
        dialog.setOnDismissListener{
            closed=true;activeDialog=null;image.setImageDrawable(null);showingBitmap?.recycle();showingBitmap=null
            // Clear a private temporary file after any in-flight copy/render finishes.
            worker.execute{file?.delete()};worker.shutdown()
        }
        dialog.show();dialog.window?.apply{
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        }
        worker.execute{
            val res=runCatching{
                val f=File.createTempFile("osr-preview-",".tmp",activity.cacheDir);file=f
                if(local!=null){
                    require(local.scheme=="content"){"Invalid file picker URI."}
                    val input=activity.contentResolver.openInputStream(local)?:error("Cannot open selected file.")
                    copy(input,f)
                }else publicDriveFile(requireNotNull(driveLink),f)
                if(isPdf(f)){
                    val count=pdf(f){it.pageCount};require(count>0){"PDF is empty."}
                    count to renderPage(f,0)
                }else 0 to decodeImage(f)
            }
            activity.runOnUiThread{
                if(closed||activity.isDestroyed){res.getOrNull()?.second?.recycle();return@runOnUiThread}
                res.onSuccess{(count,bitmap)->
                    pageCount=count;pageIndex=0;setBitmap(bitmap)
                    footer.visibility=if(count>0)View.VISIBLE else View.GONE
                    pager.text=if(count>0)"Page 1 / "+count else "";loading(false)
                }.onFailure{displayError(it)}
            }
        }
    }
}

/** Pinch, drag, and fit are local bitmap operations; no external viewer is needed. */
private class PreviewZoomView(context:android.content.Context):ImageView(context){
    private val transform=Matrix()
    private var bitmap:Bitmap?=null
    private var fit=1f
    private var zoom=1f
    private var tx=0f;private var ty=0f
    private var lastX=0f;private var lastY=0f
    private val detector=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(d:ScaleGestureDetector):Boolean{
            scaleBy(d.scaleFactor,d.focusX,d.focusY);return true
        }
    })
    init{scaleType=ScaleType.MATRIX;setBackgroundColor(0xff101923.toInt());contentDescription="File preview"}
    fun showBitmap(b:Bitmap){bitmap=b;setImageBitmap(b);resetZoom()}
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);resetZoom()}
    fun resetZoom(){
        val b=bitmap?:return;if(width<=0||height<=0)return
        fit=min(width.toFloat()/b.width,height.toFloat()/b.height);zoom=1f
        tx=(width-b.width*fit)/2f;ty=(height-b.height*fit)/2f;applyMatrix()
    }
    fun zoomBy(multiplier:Float)=scaleBy(multiplier,width/2f,height/2f)
    private fun scaleBy(multiplier:Float,x:Float,y:Float){
        if(bitmap==null)return
        val next=(zoom*multiplier).coerceIn(1f,5f);val ratio=next/zoom
        tx=x-(x-tx)*ratio;ty=y-(y-ty)*ratio;zoom=next;applyMatrix()
    }
    private fun applyMatrix(){
        val b=bitmap?:return
        val w=b.width*fit*zoom;val h=b.height*fit*zoom
        tx=if(w<=width)(width-w)/2f else tx.coerceIn(width-w,0f)
        ty=if(h<=height)(height-h)/2f else ty.coerceIn(height-h,0f)
        transform.reset();transform.setScale(fit*zoom,fit*zoom);transform.postTranslate(tx,ty);imageMatrix=transform
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        detector.onTouchEvent(event)
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{lastX=event.x;lastY=event.y;return true}
            MotionEvent.ACTION_POINTER_UP->{val i=if(event.actionIndex==0)1 else 0;lastX=event.getX(i);lastY=event.getY(i)}
            MotionEvent.ACTION_MOVE->if(!detector.isInProgress&&event.pointerCount==1){
                tx+=event.x-lastX;ty+=event.y-lastY;lastX=event.x;lastY=event.y;applyMatrix()
            }
        }
        return true
    }
}
