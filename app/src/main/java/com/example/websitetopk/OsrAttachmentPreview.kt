package com.example.websitetopk

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import java.util.concurrent.Future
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
    private val font:android.graphics.Typeface,
    private val trackDialog:(Dialog)->Unit={}
){
    companion object{
        const val DOWNLOAD_REQUEST=733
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
    private var readyFile=false
    private var fileIsPdf=false
    private var remoteName:String?=null
    private var contentExt:String?=null
    private var saveName="OSR-attachment"
    private var downloading=false
    private var onDownloadFinished:((Boolean)->Unit)?=null
    private var pageAdapter:ContinuousPdfAdapter?=null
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
                    require(c.contentType?.lowercase(Locale.ROOT)?.contains("text/html")!=true){"Drive requires sign-in or download confirmation."}
                    remoteName=OsrAttachmentNames.headerFilename(c.getHeaderField("Content-Disposition"))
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
        contentExt=when(b.outMimeType){"image/jpeg"->"jpg";"image/png"->"png";"image/gif"->"gif";"image/webp"->"webp";"image/bmp"->"bmp";"image/heif"->"heif";else->null}
        readyFile=true
        var sample=1
        // Fit long screenshots to screen width rather than shrinking them to fit height.
        while(b.outWidth.toLong()/sample>3000||b.outHeight.toLong()/sample>24000||
            (b.outWidth.toLong()/sample)*(b.outHeight.toLong()/sample)>12000000L)sample*=2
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
            val scale=minOf(4.0,2200.0/page.width,8192.0/page.height,sqrt(8_000_000.0/page.width/page.height))
            val w=(page.width*scale).roundToInt().coerceIn(1,2200);val h=(page.height*scale).roundToInt().coerceIn(1,8192)
            Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply{
                eraseColor(Color.WHITE)
                try{
                    val uniform=minOf(w.toFloat()/page.width,h.toFloat()/page.height)
                    val transform=Matrix().apply{setScale(uniform,uniform);postTranslate((w-page.width*uniform)/2f,(h-page.height*uniform)/2f)}
                    page.render(this,null,transform,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }catch(e:Exception){recycle();throw e}
            }
        }
    }
    private fun mime():String=if(fileIsPdf)"application/pdf" else when(contentExt){
        "jpg","jpeg"->"image/jpeg";"png"->"image/png";"gif"->"image/gif";"webp"->"image/webp";"bmp"->"image/bmp";"heif","heic"->"image/heif";else->"application/octet-stream"
    }
    private fun copyOriginal(destination:Uri){
        val source=requireNotNull(file);require(readyFile&&source.isFile){"File not ready."}
        activity.contentResolver.openOutputStream(destination,"w")?.use{out->
            source.inputStream().use{it.copyTo(out,65536)}
        }?:error("Unable to save file.")
    }
    private fun downloadResult(success:Boolean,message:String){
        activity.runOnUiThread{
            downloading=false
            if(!activity.isDestroyed)Toast.makeText(activity,message,Toast.LENGTH_LONG).show()
            if(!closed)onDownloadFinished?.invoke(success)
        }
    }
    private fun downloadOriginal(){
        if(!readyFile||downloading||closed)return
        downloading=true;onDownloadFinished?.invoke(false)
        if(Build.VERSION.SDK_INT>=29){
            worker.execute{
                val resolver=activity.contentResolver;var destination:Uri?=null
                try{
                    val values=ContentValues().apply{
                        put(MediaStore.Downloads.DISPLAY_NAME,saveName)
                        put(MediaStore.Downloads.MIME_TYPE,mime())
                        put(MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/OSR")
                        put(MediaStore.Downloads.IS_PENDING,1)
                    }
                    destination=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)?:error("Downloads folder unavailable.")
                    copyOriginal(destination)
                    require(resolver.update(destination,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)>0){"Unable to finish download."}
                    downloadResult(true,"Downloaded to Downloads/OSR")
                }catch(e:Exception){
                    destination?.let{runCatching{resolver.delete(it,null,null)}}
                    downloadResult(false,e.message?.take(160)?:"Download failed.")
                }
            }
        }else{
            // Old Android uses the document picker, not broad storage permission.
            runCatching{
                activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
                    addCategory(Intent.CATEGORY_OPENABLE);type=mime();putExtra(Intent.EXTRA_TITLE,saveName)
                },DOWNLOAD_REQUEST)
            }.onFailure{downloadResult(false,"Unable to open save dialog.")}
        }
    }
    fun onLegacyDownloadResult(uri:Uri?){
        if(!downloading)return
        if(uri==null||closed){downloadResult(false,"Download cancelled.");return}
        worker.execute{runCatching{copyOriginal(uri)}.onSuccess{downloadResult(true,"File downloaded.")}.onFailure{downloadResult(false,"Unable to save file.")}}
    }
    private fun zoomBar(onZoom:(Float,Boolean)->Unit):LinearLayout{
        val bar=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;setPadding(dp(6),dp(4),dp(6),dp(5))}
        bar.addView(control("−"){onZoom(.8f,false)}.apply{contentDescription="Zoom out"},LinearLayout.LayoutParams(0,dp(42),1f))
        bar.addView(control("Fit screen"){onZoom(1f,true)},LinearLayout.LayoutParams(0,dp(42),1.6f).apply{leftMargin=dp(4);rightMargin=dp(4)})
        bar.addView(control("+"){onZoom(1.25f,false)}.apply{contentDescription="Zoom in"},LinearLayout.LayoutParams(0,dp(42),1f))
        return bar
    }
    private fun zoomPages(list:ListView,factor:Float,reset:Boolean){
        val adapter=pageAdapter?:return
        val old=adapter.zoom;val next=if(reset)1f else (old*factor).coerceIn(.5f,20f)
        val first=list.firstVisiblePosition;val offset=list.getChildAt(0)?.top?:0
        adapter.zoom=next;adapter.notifyDataSetChanged()
        list.setSelectionFromTop(first,(offset*next/old).roundToInt())
    }
    /** Use content from the picker or an already-shared Drive file, never account cookies. */
    fun show(name:String,local:Uri?=null,driveLink:String?=null,undoAction:(()->Unit)?=null,removeAction:(()->Unit)?=null,deleteAction:(()->Unit)?=null,authenticatedSource:((File)->Unit)?=null){
        if(activity.isDestroyed||activity.isFinishing)return
        val dialog=Dialog(activity);activeDialog=dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val shell=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(0xff101923.toInt())}
        val header=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(5),dp(8),dp(5));setBackgroundColor(accent)}
        val title=text(name,12f).apply{gravity=Gravity.START or Gravity.CENTER_VERTICAL;maxLines=2;letterSpacing=0f;ellipsize=android.text.TextUtils.TruncateAt.END}
        header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        val download=control("↓"){downloadOriginal()}.apply{
            contentDescription="Download original file";isEnabled=false
            textSize=23f
        }
        header.addView(download,LinearLayout.LayoutParams(dp(48),dp(48)))
        if(deleteAction!=null){
            val delete=control(""){deleteAction()}.apply{
                contentDescription="Delete uploaded file"
                val trash=activity.getDrawable(android.R.drawable.ic_menu_delete)?.mutate()
                trash?.setTint(Color.WHITE);trash?.setBounds(0,0,dp(24),dp(24))
                setCompoundDrawables(null,null,null,null)
                setPadding(dp(12),dp(12),dp(12),dp(12))
                // Button icon is centered as a single compound drawable.
                setCompoundDrawables(trash,null,null,null)
            }
            header.addView(delete,LinearLayout.LayoutParams(dp(48),dp(48)))
        }

        if(undoAction!=null||removeAction!=null){
            val more=control("⋮"){}
            more.contentDescription="Attachment actions"
            more.setOnClickListener{
                PopupMenu(activity,more).apply{
                    undoAction?.let{menu.add("Undo merge").setOnMenuItemClickListener{undoAction();true}}
                    removeAction?.let{menu.add("Remove file").setOnMenuItemClickListener{removeAction();true}}
                }.show()
            }
            header.addView(more,LinearLayout.LayoutParams(dp(48),dp(48)))
        }
        header.addView(control("Close"){dialog.dismiss()},LinearLayout.LayoutParams(-2,dp(48)));shell.addView(header)
        val frame=FrameLayout(activity)
        val image=PreviewZoomView(activity)
        frame.addView(image,FrameLayout.LayoutParams(-1,-1))
        val pages=ListView(activity).apply{
            visibility=View.GONE;divider=null;setPadding(0,0,0,0);clipToPadding=false
            isVerticalScrollBarEnabled=true;isScrollbarFadingEnabled=false
            setBackgroundColor(0xff101923.toInt())
        }
        frame.addView(pages,FrameLayout.LayoutParams(-1,-1))
        val message=text("Preparing preview…").apply{setPadding(dp(22),dp(14),dp(22),dp(14))}
        frame.addView(message,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
        val spinner=ProgressBar(activity)
        frame.addView(spinner,FrameLayout.LayoutParams(dp(34),dp(34),Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply{topMargin=dp(16)})
        shell.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        val pageLabel=text("",12f).apply{visibility=View.GONE;setPadding(0,dp(5),0,dp(5))}
        shell.addView(pageLabel)
        shell.addView(zoomBar{factor,reset->if(fileIsPdf)zoomPages(pages,factor,reset)else if(reset)image.resetZoom()else image.zoomBy(factor)})
        onDownloadFinished={download.isEnabled=readyFile&&!downloading;download.text=if(downloading)"…"else "↓"}
        dialog.setContentView(shell)
        dialog.setOnDismissListener{
            closed=true;activeDialog=null;onDownloadFinished=null
            image.setImageDrawable(null);showingBitmap?.recycle();showingBitmap=null
            pages.adapter=null;pageAdapter?.clear();pageAdapter=null
            worker.execute{file?.delete()};worker.shutdown()
        }
        dialog.show();trackDialog(dialog);dialog.window?.apply{
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        }
        worker.execute{
            val res=runCatching{
                val f=File.createTempFile("osr-preview-",".tmp",activity.cacheDir);file=f
                if(local!=null){
                    copy(OsrAttachmentMerge.openUpload(activity,local),f)
                }else if(authenticatedSource!=null)authenticatedSource(f)
                else publicDriveFile(requireNotNull(driveLink),f)
                if(isPdf(f)){
                    fileIsPdf=true;contentExt="pdf";readyFile=true
                    val sizes=pdf(f){r->
                        require(r.pageCount in 1..2000){"PDF has too many pages for preview; download the original instead."}
                        (0 until r.pageCount).map{i->
                            if(closed)throw IllegalStateException("Preview closed.")
                            r.openPage(i).use{page->(page.height.toDouble()/page.width.coerceAtLeast(1)).coerceIn(.05,100.0)}
                        }
                    }
                    sizes to null
                }else emptyList<Double>() to decodeImage(f)
            }
            val proposed=if(OsrAttachmentNames.extension(name)!=null)name else remoteName?:name
            val ext=if(contentExt=="jpg"&&OsrAttachmentNames.extension(proposed)=="jpeg")"jpeg" else contentExt
            saveName=OsrAttachmentNames.checkedName(proposed,ext)
            activity.runOnUiThread{
                if(closed||activity.isDestroyed){res.getOrNull()?.second?.recycle();return@runOnUiThread}
                spinner.visibility=View.GONE
                if(readyFile){title.text=saveName;download.isEnabled=true}
                res.onSuccess{(sizes,bitmap)->
                    message.visibility=View.GONE
                    if(bitmap!=null){showingBitmap=bitmap;image.showBitmap(bitmap)}
                    else{
                        image.visibility=View.GONE;pages.visibility=View.VISIBLE;pageLabel.visibility=View.VISIBLE
                        pageLabel.text="Page 1 / "+sizes.size
                        val adapter=ContinuousPdfAdapter(sizes,dp(4)){index->renderPage(requireNotNull(file),index)}
                        pageAdapter=adapter;pages.adapter=adapter
                        pages.addOnLayoutChangeListener{_,l,t,r,b,ol,ot,or,ob->if(r-l!=or-ol||b-t!=ob-ot)adapter.notifyDataSetChanged()}
                        pages.setOnScrollListener(object:AbsListView.OnScrollListener{
                            override fun onScrollStateChanged(view:AbsListView?,state:Int){}
                            override fun onScroll(view:AbsListView?,first:Int,visible:Int,total:Int){if(total>0)pageLabel.text="Page "+(first+1)+" / "+total}
                        })
                    }
                }.onFailure{error->
                    message.text=if(error is SecurityException)"Protected file. Download original to open it." else error.message?.take(180)?:"Unable to preview file."
                    message.visibility=View.VISIBLE
                }
            }
        }
    }

    /** All selected attachments in one continuous scroll; no per-file navigation buttons. */
    fun showSelected(selected:List<Pair<String,Uri>>,mergeAction:()->Unit,removeAction:()->Unit){
        if(activity.isDestroyed||activity.isFinishing||selected.size<2)return
        data class Entry(val source:File,val pdfPage:Int?,val ratio:Double,val label:String)
        val temporary=mutableListOf<File>()
        val dialog=Dialog(activity);activeDialog=dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val shell=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(0xff101923.toInt())}
        val header=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(5),dp(8),dp(5));setBackgroundColor(accent)}
        header.addView(text("${selected.size} files",15f).apply{gravity=Gravity.START or Gravity.CENTER_VERTICAL},LinearLayout.LayoutParams(0,-2,1f))
        val merge=control("Merge",mergeAction).apply{isEnabled=false}
        header.addView(merge,LinearLayout.LayoutParams(-2,dp(48)))
        val more=control("⋮"){}.apply{contentDescription="Attachment actions"}
        more.setOnClickListener{PopupMenu(activity,more).apply{menu.add("Remove files").setOnMenuItemClickListener{removeAction();true}}.show()}
        header.addView(more,LinearLayout.LayoutParams(dp(48),dp(48)))
        header.addView(control("Close"){dialog.dismiss()},LinearLayout.LayoutParams(-2,dp(48)));shell.addView(header)
        val frame=FrameLayout(activity)
        val list=ListView(activity).apply{divider=null;isVerticalScrollBarEnabled=true;isScrollbarFadingEnabled=false;setBackgroundColor(0xff101923.toInt())}
        frame.addView(list,FrameLayout.LayoutParams(-1,-1))
        val message=text("Preparing preview…").apply{setPadding(dp(16),dp(12),dp(16),dp(12))}
        frame.addView(message,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
        shell.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        shell.addView(zoomBar{factor,reset->zoomPages(list,factor,reset)})
        dialog.setContentView(shell)
        dialog.setOnDismissListener{
            closed=true;activeDialog=null;list.adapter=null;pageAdapter?.clear();pageAdapter=null
            worker.execute{temporary.forEach{it.delete()}};worker.shutdown()
        }
        dialog.show();trackDialog(dialog);dialog.window?.apply{
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setBackgroundDrawableResource(android.R.color.transparent);setLayout(-1,-1)
        }
        worker.execute{
            val result=runCatching{
                val entries=mutableListOf<Entry>();var bytes=0L
                selected.forEach{(filename,uri)->
                    check(!closed){"Preview closed."}
                    val f=File.createTempFile("osr-preview-",".tmp",activity.cacheDir);temporary.add(f)
                    copy(OsrAttachmentMerge.openUpload(activity,uri),f)
                    bytes+=f.length();require(bytes<=MAX_BYTES){"Selection exceeds 64 MB."}
                    if(isPdf(f)){
                        pdf(f){renderer->
                            require(renderer.pageCount in 1..2000&&entries.size+renderer.pageCount<=2000){"Too many PDF pages."}
                            for(i in 0 until renderer.pageCount){
                                check(!closed){"Preview closed."}
                                renderer.openPage(i).use{page->
                                    entries.add(Entry(f,i,(page.height.toDouble()/page.width.coerceAtLeast(1)).coerceIn(.05,100.0),"$filename · Page ${i+1}/${renderer.pageCount}"))
                                }
                            }
                        }
                    }else{
                        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        BitmapFactory.decodeFile(f.absolutePath,bounds)
                        require(bounds.outWidth>0&&bounds.outHeight>0){"Unsupported or damaged image."}
                        entries.add(Entry(f,null,(bounds.outHeight.toDouble()/bounds.outWidth).coerceIn(.05,100.0),filename))
                    }
                }
                entries
            }
            activity.runOnUiThread{
                if(closed||activity.isDestroyed)return@runOnUiThread
                result.onSuccess{entries->
                    val adapter=ContinuousPdfAdapter(entries.map{it.ratio},dp(4),entries.map{it.label}){index->
                        val entry=entries[index];entry.pdfPage?.let{renderPage(entry.source,it)}?:decodeImage(entry.source)
                    }
                    pageAdapter=adapter;list.adapter=adapter
                    list.addOnLayoutChangeListener{_,l,t,r,b,ol,ot,or,ob->if(r-l!=or-ol||b-t!=ob-ot)adapter.notifyDataSetChanged()}
                    message.visibility=View.GONE;merge.isEnabled=true
                }.onFailure{message.text=it.message?.take(180)?:"Unable to preview selected files."}
            }
        }
    }

    /** Lazily renders visible pages; ListView scrolls a long page and then subsequent pages without a page button. */
    private inner class ContinuousPdfAdapter(private val ratios:List<Double>,private val gap:Int,private val labels:List<String>?=null,private val renderer:(Int)->Bitmap):BaseAdapter(){
        var zoom=1f
        private val defaultViewport=activity.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        private val defaultHeight=(activity.resources.displayMetrics.heightPixels-dp(135)).coerceAtLeast(1)
        private val cache=object:LruCache<Int,Bitmap>(24*1024*1024){override fun sizeOf(key:Int,value:Bitmap)=value.allocationByteCount}
        private inner class Holder(val root:LinearLayout,val label:TextView,val frame:FrameLayout,val image:ImageView){
            var job:Future<*>?=null;var index=-1
        }
        fun clear(){cache.evictAll()}
        override fun getCount()=ratios.size
        override fun getItem(position:Int)=position
        override fun getItemId(position:Int)=position.toLong()
        override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View{
            val holder=convertView?.tag as? Holder ?:run{
                val row=FrameLayout(activity).apply{setBackgroundColor(0xff101923.toInt())}
                val iv=ImageView(activity).apply{scaleType=ImageView.ScaleType.FIT_CENTER;setBackgroundColor(Color.WHITE)}
                row.addView(iv,FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
                val root=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
                val label=text("",12f).apply{gravity=Gravity.START;letterSpacing=0f;maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(gap,gap,gap,0)}
                root.addView(label,LinearLayout.LayoutParams(-1,-2));root.addView(row,LinearLayout.LayoutParams(-1,-2))
                Holder(root,label,row,iv).also{root.tag=it}
            }
            holder.job?.cancel(false);holder.index=position
            val viewport=if(parent.width>0)parent.width else defaultViewport
            // Page/attachment container remains centered within the fixed viewer. Long pages scroll only vertically.
            val viewportHeight=(if(parent.height>0)parent.height else defaultHeight).coerceAtLeast(1)
            val labelHeight=if(labels==null)0 else dp(34)
            val availableHeight=(viewportHeight-labelHeight-gap).coerceAtLeast(1)
            val size=PreviewGeometry.fit(viewport,availableHeight,ratios[position],zoom.toDouble())
            holder.frame.layoutParams=LinearLayout.LayoutParams(-1,maxOf(availableHeight,size.height)).apply{bottomMargin=gap}
            holder.image.layoutParams=FrameLayout.LayoutParams(size.width,size.height,Gravity.CENTER)
            holder.label.visibility=if(labels==null)View.GONE else View.VISIBLE
            holder.label.text=labels?.get(position).orEmpty()
            holder.image.contentDescription=labels?.get(position)?:"PDF page "+(position+1)
            holder.image.setImageDrawable(null)
            val cached=cache.get(position)
            if(cached!=null)holder.image.setImageBitmap(cached)
            else if(!closed)holder.job=worker.submit{
                if(closed||Thread.currentThread().isInterrupted)return@submit
                val bitmap=runCatching{renderer(position)}.getOrNull()?:return@submit
                activity.runOnUiThread{
                    if(closed||activity.isDestroyed){bitmap.recycle();return@runOnUiThread}
                    cache.put(position,bitmap)
                    if(holder.index==position)holder.image.setImageBitmap(bitmap)
                }
            }
            return holder.root
        }
    }

}

/** Fixed viewer: aspect-preserving fit-screen, pinch/zoom, and only vertical panning. */
private class PreviewZoomView(context:android.content.Context):ImageView(context){
    private val transform=Matrix()
    private var bitmap:Bitmap?=null
    private var fit=1f
    private var zoom=1f
    private var ty=0f
    private var lastY=0f
    private val scroller=OverScroller(context)
    private val pan=GestureDetector(context,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent):Boolean{scroller.forceFinished(true);return true}
        override fun onFling(e1:MotionEvent?,e2:MotionEvent,velocityX:Float,velocityY:Float):Boolean{
            val b=bitmap?:return false
            val content=b.height*fit*zoom
            if(content<=height||detector.isInProgress)return false
            scroller.fling(0,ty.roundToInt(),0,velocityY.roundToInt(),0,0,(height-content).roundToInt(),0)
            postInvalidateOnAnimation();return true
        }
    })
    private val detector=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(d:ScaleGestureDetector):Boolean{
            scroller.forceFinished(true);scaleBy(d.scaleFactor,d.focusY);return true
        }
    })
    init{scaleType=ScaleType.MATRIX;setBackgroundColor(0xff101923.toInt());contentDescription="File preview"}
    fun showBitmap(b:Bitmap){bitmap=b;setImageBitmap(b);resetZoom()}
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);resetZoom()}
    fun resetZoom(){
        val b=bitmap?:return;if(width<=0||height<=0)return
        scroller.forceFinished(true)
        fit=minOf(width.toFloat()/b.width,height.toFloat()/b.height);zoom=1f
        ty=(height-b.height*fit)/2f;applyMatrix()
    }
    fun zoomBy(multiplier:Float)=scaleBy(multiplier,height/2f)
    private fun scaleBy(multiplier:Float,y:Float){
        val b=bitmap?:return
        if(width<=0||height<=0)return
        val maxZoom=(width/(b.width*fit)).coerceIn(1f,20f)
        val next=(zoom*multiplier).coerceIn(.5f,maxZoom);val ratio=next/zoom
        ty=y-(y-ty)*ratio;zoom=next;applyMatrix()
    }
    private fun applyMatrix(){
        val b=bitmap?:return
        val w=b.width*fit*zoom;val h=b.height*fit*zoom
        val tx=(width-w)/2f
        ty=if(h<=height)(height-h)/2f else ty.coerceIn(height-h,0f)
        transform.reset();transform.setScale(fit*zoom,fit*zoom);transform.postTranslate(tx,ty);imageMatrix=transform
    }
    override fun computeScroll(){
        if(scroller.computeScrollOffset()){ty=scroller.currY.toFloat();applyMatrix();postInvalidateOnAnimation()}
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        detector.onTouchEvent(event);pan.onTouchEvent(event)
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{lastY=event.y;scroller.forceFinished(true);return true}
            MotionEvent.ACTION_POINTER_UP->{val i=if(event.actionIndex==0)1 else 0;lastY=event.getY(i)}
            MotionEvent.ACTION_MOVE->if(!detector.isInProgress&&event.pointerCount==1){
                ty+=event.y-lastY;lastY=event.y;applyMatrix()
            }
        }
        return true
    }
}
