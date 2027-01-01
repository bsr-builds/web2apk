package com.example.websitetopk

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.UUID
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import kotlin.math.roundToInt

private class SessionExpired: Exception("Session expired. Sign in again.")
/** A gift-card secret may be pasted and edited, but never copied/cut to the clipboard. */
internal class OsrGiftSecretInput(context:android.content.Context):EditText(context){
    init{
        customSelectionActionModeCallback=object:android.view.ActionMode.Callback{
            private fun strip(menu:android.view.Menu){for(id in listOf(android.R.id.copy,android.R.id.cut,android.R.id.shareText))menu.removeItem(id)}
            override fun onCreateActionMode(mode:android.view.ActionMode,menu:android.view.Menu):Boolean{strip(menu);return true}
            override fun onPrepareActionMode(mode:android.view.ActionMode,menu:android.view.Menu):Boolean{strip(menu);return true}
            override fun onActionItemClicked(mode:android.view.ActionMode,item:android.view.MenuItem):Boolean=item.itemId in setOf(android.R.id.copy,android.R.id.cut,android.R.id.shareText)
            override fun onDestroyActionMode(mode:android.view.ActionMode){}
        }
    }
    override fun onTextContextMenuItem(id:Int):Boolean{
        if(id in setOf(android.R.id.copy,android.R.id.cut,android.R.id.shareText))return true
        return super.onTextContextMenuItem(id)
    }
}
private data class Section(val key:String,val title:String,val id:String,val fields:String,val primary:String,val date:String="",val amount:String="")
private val sections=listOf(
    Section("orders","Orders","order_number","platform order_number model_number imei_number mobile_number purchase sell spent tpc cash_received payment_mode to_supply order_date order_delivered is_delivered memo stock_out_as_date cash_in_as_date","model_number","order_date","sell"),
    Section("gift_cards","Gift Cards","id","brand voucher_number mobile_number voucher_pin gc_platform gc_percent gc_payment_mode expiry_date balance spent remaining_balance highlight_match","brand","expiry_date","remaining_balance"),
    Section("bank_accounts","Bank Accounts","id","bank_account_name holder_name account_number ifsc_code status","bank_account_name"),
    Section("cash_deposits","Cash Deposits","id","bank_id deposit_amount deposit_date transaction_id","transaction_id","deposit_date","deposit_amount"),
    Section("debit_cards","Debit Cards","id","bank_name holder_name card_type status card_number","bank_name"),
    Section("credit_cards","Credit Cards","id","bank_name holder_name card_type card_status statement_date due_date_override card_number card_limit","bank_name"),
    Section("bill_payments","Bill Payments","id","card_id payment_amount payment_date debit_by transaction_id app_name order_id","app_name","payment_date","payment_amount")
)

private class OsrApi(private val activity: Activity,private val vault:OsrSessionVault,private val expired:(OsrApi)->Unit) {
    private val root=BuildConfig.WEB_URL.trimEnd('/')
    private val origin=URI(root)
    private val cookies=CookieManager(null,CookiePolicy.ACCEPT_ORIGINAL_SERVER)
    private var csrf=""
    private var verified=false
    private var sessionCookie=""
    private var cookieExpiry=0L
    init { require(origin.scheme=="https" && origin.host=="osr-qjr7.onrender.com" && origin.userInfo==null) }
    fun clear(){cookies.cookieStore.removeAll();csrf="";verified=false;sessionCookie="";cookieExpiry=0L}
    fun forget(){vault.clear();clear()}
    private fun enc(v:String)=URLEncoder.encode(v,"UTF-8")
    private fun endpoint(path:String)=URL(root+path)
    private fun open(path:String,method:String):HttpURLConnection {
        if(verified&&path!="/api/native/v1/logout"&&vault.remaining()<=0){forget();expired(this);throw SessionExpired()}
        val url=endpoint(path)
        val c=(url.openConnection() as HttpURLConnection).apply{
            requestMethod=method;instanceFollowRedirects=false;connectTimeout=20000;readTimeout=60000
            setRequestProperty("Accept","application/json")
            setRequestProperty("Cache-Control","no-store")
            if(csrf.isNotEmpty())setRequestProperty("X-OSR-CSRF",csrf)
        }
        cookies.get(url.toURI(),emptyMap()).forEach { (key,values)->if(key!=null)values.forEach{c.addRequestProperty(key,it)} }
        return c
    }
    private fun cookie(c:HttpURLConnection){
        val headers=c.headerFields.filterKeys{it!=null}
        cookies.put(c.url.toURI(),headers)
        // Flask supplies an Expires/Max-Age on its permanent first-party session cookie.
        // Capture only that cookie and its original server expiry, never extend it locally.
        headers.entries.filter{it.key.equals("Set-Cookie",true)}.flatMap{it.value}.forEach{header->
            runCatching{java.net.HttpCookie.parse(header)}.getOrDefault(emptyList()).filter{it.name=="session"}.forEach{item->
                sessionCookie=item.value
                cookieExpiry=if(item.maxAge>0)System.currentTimeMillis()+minOf(item.maxAge,900L)*1000L else 0L
                if(verified&&cookieExpiry>0)vault.refresh(sessionCookie,cookieExpiry)
            }
        }
    }
    private fun read(c:HttpURLConnection):JSONObject {
        try {
            val code=c.responseCode;cookie(c)
            if(code==401 || code==403){val hadSession=verified;forget();if(hadSession)expired(this);throw SessionExpired()}
            val stream=if(code in 200..299)c.inputStream else c.errorStream
            val raw=stream?.use { input ->
                val out=java.io.ByteArrayOutputStream();val buf=ByteArray(8192)
                while(true){val n=input.read(buf);if(n<0)break; if(out.size()+n>16*1024*1024)throw Exception("Response is too large.");out.write(buf,0,n)}
                out.toString("UTF-8")
            } ?: ""
            val obj=try{JSONObject(raw)}catch(_:Exception){throw Exception(if(code==404)"Native API not deployed yet." else "Server returned an unexpected response.")}
            if(code !in 200..299 || !obj.optBoolean("ok"))throw Exception(obj.optString("error","Request failed."))
            return obj
        }finally{c.disconnect()}
    }
    fun login(email:String,password:String){
        forget()
        val c=open("/login","POST")
        try{
            val data=("email="+enc(email)+"&password="+enc(password)).toByteArray(Charsets.UTF_8)
            c.doOutput=true;c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            val status=c.responseCode;cookie(c)
            if(status !in 200..399)throw Exception("Login unavailable. Try again.")
        }finally{c.disconnect()}
        validateSession()
        if(!vault.start(email,sessionCookie,cookieExpiry))throw SessionExpired()
        verified=true
    }
    private fun validateSession(){
        val answer=read(open("/api/native/v1/session","GET"))
        csrf=answer.optString("csrf")
        if(csrf.isBlank())throw SessionExpired()
        if(!answer.optBoolean("drive_connected"))throw Exception("Google Drive is disconnected on the server.")
    }
    fun restore(saved:OsrSessionVault.Session){
        clear()
        val seconds=(saved.expiry-System.currentTimeMillis())/1000L
        if(seconds<=0||vault.remaining()<=0)throw SessionExpired()
        sessionCookie=saved.cookie;cookieExpiry=saved.expiry
        cookies.cookieStore.add(origin,java.net.HttpCookie("session",saved.cookie).apply{
            path="/";secure=true;isHttpOnly=true;version=0;maxAge=seconds
        })
        verified=true
        validateSession()
        if(!vault.confirmValidation())throw SessionExpired()
    }
    fun keepAlive(){validateSession()}
    fun list(section:Section):List<JSONObject>{
        val a=read(open("/api/native/v1/records/"+section.key,"GET")).optJSONArray("records")?:JSONArray()
        return (0 until a.length()).mapNotNull{a.optJSONObject(it)}
    }
    fun dashboard(group:String,year:Int,monthly:Boolean,month:Int):JSONObject{
        val period=if(monthly)"monthly" else "yearly"
        val query="?period="+period+"&year="+year+"-"+(year+1)+(if(monthly)"&month="+String.format(Locale.US,"%02d",month) else "")
        return read(open("/api/native/v1/dashboard/"+group+query,"GET"))
    }
    fun detail(section:Section,key:String)=read(open("/api/native/v1/records/"+section.key+"/detail?key="+enc(key),"GET")).getJSONObject("record")
    fun cashReceipts():JSONObject=read(open("/api/native/v1/cash-receipts","GET"))
    fun submitCashReceipt(receipt:OsrCashReceipt.Submission):JSONObject{
        vault.invalidateDashboard()
        val c=open("/api/native/v1/cash-receipts","POST")
        try{
            val data=receipt.toJson().toString().toByteArray(Charsets.UTF_8)
            c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            return read(c)
        }finally{c.disconnect()}
    }
    fun reminders():JSONObject=read(open("/api/native/v1/alerts","GET"))
    fun setTelegramAlerts(enabled:Boolean):JSONObject{
        val c=open("/api/native/v1/alerts/telegram","POST")
        try{
            val data=("enabled="+(if(enabled)"1"else "0")).toByteArray(Charsets.UTF_8)
            c.doOutput=true;c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            return read(c)
        }finally{c.disconnect()}
    }
    fun logout(){try{read(open("/api/native/v1/logout","POST"))}finally{clear()}}
    private data class Upload(val field:String,val filename:String,val type:String,val bytes:ByteArray)
    private fun prepareUploads(files:Map<String,List<Uri>>):List<Upload>{
        val result=mutableListOf<Upload>();var total=0L
        for((field,uris) in files)for(uri in uris){
            val info=OsrAttachmentMerge.uploadInfo(activity,uri,field)
            val stream=java.io.ByteArrayOutputStream()
            OsrAttachmentMerge.openUpload(activity,uri).use{input->
                val buf=ByteArray(65536)
                while(true){val n=input.read(buf);if(n<0)break;total+=n;if(total>OsrAttachmentMerge.MAX_BYTES)throw Exception("Attachments exceed 25 MB.");stream.write(buf,0,n)}
            }
            require(stream.size()>0){"Attachment is empty."}
            result.add(Upload(field,info.name,info.mime,stream.toByteArray()))
        }
        return result
    }
    fun deleteAttachment(section:Section,key:String,link:String):String{
        vault.invalidateDashboard()
        require(section.key in setOf("orders","bill_payments","bank_accounts","credit_cards")&&key.isNotBlank()&&OsrAttachmentPreview.isDriveLink(link))
        val c=open("/api/native/v1/records/"+section.key+"/attachment-delete?key="+enc(key),"POST")
        try{
            val data=("link="+enc(link)).toByteArray(Charsets.UTF_8)
            c.doOutput=true;c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            return read(c).optString("message","Attachment deleted.")
        }finally{c.disconnect()}
    }
    private fun uploadStatement(key:String,month:String,upload:Upload):String{
        require(OsrCreditStatements.validMonth(month))
        val c=open("/api/native/v1/records/credit_cards/statement-upload?key="+enc(key),"POST")
        try{
            val boundary="OSR"+UUID.randomUUID().toString().replace("-","")
            val prefix=("--$boundary\r\nContent-Disposition: form-data; name=\"month_iso\"\r\n\r\n$month\r\n"+
                "--$boundary\r\nContent-Disposition: form-data; name=\"statement_file\"; filename=\"${upload.filename}\"\r\nContent-Type: application/pdf\r\n\r\n").toByteArray(Charsets.UTF_8)
            val suffix="\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            c.doOutput=true;c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary)
            c.setFixedLengthStreamingMode(prefix.size.toLong()+upload.bytes.size+suffix.size)
            c.outputStream.buffered().use{out->out.write(prefix);out.write(upload.bytes);out.write(suffix)}
            return read(c).optString("message","Statement uploaded.")
        }finally{c.disconnect()}
    }
    fun downloadStatement(key:String,month:String,destination:java.io.File){
        require(key.isNotBlank()&&OsrCreditStatements.validMonth(month))
        val c=open("/api/native/v1/records/credit_cards/statement-file?key="+enc(key)+"&month="+enc(month),"GET")
        try{
            c.setRequestProperty("Accept","application/pdf")
            val code=c.responseCode;cookie(c)
            if(code==401||code==403){val hadSession=verified;forget();if(hadSession)expired(this);throw SessionExpired()}
            require(code==200&&c.contentType?.substringBefore(';')?.trim()=="application/pdf"){"Statement unavailable. Refresh and try again."}
            var count=0L
            c.inputStream.use{input->destination.outputStream().use{out->
                val buf=ByteArray(65536)
                while(true){val n=input.read(buf);if(n<0)break;count+=n;require(count<=OsrAttachmentMerge.MAX_BYTES){"Statement exceeds 25 MB."};out.write(buf,0,n)}
            }}
            require(count>0){"Empty statement."}
        }finally{c.disconnect()}
    }
    fun mutate(section:Section,action:String,key:String?,fields:Map<String,String>,files:Map<String,List<Uri>>):String{
        // Validate all local attachments before opening the server write request.
        vault.invalidateDashboard()
        val uploads=prepareUploads(files.filterKeys{it!="statement_file"})
        val statement=files["statement_file"]?.let{uris->
            require(section.key=="credit_cards"&&action!="delete"&&uris.size==1){"Choose one statement PDF."}
            prepareUploads(mapOf("statement_file" to uris)).single().also{u-> require(u.bytes.size>=5&&u.bytes.copyOfRange(0,5).contentEquals("%PDF-".toByteArray(Charsets.US_ASCII))){"Statement must be a PDF."} }
        }
        val month=fields["statement_month"].orEmpty()
        require(statement==null||OsrCreditStatements.validMonth(month)){"Select a statement month."}
        val cardFields=fields.filterKeys{it!="statement_month"}
        val c=open("/api/native/v1/records/"+section.key+"/"+action+(key?.let{"?key="+enc(it)}?:""),"POST")
        try{
            c.doOutput=true
            if(uploads.isEmpty()){
                val data=cardFields.entries.joinToString("&"){enc(it.key)+"="+enc(it.value)}.toByteArray(Charsets.UTF_8)
                c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");c.setFixedLengthStreamingMode(data.size)
                c.outputStream.use{it.write(data)}
            }else{
                val boundary="OSR"+UUID.randomUUID().toString().replace("-","")
                c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);c.setChunkedStreamingMode(65536)
                c.outputStream.buffered().use{out->
                    fun line(t:String){out.write(t.toByteArray(Charsets.UTF_8))}
                    cardFields.forEach{(name,value)->line("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")}
                    uploads.forEach{upload->
                        line("--$boundary\r\nContent-Disposition: form-data; name=\"${upload.field}\"; filename=\"${upload.filename}\"\r\nContent-Type: ${upload.type}\r\n\r\n")
                        out.write(upload.bytes);line("\r\n")
                    }
                    line("--$boundary--\r\n")
                }
            }
            val saved=read(c)
            if(statement!=null){
                val id=saved.optString("record_key").ifBlank{key.orEmpty()}
                if(id.isBlank())return "Card saved. Statement not uploaded; open Edit to retry."
                return try{"Card saved. "+uploadStatement(id,month,statement)}
                catch(_:Exception){"Card saved. Statement upload not confirmed; refresh and check before retrying."}
            }
            return saved.optString("message","Saved.")
        }finally{c.disconnect()}
    }
}

class MainActivity: Activity() {
    private lateinit var api:OsrApi
    // Request boundary; production always uses the authenticated API.
    private var dashboardRequest:(String,Int,Boolean,Int)->JSONObject={g,y,m,mo->api.dashboard(g,y,m,mo)}
    private var cashReceiptRequest:(OsrApi)->JSONObject={source->source.cashReceipts()}
    private var cashReceiptSubmit:(OsrApi,OsrCashReceipt.Submission)->JSONObject={source,receipt->source.submitCashReceipt(receipt)}
    private var openingCashReceipt=false

    private lateinit var vault:OsrSessionVault
    private val idleHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private val idleCheck=Runnable{checkIdle()}
    private var restoring=false
    private var awaitingRetry=false
    private var lastSessionCheck=0L
    private var keepingAlive=false
    private val sessionDialogs=java.util.Collections.newSetFromMap(java.util.WeakHashMap<android.app.Dialog,Boolean>())
    private val executor=Executors.newSingleThreadExecutor()
    private val updatesExecutor=Executors.newSingleThreadExecutor()
    private lateinit var updater:OsrUpdate
    private var updateRelease:OsrUpdate.Release?=null
    private var checkingUpdate=false
    private var downloadingUpdate=false
    private var installingUpdate=false
    private var activityResumed=false
    private var giftRevealGeneration=0L
    private var giftRevealReset:(()->Unit)?=null
    private var giftRevealTarget:TextView?=null
    private var giftRevealPending=false
    private val giftFormHiders=java.util.WeakHashMap<EditText,()->Unit>()
    private var giftDetailRequest:(String)->JSONObject={key->api.detail(sections.first{it.key=="gift_cards"},key)}
    private val installHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private val installPoll=Runnable{refreshInstallSession()}
    private var waitingInstallPermission=false
    private var downloadPercent=0
    private var appliedUpdateVersion:String?=null
    private var updateChecked=false
    private var updateStatus="Check for a new version"
    private var updateButton:Button?=null
    private var updateText:TextView?=null
    private var updateProgress:ProgressBar?=null
    private var appearance=OsrAppearance()
    private val navy=Color.rgb(11,23,43)
    private val ink get()=if(appearance.dark)0xffe8edf5.toInt() else 0xff0f172a.toInt()
    private val muted get()=if(appearance.dark)0xffb4c1d2.toInt() else 0xff64748b.toInt()
    private val accent get()=appearance.palette.primary
    private val gold get()=if(appearance.dark)appearance.palette.light else accent
    private val goldLight get()=appearance.palette.light
    private val goldBg get()=if(appearance.dark)appearance.palette.deep else appearance.palette.pale
    private val white=Color.WHITE
    private val surface get()=if(appearance.dark)0xff172331.toInt() else white
    private val bg get()=if(appearance.dark)0xff0e1723.toInt() else 0xfff8fafc.toInt()
    private val tableHeader get()=if(appearance.dark)0xff263344.toInt() else 0xfff1f5f9.toInt()
    private val green get()=if(appearance.dark)0xff86efac.toInt() else 0xff16a34a.toInt()
    private val amber get()=if(appearance.dark)0xfffbbf24.toInt() else 0xffd97706.toInt()
    private val red get()=if(appearance.dark)0xfffda4af.toInt() else 0xffe11d48.toInt()
    private lateinit var content:LinearLayout
    private lateinit var grid:LinearLayout
    private lateinit var chartsBox:LinearLayout
    private lateinit var alertsBox:LinearLayout
    private lateinit var reminderBox:LinearLayout
    private var reminderData=JSONObject()
    private var reminderFetchedAt=0L
    private var reminderLoading=false
    private var reminderError=""
    private var notificationSwitch:Switch?=null
    private var settingsAlertRefresh:(()->Unit)?=null
    private lateinit var analyticsBox:LinearLayout
    private lateinit var dashboardNotice:TextView
    private var dashboard=JSONObject()
    private var fullDashboard=false
    private var analyticsPage=0
    private var cacheKey=""
    private var cachedReadOnly=false
    private var cachedScope=""
    private var cachedSaved=0L
    private val border get()=if(appearance.dark)0xff35465a.toInt() else 0xffe2e8f0.toInt()
    private fun panelBg(radius:Int=10)=GradientDrawable().apply{setColor(surface);cornerRadius=dp(radius).toFloat();setStroke(dp(1),border)}
    private fun jsonRows(arr:JSONArray?):List<JSONObject> = if(arr==null) emptyList() else (0 until arr.length()).mapNotNull{arr.optJSONObject(it)}
    private fun groupKey(s:Section=active)=when(s.key){"orders"->"orders";"gift_cards"->"gift_cards";"bank_accounts","debit_cards","cash_deposits"->"banking";else->"billing"}
    private fun periodYear()=yearValues[chosenYear.coerceIn(0,yearValues.lastIndex)]
    private fun periodKey()=groupKey()+"/"+periodYear()+"/"+(if(monthly)monthValues[chosenMonth.coerceIn(0,11)] else 0)

    private lateinit var table:LinearLayout
    private lateinit var tableScroll:HorizontalScrollView
    private lateinit var pages:TextView
    private lateinit var prev:Button
    private lateinit var next:Button
    private lateinit var month:Spinner
    private lateinit var year:Spinner
    private lateinit var filterPanel:LinearLayout
    private lateinit var monthButton:Button
    private lateinit var yearButton:Button
    private var monthly=false
    private var page=0
    private var pageSize=10
    private var sortKey=""
    private var sortDesc=true
    private var statusFilter=""
    private val tableFilters=mutableMapOf<String,OsrTableFilters.State>()
    private lateinit var tableFilterButton:Button
    private lateinit var recordBox:LinearLayout
    private lateinit var homeScroll:ScrollView
    private val statusChips=mutableMapOf<String,Button>()
    private fun filterState(section:String)=tableFilters.getOrPut(section){OsrTableFilters.State()}
    private fun filterTitle(section:String)=filterState(section).count().let{if(it==0)"Filter" else "Filter ($it)"}
    private var userEmail=""
    private var drawer:View?=null
    private var ready=false
    private var loading=false
    private var loadError=false
    private val today=Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
    private val fiscalStart=today.get(Calendar.YEAR)-(if(today.get(Calendar.MONTH)<3)1 else 0)
    private val yearValues=(fiscalStart downTo minOf(2022,fiscalStart)).toList()
    private val monthValues=listOf(4,5,6,7,8,9,10,11,12,1,2,3)
    // A financial year starts in April; historical years retain all months.
    private fun selectableMonths(fy:Int=periodYear()):List<Int>{
        val now=Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
        val currentYear=now.get(Calendar.YEAR)
        val currentMonth=now.get(Calendar.MONTH)+1
        return monthValues.filter { m -> (if(m<4) fy+1 else fy)*12+m <= currentYear*12+currentMonth }
    }
    private fun monthLabels()=selectableMonths().map{java.text.DateFormatSymbols(Locale.US).months[it-1]}
    private var chosenYear=0
    private var chosenMonth=monthValues.indexOf(today.get(Calendar.MONTH)+1)
    private lateinit var root:LinearLayout
    private lateinit var summary:TextView
    private lateinit var search:EditText
    private lateinit var progress:ProgressBar
    private lateinit var add:Button
    private lateinit var refresh:Button
    private var active=sections[0]
    private var rows:List<JSONObject> = emptyList()
    private var visibleRows:List<JSONObject> = emptyList()
    private lateinit var tablePdfButton:ImageButton
    private var pendingTablePdf:OsrTablePdf.Snapshot?=null
    private var pendingPdfOwner=""
    private var pdfPickerInterrupted=false
    private var pdfExporting=false
    private val pdfExecutor=Executors.newSingleThreadExecutor()
    private val TABLE_PDF_REQUEST=756
    private var requestGeneration=0
    private var loggedIn=false
    private var pendingFilePreview:((List<Uri>)->Unit)?=null
    private var activeAttachmentPreview:OsrAttachmentPreview?=null
    private val attachmentMergeExecutor=Executors.newSingleThreadExecutor()
    private var pullStatus:TextView?=null
    private var pullRefreshing=false
    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
    private fun rounded(c:Int,r:Int=14)=GradientDrawable().apply{setColor(c);cornerRadius=dp(r).toFloat()}
    private fun uiFont(medium:Boolean=false)=appearance.font(medium)
    private fun uiSize(size:Float)=(size*0.92f*appearance.scale).coerceAtLeast(9f)
    private fun controlSize(size:Float)=size*appearance.scale
    private fun txt(value:String,size:Float=14f,color:Int=ink,bold:Boolean=false)=TextView(this).apply{
        text=value;textSize=uiSize(size);setTextColor(color);typeface=uiFont(bold);includeFontPadding=false
    }
    private fun icon(name:String,color:Int=gold,size:Int=18)=OsrIcon(name,color,dp(size)).apply{setBounds(0,0,dp(size),dp(size))}
    private fun Button.withIcon(name:String,color:Int=gold,size:Int=18){
        setCompoundDrawablesRelative(icon(name,color,size),null,null,null);compoundDrawablePadding=dp(7)
    }
    private fun button(value:String,primary:Boolean=true)=Button(this).apply{
        text=value;isAllCaps=false;textSize=controlSize(12f);typeface=uiFont(true);includeFontPadding=false;setTextColor(if(primary)white else gold)
        background=rounded(if(primary)accent else goldBg,6);minHeight=dp(40);minimumHeight=0;minWidth=0;minimumWidth=0
        setPadding(dp(10),0,dp(10),0)
    }
    private fun gradient(r:Int=0)=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(accent,appearance.blend(accent,Color.BLACK,0.23f))).apply{cornerRadius=dp(r).toFloat()}
    private fun fieldBackground()=GradientDrawable().apply{setColor(surface);cornerRadius=dp(8).toFloat();setStroke(dp(1),border)}
    private fun centered(value:String,size:Float,color:Int,bold:Boolean=false)=txt(value,size,color,bold).apply{gravity=Gravity.CENTER}
    private fun space(parent:LinearLayout,h:Int){parent.addView(View(this),LinearLayout.LayoutParams(-1,dp(h)))}
    private fun groupTitle(s:Section=active)=when(s.key){
        "orders"->"Orders Management";"gift_cards"->"Gift Card Management"
        "bank_accounts","cash_deposits","debit_cards"->"Bank & Cash Deposits"
        else->"Credit Card & Bill Payments"
    }
    private fun groupSections()=sections.filter{groupTitle(it)==groupTitle()}
    private fun sectionTitle(s:Section=active)=when(s.key){
        "orders"->"Orders Management";"gift_cards"->"Gift Card Management";else->s.title
    }
    private fun sectionIcon(s:Section=active)=when(s.key){
        "orders"->"orders";"gift_cards"->"gift";"bank_accounts"->"bank";"cash_deposits"->"money";else->"card"
    }
    // Website-style gold section bars, adapted to the compact native layout.
    private fun tableExportIcon(light:Boolean=true,action:()->Unit)=ImageButton(this).apply{
        setImageDrawable(icon("pdf",if(light)white else gold,22));scaleType=ImageView.ScaleType.CENTER_INSIDE
        background=rounded(if(light)Color.TRANSPARENT else goldBg,8)
        contentDescription="Export table as PDF";setOnClickListener{action()}
        if(android.os.Build.VERSION.SDK_INT>=26)tooltipText=contentDescription
    }
    private fun pdfPeriod():String{
        val fy=periodYear()
        return if(monthly)java.text.DateFormatSymbols(Locale.US).months[monthValues[chosenMonth.coerceIn(0,11)]-1]+" "+(if(monthValues[chosenMonth.coerceIn(0,11)]<4)fy+1 else fy) else "Financial year $fy–"+(fy+1)
    }
    private fun chooseTablePdf(title:String,headers:List<String>,count:Int,cell:(Int,Int)->String,period:String=pdfPeriod(),note:String="",widths:List<Int> = headers.map{140}){
        if(!loggedIn||isDestroyed||cachedReadOnly||loading||loadError||pdfExporting||pendingTablePdf!=null)return
        if(count==0){toast("No records to export.");return}
        if(count>10000){toast("Select a smaller date range or apply filters.");return}
        try{
            val snapshot=OsrTablePdf.Snapshot(title,period,headers,List(count){i->List(headers.size){j->cell(i,j)}},note,widths)
            pendingTablePdf=snapshot;pendingPdfOwner=userEmail;pdfPickerInterrupted=false
            val name=title.replace(Regex("[^A-Za-z0-9]+"),"-").trim('-')+"-"+SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())+".pdf"
            val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type="application/pdf";putExtra(Intent.EXTRA_TITLE,name)}
            startActivityForResult(intent,TABLE_PDF_REQUEST)
        }catch(e:Exception){pendingTablePdf=null;pendingPdfOwner="";toast(e.message?:"Unable to prepare PDF.")}
    }
    private fun handleTablePdf(uri:Uri?){
        val snapshot=pendingTablePdf;val owner=pendingPdfOwner;pendingTablePdf=null;pendingPdfOwner=""
        val interrupted=pdfPickerInterrupted;pdfPickerInterrupted=false
        if(uri!=null&&(interrupted||snapshot==null)){toast("Export interrupted. Sign in if needed and export the table again.");return}
        if(uri==null||uri.scheme!="content"||snapshot==null||!loggedIn||owner!=userEmail||isDestroyed)return
        pdfExporting=true;toast("Creating table PDF…")
        pdfExecutor.execute{
            val result=runCatching{
                val tmp=java.io.File.createTempFile("osr-table-",".pdf",cacheDir)
                try{
                    tmp.outputStream().use{OsrTablePdf.write(snapshot,it)}
                    require(tmp.length()>0 && tmp.length()<=50L*1024*1024){"PDF is too large. Narrow the filters and retry."}
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    contentResolver.openOutputStream(uri,"w")?.use{target->tmp.inputStream().use{it.copyTo(target)}}?:throw java.io.IOException("Unable to save PDF.")
                }finally{tmp.delete()}
            }
            runOnUiThread{pdfExporting=false;if(!isDestroyed&&loggedIn&&owner==userEmail)toast(if(result.isSuccess)"Table PDF saved." else result.exceptionOrNull()?.message?:"PDF export failed.")}
        }
    }
    private fun sectionHeader(title:String,glyph:String,tail:TextView?=null):LinearLayout=row().apply{
        background=gradient();minimumHeight=dp(44);setPadding(dp(12),dp(10),dp(12),dp(10))
        val symbol=ImageView(this@MainActivity).apply{setImageDrawable(icon(glyph,white,19));scaleType=ImageView.ScaleType.CENTER_INSIDE;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        addView(symbol,LinearLayout.LayoutParams(dp(21),dp(21)).apply{rightMargin=dp(9)})
        val heading=txt(title,16f,white,true).apply{if(android.os.Build.VERSION.SDK_INT>=28)isAccessibilityHeading=true}
        addView(heading,LinearLayout.LayoutParams(0,-2,1f))
        if(tail!=null)addView(tail,LinearLayout.LayoutParams(-2,-2).apply{leftMargin=dp(8)})
    }
    private fun header(menu:Boolean):LinearLayout {
        val top=row().apply{setPadding(dp(12),dp(8),dp(12),dp(8));setBackgroundColor(surface)}
        if(menu)top.addView(button("",false).apply{withIcon("menu");gravity=Gravity.CENTER;setPadding(dp(13),0,dp(13),0);contentDescription="Open navigation";setOnClickListener{toggleDrawer()}},LinearLayout.LayoutParams(dp(46),dp(44)).apply{rightMargin=dp(10)})
        val middle=column().apply{gravity=Gravity.CENTER_VERTICAL}
        middle.addView(txt(groupTitle(),20f,ink,true))
        middle.addView(txt("Manage your OSR records",12f,muted))
        top.addView(middle,LinearLayout.LayoutParams(0,-2,1f))
        top.addView(button("",false).apply{
            withIcon(if(appearance.dark)"sun" else "moon",gold,20);setPadding(dp(11),0,dp(11),0);gravity=Gravity.CENTER
            contentDescription=if(appearance.dark)"Switch to light mode" else "Switch to dark mode"
            setOnClickListener{
                val query=if(::search.isInitialized)search.text.toString() else ""
                appearance=appearance.copy(dark=!appearance.dark);appearance.save(this@MainActivity);applyAppearanceTheme()
                showHome();if(query.isNotBlank()&&::search.isInitialized)search.setText(query)
            }
        },LinearLayout.LayoutParams(dp(42),dp(44)).apply{rightMargin=dp(6)})
        top.addView(button("",false).apply{withIcon("settings",gold,20);setPadding(dp(12),0,dp(12),0);gravity=Gravity.CENTER;contentDescription="Settings";setOnClickListener{showSettings()}},LinearLayout.LayoutParams(dp(44),dp(44)))
        return top
    }
    private fun column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun label(field:String)=field.replace("_"," ").replaceFirstChar{it.uppercase()}
    private fun value(obj:JSONObject,key:String)=obj.optString(key,"").let{if(it=="null")"" else it}
    private fun money(n:Double)=IndianNumbers.money(n)
    private fun dateToday()=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())
    // Display dates only; API payloads, filters and sorting keep their original ISO values.
    private fun displayDateText(raw:String):String {
        val input=raw.trim()
        val iso=Regex("^([0-9]{4}-[0-9]{2}-[0-9]{2})(?:[T ].*)?$").matchEntire(input)?.groupValues?.get(1)
        val numeric=Regex("^([0-9]{2})[/\\-]([0-9]{2})[/\\-]([0-9]{4})$").matchEntire(input)
        val source=iso?:numeric?.let{it.groupValues[3]+"-"+it.groupValues[2]+"-"+it.groupValues[1]}?:return raw
        return runCatching{
            val date=SimpleDateFormat("yyyy-MM-dd",Locale.US).apply{isLenient=false}.parse(source)!!
            SimpleDateFormat("dd MMM yyyy",Locale.ENGLISH).format(date)
        }.getOrDefault(raw)
    }
    private val displayedDateFields=setOf("order_date","order_delivered","stock_out_as_date","cash_in_as_date","deposit_date","payment_date","expiry_date","updated_at")
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    private fun applyAppearanceTheme(){
        val name=if(appearance.dark)"Theme.WebsiteToAPK.Dark" else "Theme.WebsiteToAPK"
        val id=resources.getIdentifier(name,"style",packageName)
        setTheme(if(id!=0)id else if(appearance.dark)android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
    }
    override fun onSaveInstanceState(outState:Bundle){
        outState.putBoolean("tablePdfInPicker",pendingTablePdf!=null||pdfPickerInterrupted)
        super.onSaveInstanceState(outState)
    }
    override fun onCreate(state:Bundle?){
        pdfPickerInterrupted=state?.getBoolean("tablePdfInPicker",false)==true
        appearance=OsrAppearance.load(this);applyAppearanceTheme()
        super.onCreate(state)
        OsrAttachmentMerge.prune(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.statusBarColor=navy;window.navigationBarColor=navy
        vault=OsrSessionVault(this);api=newApi();updater=OsrUpdate(this)
        appliedUpdateVersion=updater.appliedVersion();appliedUpdateVersion?.let{updateStatus="Update applied · v"+it}
        restoreSession()
    }
    private fun newApi()=OsrApi(this,vault){source->runOnUiThread{if(!isDestroyed&&loggedIn&&api===source)lockSession(true)}}
    private fun restoreSession(){
        if(restoring)return
        restoring=true;awaitingRetry=false;setRoot()
        root.addView(blockingOverlay("VERIFYING SESSION...","Checking your existing sign-in"),LinearLayout.LayoutParams(-1,-1))
        val current=api
        executor.execute{
            // Read/decrypt only on the worker, and read the display snapshot only after
            // the authenticated server session endpoint accepts the saved cookie.
            val saved=runCatching{vault.restore()}.getOrNull()
            val result=if(saved==null)Result.failure<JSONObject?>(SessionExpired()) else runCatching{
                current.restore(saved);vault.cachedDashboard()
            }
            runOnUiThread{
                if(isDestroyed||api!==current)return@runOnUiThread
                restoring=false
                if(saved!=null&&result.isSuccess&&vault.remaining()>0){
                    enterSession(saved.email,result.getOrNull())
                }else if(result.exceptionOrNull() is SessionExpired||vault.remaining()<=0){
                    lockSession(false)
                }else{
                    // No private data is displayed on a retryable connection failure.
                    awaitingRetry=true;setRoot();root.gravity=Gravity.CENTER
                    root.addView(txt("Unable to verify your existing session.",14f,ink,true))
                    root.addView(button("Retry",true).apply{setOnClickListener{restoreSession()}})
                    root.addView(button("Sign in again",false).apply{setOnClickListener{lockSession(false)}})
                    idleHandler.removeCallbacks(idleCheck)
                    idleHandler.postDelayed(idleCheck,vault.remaining().coerceAtLeast(1))
                }
            }
        }
    }
    private fun enterSession(email:String,cached:JSONObject?=null){
        userEmail=email;OsrNotifications.activate(this,email);reminderData=JSONObject()
        reminderFetchedAt=0L;reminderLoading=false;reminderError="";loggedIn=true
        lastSessionCheck=android.os.SystemClock.elapsedRealtime()
        if(cached!=null)restoreDashboardCache(cached)
        showHome();checkIdle()
    }
    private fun restoreDashboardCache(cached:JSONObject){
        val sect=sections.firstOrNull{it.key==cached.optString("section")}?:return
        val parts=cached.optString("scope").split("/")
        if(parts.size!=3||parts[0]!=groupKey(sect))return
        val fy=parts[1].toIntOrNull()?:return
        val m=parts[2].toIntOrNull()?:return
        val idx=yearValues.indexOf(fy)
        if(idx<0||m!=0&&m !in selectableMonths(fy))return
        val data=cached.optJSONObject("dashboard")?:return
        if(data.optJSONObject("tables")?.optJSONArray(sect.key)==null)return
        active=sect;chosenYear=idx;monthly=m!=0;chosenMonth=if(monthly)monthValues.indexOf(m) else monthValues.indexOf(selectableMonths(fy).last())
        dashboard=data;fullDashboard=true;cacheKey=periodKey();cachedScope=cacheKey
        cachedReadOnly=true;cachedSaved=cached.optLong("saved")
    }
    private fun checkIdle(){
        idleHandler.removeCallbacks(idleCheck)
        if(restoring||(!loggedIn&&!awaitingRetry))return
        val remaining=vault.remaining()
        if(remaining<=0){lockSession(true);return}
        if(activityResumed)idleHandler.postDelayed(idleCheck,remaining)
    }
    private fun noteActivity(){
        if(!loggedIn||!activityResumed)return
        if(!vault.touch()){lockSession(true);return}
        checkIdle()
        val n=android.os.SystemClock.elapsedRealtime()
        // Refresh the real server session only on genuine user interaction, not on a timer.
        if(!keepingAlive&&n-lastSessionCheck>=5*60*1000L){
            keepingAlive=true;lastSessionCheck=n;val current=api
            executor.execute{
                val result=runCatching{current.keepAlive()}
                runOnUiThread{if(!isDestroyed&&api===current){keepingAlive=false;if(result.exceptionOrNull() is SessionExpired)lockSession(true)}}
            }
        }
    }
    override fun onUserInteraction(){super.onUserInteraction();noteActivity()}
    private fun trackSessionDialog(dialog:android.app.Dialog){
        if(!sessionDialogs.add(dialog))return
        val w=dialog.window?:return
        val cb=w.callback?:return
        w.callback=object:android.view.Window.Callback by cb{
            override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean{
                noteActivity();return loggedIn&&cb.dispatchTouchEvent(event)
            }
            override fun dispatchKeyEvent(event:android.view.KeyEvent):Boolean{
                noteActivity();return loggedIn&&cb.dispatchKeyEvent(event)
            }
        }
    }
    private fun trackInput(edit:EditText){
        edit.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){if(edit.hasFocus()&&edit.hasWindowFocus())noteActivity()}
            override fun afterTextChanged(e:Editable?){}
        })
    }
    private fun lockSession(notify:Boolean,logout:Boolean=false){
        idleHandler.removeCallbacks(idleCheck)
        val old=api
        vault.clear();loggedIn=false;restoring=false;awaitingRetry=false;keepingAlive=false;requestGeneration++;hideGiftSecrets()
        // Close private dialogs, including form/popup windows, before replacing the dashboard.
        sessionDialogs.toList().forEach{runCatching{it.dismiss()}};sessionDialogs.clear()
        hideFormBlocker();activeAttachmentPreview?.close();activeAttachmentPreview=null
        pendingFilePreview=null;settingsAlertRefresh=null;notificationSwitch=null
        reminderData=JSONObject();reminderFetchedAt=0L;reminderLoading=false;reminderError="";cachedReadOnly=false;cachedScope="";cachedSaved=0L
        userEmail="";if(logout)OsrNotifications.logout(this)
        api=newApi()
        if(logout)executor.execute{runCatching{old.logout()}}
        else old.clear()
        showLogin()
        if(notify)toast("Session expired. Sign in again.")
    }
    private fun setRoot():LinearLayout {
        root=column().apply{setBackgroundColor(bg);fitsSystemWindows=true}
        setContentView(root);return root
    }
    // Native reconstruction of OSR templates/login.html and static/css/style.css.
    private fun loginIcon(name:String,color:Int):ImageView=ImageView(this).apply{
        val res=resources.getIdentifier("osr_login_"+name,"drawable",packageName)
        if(res!=0)setImageResource(res)
        imageTintList=android.content.res.ColorStateList.valueOf(color)
        scaleType=ImageView.ScaleType.FIT_CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun loginText(value:String,size:Float,color:Int,bold:Boolean=false)=centered(value,size,color,bold).apply{
        textSize=controlSize(size);includeFontPadding=false;typeface=uiFont(bold)
    }
    // Shared visual treatment for login and blocking form operations.
    private fun blockingOverlay(title:String,message:String):FrameLayout {
        val overlay=FrameLayout(this).apply{
            setBackgroundColor(0xb3000000.toInt());isClickable=true;isFocusable=true;isFocusableInTouchMode=true
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val panel=column().apply{gravity=Gravity.CENTER;setPadding(dp(16),0,dp(16),0)}
        panel.addView(ProgressBar(this).apply{indeterminateTintList=android.content.res.ColorStateList.valueOf(white)},LinearLayout.LayoutParams(dp(44),dp(44)))
        space(panel,15);panel.addView(loginText(title,15.6f,white,true).apply{letterSpacing=0.04f})
        space(panel,8);panel.addView(loginText(message,13f,white))
        overlay.addView(panel,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
        return overlay
    }
    private var formBlocker:android.app.Dialog?=null
    private fun showFormBlocker(form:android.app.Dialog,title:String,message:String){
        val keyboard=getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        form.window?.decorView?.let{keyboard.hideSoftInputFromWindow(it.windowToken,0)}
        form.currentFocus?.clearFocus()
        val overlay=blockingOverlay(title,message)
        val blocker=android.app.Dialog(this).apply{
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setCancelable(false);setCanceledOnTouchOutside(false)
            setContentView(overlay)
            window?.apply{
                setBackgroundDrawableResource(android.R.color.transparent)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
            show()
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
            overlay.requestFocus()
        }
        formBlocker=blocker
    }
    private fun hideFormBlocker(){
        formBlocker?.dismiss();formBlocker=null
    }
    private data class LoginField(val box:FrameLayout,val input:EditText,val feedback:TextView,val refresh:(Boolean)->Unit)
    private fun loginInput(h:String,iconName:String,type:Int):LoginField {
        val subtle=muted;val fill=surface;val dark=ink
        val container=FrameLayout(this)
        val isPassword=(type and InputType.TYPE_MASK_VARIATION)==InputType.TYPE_TEXT_VARIATION_PASSWORD
        val input=EditText(this).apply{
            setSingleLine(true);inputType=type
            if(isPassword)transformationMethod=android.text.method.PasswordTransformationMethod.getInstance()
            textSize=controlSize(13f);typeface=uiFont();setTextColor(dark);setHintTextColor(Color.TRANSPARENT)
            hint=h;setPadding(dp(11),dp(15),dp(if(isPassword)54 else 11),0)
            setBackgroundColor(Color.TRANSPARENT);includeFontPadding=false
            isSaveEnabled=false
            if(android.os.Build.VERSION.SDK_INT>=26)importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        container.addView(input,FrameLayout.LayoutParams(-1,-1))
        val labelRow=row().apply{gravity=Gravity.CENTER_VERTICAL;isClickable=false;isFocusable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS}
        val symbol=loginIcon(iconName,subtle);labelRow.addView(symbol,LinearLayout.LayoutParams(dp(13),dp(13)).apply{rightMargin=dp(7)})
        val label=txt(h,13f,subtle).apply{textSize=controlSize(13f);includeFontPadding=false}
        labelRow.addView(label)
        container.addView(labelRow,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START).apply{leftMargin=dp(11)})
        if(isPassword){
            var revealed=false
            val toggle=ImageButton(this).apply{
                background=rounded(Color.TRANSPARENT,6);setPadding(dp(12),dp(12),dp(12),dp(12))
                scaleType=ImageView.ScaleType.CENTER_INSIDE
                isFocusable=true;isClickable=true;contentDescription="Show password"
                setImageDrawable(icon("eye",gold,20))
            }
            toggle.setOnClickListener{
                val start=input.selectionStart.coerceIn(0,input.length())
                val end=input.selectionEnd.coerceIn(0,input.length())
                revealed=!revealed
                input.transformationMethod=if(revealed)null else android.text.method.PasswordTransformationMethod.getInstance()
                input.setSelection(start,end)
                toggle.setImageDrawable(icon(if(revealed)"eye_off" else "eye",gold,20))
                toggle.contentDescription=if(revealed)"Hide password" else "Show password"
            }
            container.addView(toggle,FrameLayout.LayoutParams(dp(48),-1,Gravity.END or Gravity.CENTER_VERTICAL))
        }
        val feedback=txt("",11f,red).apply{setPadding(dp(2),dp(3),0,0);visibility=View.GONE}
        var invalid=false
        fun update(showError:Boolean){
            invalid=showError
            val raised=input.hasFocus()||input.text.isNotEmpty()
            val lp=labelRow.layoutParams as FrameLayout.LayoutParams
            lp.topMargin=dp(if(raised)7 else 17);labelRow.layoutParams=lp
            label.textSize=controlSize(if(raised)10f else 13f)
            symbol.layoutParams=LinearLayout.LayoutParams(dp(if(raised)10 else 13),dp(if(raised)10 else 13)).apply{rightMargin=dp(7)}
            container.background=GradientDrawable().apply{setColor(fill);cornerRadius=dp(6).toFloat();setStroke(dp(if(input.hasFocus()||invalid)2 else 1),if(invalid)red else if(input.hasFocus())gold else border)}
        }
        input.setOnFocusChangeListener{_,_->update(invalid)}
        input.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){if(invalid){feedback.visibility=View.GONE;update(false)}else update(invalid)}
            override fun afterTextChanged(e:Editable?){}
        })
        update(false)
        return LoginField(container,input,feedback,{update(it)})
    }
    private fun renderUpdateControls(){
        if(isDestroyed)return
        updateText?.text="Installed v"+updater.currentVersion()+" · "+updateStatus
        updateButton?.apply{
            text=when{
                checkingUpdate->"Checking…"
                downloadingUpdate->if(downloadPercent==100)"Verifying APK…" else "Downloading $downloadPercent%"
                waitingInstallPermission->"Allow installation"
                installingUpdate->"Installing…"
                updateRelease!=null->"Install v"+updateRelease!!.version
                else->"Check for updates"
            }
            isEnabled=!checkingUpdate&&!downloadingUpdate&&!installingUpdate&&!waitingInstallPermission
        }
        updateProgress?.apply{
            visibility=if(downloadingUpdate||installingUpdate)View.VISIBLE else View.GONE
            isIndeterminate=installingUpdate||downloadPercent==100
            if(!isIndeterminate)progress=downloadPercent
        }
    }
    private fun checkUpdate(){
        if(checkingUpdate||downloadingUpdate||installingUpdate||waitingInstallPermission)return
        checkingUpdate=true;updateStatus="Checking GitHub…";renderUpdateControls()
        updatesExecutor.execute{
            val result=runCatching{updater.check()}
            runOnUiThread{if(!isDestroyed){
                checkingUpdate=false;updateChecked=true
                result.onSuccess{updateRelease=it;updateStatus=if(it==null)appliedUpdateVersion?.let{v->"Update applied · v"+v+" · Up to date"}?:"Up to date" else "New version "+it.version+" available"}
                    .onFailure{updateStatus="Check failed. Tap to retry."}
                renderUpdateControls()
            }}
        }
    }
    // The install receiver only records status. Foreground OSR launches Android's
    // confirmation Intent if and only if Android says user action is required.
    private fun refreshInstallSession(){
        installHandler.removeCallbacks(installPoll)
        if(isDestroyed||!::updater.isInitialized)return
        val applied=updater.appliedVersion()
        if(applied!=null&&applied!=appliedUpdateVersion){
            appliedUpdateVersion=applied;updateRelease=null;installingUpdate=false
            updateStatus="Update applied · v"+applied;renderUpdateControls()
        }
        val state=updater.sessionState()?:return
        when(state.status){
            "installing","confirming"->{
                installingUpdate=true
                updateStatus=if(state.status=="confirming")"Waiting for Android confirmation…" else "Installing verified update…"
            }
            "confirmation"->{
                if(!updater.confirmationAvailable(state.id)){
                    // Process recreation can lose Android's transient confirmation Intent.
                    // Abandon that incomplete session; the next explicit Install creates a fresh one.
                    updater.abandonPendingSession()
                    installingUpdate=false
                    updateStatus="Confirmation needs to be refreshed. Tap Install to retry."
                }else{
                    installingUpdate=true;updateStatus="Android confirmation required"
                    if(activityResumed&&loggedIn&&updateButton?.isShown==true){
                        val confirm=updater.confirmationIntent(state.id)
                        if(confirm!=null)runCatching{startActivity(confirm)}.onFailure{
                            updater.abandonPendingSession();installingUpdate=false
                            updateStatus="Unable to open Android confirmation. Tap Install to retry."
                        }
                    }
                }
            }
            "success"->{
                // Do not claim application until the installed version has been checked.
                installingUpdate=true;updateStatus="Applying update · reopen OSR after Android finishes"
            }
            else->{
                updater.abandonPendingSession();installingUpdate=false
                updateStatus=state.message.ifBlank{"Installation not completed. Tap Install to retry."}
            }
        }
        renderUpdateControls()
        if(activityResumed&&installingUpdate&&state.status!="success")installHandler.postDelayed(installPoll,500)
    }
    override fun onResume(){
        super.onResume();activityResumed=true;checkIdle();refreshInstallSession();if(loggedIn)refreshReminders()
    }
    override fun onPause(){
        activityResumed=false;hideGiftSecrets();idleHandler.removeCallbacks(idleCheck);installHandler.removeCallbacks(installPoll);super.onPause()
    }
    private fun startVerifiedInstall(release:OsrUpdate.Release){
        if(updater.supportsSessionUpdate()){
            installingUpdate=true;updateStatus="Installing verified update…";renderUpdateControls()
            updatesExecutor.execute{
                val result=runCatching{updater.installSession(release)}
                runOnUiThread{if(!isDestroyed){
                    result.onSuccess{refreshInstallSession()}.onFailure{
                        installingUpdate=false
                        updateStatus=it.message?.take(110)?:"Installation failed. Tap Install to retry."
                        renderUpdateControls()
                    }
                }}
            }
        }else{
            // Pre-Android 12 uses the normal Android package installer.
            installingUpdate=true;updateStatus="Installing v"+release.version+" · Confirm in Android";renderUpdateControls()
            updater.install(this,release)
        }
    }
    private fun installUpdate(){
        val release=updateRelease?:return checkUpdate()
        if(downloadingUpdate||checkingUpdate||installingUpdate||waitingInstallPermission)return
        downloadingUpdate=true;downloadPercent=0;updateStatus="Downloading official APK…";renderUpdateControls()
        updatesExecutor.execute{
            val result=runCatching{updater.download(release){percent->runOnUiThread{if(!isDestroyed){downloadPercent=percent;updateStatus=if(percent==100)"Verifying signed APK…" else "Downloading $percent%";renderUpdateControls()}}}}
            runOnUiThread{if(!isDestroyed){
                downloadingUpdate=false
                result.onSuccess{
                    downloadPercent=100;updateStatus="Verified APK · Ready to install"
                    if(updateButton?.isShown==true)runCatching{
                        if(updater.canInstall()){
                            startVerifiedInstall(release)
                        }else{
                            waitingInstallPermission=true;updateStatus="Allow installation for OSR in Android Settings";renderUpdateControls()
                            updater.install(this,release)
                        }
                    }.onFailure{
                        installingUpdate=false;waitingInstallPermission=false;updateStatus="Could not open Android installer. Tap Install to retry."
                    }
                }.onFailure{updateStatus=it.message?.take(110)?:"Update failed. Tap to retry."}
                renderUpdateControls()
            }}
        }
    }
    private fun addUpdateControls(panel:LinearLayout){
        val card=column().apply{background=panelBg(9);setPadding(dp(10),dp(10),dp(10),dp(10))}
        updateText=txt("",12f,muted).apply{gravity=Gravity.CENTER};card.addView(updateText)
        space(card,6)
        updateButton=button("Check for updates",false).apply{withIcon("refresh",gold,16);setOnClickListener{if(updateRelease!=null)installUpdate() else checkUpdate()}}
        card.addView(updateButton,LinearLayout.LayoutParams(-1,dp(44)))
        updateProgress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;progressTintList=android.content.res.ColorStateList.valueOf(accent);visibility=View.GONE}
        card.addView(updateProgress,LinearLayout.LayoutParams(-1,dp(5)).apply{topMargin=dp(6)})
        panel.addView(card);renderUpdateControls()
    }
    private fun showLogin(){
        val appVersion=updater.currentVersion()
        pendingTablePdf=null;pendingPdfOwner="";tableFilters.clear();pullStatus=null;pullRefreshing=false;activeAttachmentPreview?.close();activeAttachmentPreview=null;loggedIn=false;ready=false;updateText=null;updateButton=null;updateProgress=null;requestGeneration++;rows=emptyList();visibleRows=emptyList();drawer=null;cacheKey="";dashboard=JSONObject();fullDashboard=false
        setRoot();root.isFocusableInTouchMode=true;root.requestFocus()
        val compact=resources.configuration.screenWidthDp<=576
        val rem=13f
        val scroll=ScrollView(this).apply{isFillViewport=true;isVerticalScrollBarEnabled=false}
        root.addView(scroll,LinearLayout.LayoutParams(-1,-1))
        val pageColumn=column().apply{setBackgroundColor(bg)}
        scroll.addView(pageColumn,FrameLayout.LayoutParams(-1,-2))
        val top=row().apply{setPadding(dp(20),0,dp(20),0);setBackgroundColor(accent);elevation=dp(4).toFloat()}
        val left=FrameLayout(this)
        val logo=loginIcon("boxes_stacked",white).apply{background=rounded(0x33ffffff,12);setPadding(dp(12),dp(8),dp(12),dp(8))}
        left.addView(logo,FrameLayout.LayoutParams(dp(45),dp(40),Gravity.CENTER))
        top.addView(left,LinearLayout.LayoutParams(dp(60),-1))
        val middle=column().apply{gravity=Gravity.CENTER}
        middle.addView(loginText("Order Management System",if(compact)rem else 19.5f,white,true))
        top.addView(middle,LinearLayout.LayoutParams(0,-1,1f));top.addView(View(this),LinearLayout.LayoutParams(dp(60),-1))
        pageColumn.addView(top,LinearLayout.LayoutParams(-1,dp(80)))
        val main=column().apply{gravity=Gravity.CENTER;setPadding(dp(10),dp(15),dp(10),dp(15))}
        pageColumn.addView(main,LinearLayout.LayoutParams(-1,-2,1f))
        val wrap=column().apply{gravity=Gravity.CENTER;setPadding(dp(20),dp(20),dp(20),dp(20));background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(bg,tableHeader))}
        main.addView(wrap,LinearLayout.LayoutParams(-1,-2,1f))
        val card=column().apply{background=rounded(surface,20);clipToOutline=true;elevation=dp(11).toFloat()}
        val widthDp=(resources.configuration.screenWidthDp-60).coerceIn(240,450)
        wrap.addView(card,LinearLayout.LayoutParams(dp(widthDp),-2))
        val banner=column().apply{background=gradient();gravity=Gravity.CENTER;setPadding(dp(20),dp(30),dp(20),dp(30))}
        val shield=loginIcon("shield_halved",white)
        banner.addView(shield,LinearLayout.LayoutParams(dp(if(compact)33 else 39),dp(if(compact)33 else 39)))
        space(banner,15)
        banner.addView(loginText("WELCOME BACK!",if(compact)19.5f else 23.4f,white,true).apply{letterSpacing=0.09f})
        card.addView(banner)
        val panel=column().apply{setPadding(dp(if(compact)20 else 30),dp(if(compact)30 else 40),dp(if(compact)20 else 30),dp(if(compact)30 else 40))}
        card.addView(panel,LinearLayout.LayoutParams(-1,-2))
        panel.addView(loginText("ORDER MANAGEMENT SYSTEM",14f,ink,true).apply{letterSpacing=0.08f})
        space(panel,8)
        panel.addView(loginText("Please enter your credentials to access the dashboard",13f,muted).apply{setLineSpacing(dp(2).toFloat(),1f)})
        space(panel,30)
        val email=loginInput("Email Address","envelope",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val password=loginInput("Password","lock",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        password.input.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        email.input.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
        panel.addView(email.box,LinearLayout.LayoutParams(-1,dp(50)));panel.addView(email.feedback);space(panel,20)
        panel.addView(password.box,LinearLayout.LayoutParams(-1,dp(50)));panel.addView(password.feedback);space(panel,20)
        val sign=row().apply{gravity=Gravity.CENTER;background=gradient(12);isClickable=true;isFocusable=true;contentDescription="Sign In"}
        sign.addView(loginIcon("right_to_bracket",white),LinearLayout.LayoutParams(dp(14),dp(14)).apply{rightMargin=dp(8)})
        sign.addView(loginText("SIGN IN",14.3f,white,true).apply{letterSpacing=0.08f})
        panel.addView(sign,LinearLayout.LayoutParams(-1,dp(44)))
        val status=loginText("",12f,red).apply{visibility=View.GONE}
        panel.addView(status)
        space(panel,20)
        // Website's blue security information panel, including the full inactivity notice.
        val notice=row().apply{
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,if(appearance.dark)intArrayOf(0xff18344c.toInt(),0xff172f43.toInt()) else intArrayOf(0xffe3f2fd.toInt(),0xffbbdefb.toInt())).apply{cornerRadius=dp(8).toFloat()}
            clipToOutline=true;gravity=Gravity.CENTER_VERTICAL
        }
        notice.addView(View(this).apply{setBackgroundColor(0xff2196f3.toInt())},LinearLayout.LayoutParams(dp(4),-1))
        val noticeBody=row().apply{setPadding(dp(12),dp(15),dp(15),dp(15));gravity=Gravity.TOP}
        noticeBody.addView(loginIcon("circle_info",if(appearance.dark)0xff93c5fd.toInt() else 0xff1976d2.toInt()),LinearLayout.LayoutParams(dp(12),dp(12)).apply{topMargin=dp(2);rightMargin=dp(7)})
        val security=android.text.SpannableString("Security Notice: Your session will expire after 15 minutes of inactivity for security purposes.").apply{setSpan(android.text.style.StyleSpan(Typeface.BOLD),0,16,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}
        noticeBody.addView(txt("",11.7f,if(appearance.dark)0xffbfdbfe.toInt() else 0xff1976d2.toInt()).apply{text=security;includeFontPadding=false;setLineSpacing(dp(2).toFloat(),1f)},LinearLayout.LayoutParams(0,-2,1f))
        notice.addView(noticeBody,LinearLayout.LayoutParams(0,-2,1f));panel.addView(notice,LinearLayout.LayoutParams(-1,-2))
        val footer=loginText("© "+today.get(Calendar.YEAR)+" Order Management System v"+appVersion,11f,white).apply{background=gradient();setPadding(dp(8),0,dp(8),0)}
        pageColumn.addView(footer,LinearLayout.LayoutParams(-1,dp(60)))
        var submitting=false
        fun validate(f:LoginField,valid:Boolean,message:String):Boolean{
            f.refresh(!valid);f.feedback.text=message;f.feedback.visibility=if(valid)View.GONE else View.VISIBLE;return valid
        }
        fun submit(){
            if(submitting)return
            val user=email.input.text.toString().trim();val pass=password.input.text.toString()
            val emailOk=validate(email,android.util.Patterns.EMAIL_ADDRESS.matcher(user).matches(),"Please provide a valid email address.")
            val passOk=validate(password,pass.isNotBlank(),"Please provide your password.")
            if(!emailOk||!passOk){if(!emailOk)email.input.requestFocus() else password.input.requestFocus();return}
            submitting=true;sign.isEnabled=false;status.visibility=View.GONE
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)
            root.requestFocus()
            val overlay=blockingOverlay("AUTHENTICATING...","Please wait while we verify your credentials")
            val frame=root.parent as? ViewGroup;frame?.addView(overlay,ViewGroup.LayoutParams(-1,-1))
            executor.execute{
                try{api.login(user,pass);runOnUiThread{if(!isDestroyed){frame?.removeView(overlay);password.input.text.clear();enterSession(user)}}}
                catch(e:Exception){api.forget();runOnUiThread{if(!isDestroyed){frame?.removeView(overlay);submitting=false;sign.isEnabled=true;status.visibility=View.VISIBLE;status.text=if(e is SessionExpired)"Incorrect credentials or session expired." else (e.message?:"Login failed.")}}}
            }
        }
        sign.setOnClickListener{submit()}
        email.input.setOnEditorActionListener{_,action,_->if(action==android.view.inputmethod.EditorInfo.IME_ACTION_NEXT){password.input.requestFocus();true}else false}
        password.input.setOnEditorActionListener{_,action,_->if(action==android.view.inputmethod.EditorInfo.IME_ACTION_DONE){submit();true}else false}
    }
    private fun showSettings(){
        if(isDestroyed||!loggedIn)return
        val previousText=updateText;val previousButton=updateButton;val previousProgress=updateProgress
        val dialog=android.app.Dialog(this)
        val shell=column().apply{background=rounded(surface,14);clipToOutline=true}
        val close=button("×",false).apply{contentDescription="Close settings";setTextColor(white);background=rounded(Color.TRANSPARENT,6);setOnClickListener{dialog.dismiss()}}
        val header=sectionHeader("Settings","settings")
        header.addView(close,LinearLayout.LayoutParams(dp(36),dp(36)));shell.addView(header)
        val body=column().apply{setPadding(dp(14),dp(12),dp(14),dp(16))}
        val appearanceCard=column().apply{background=panelBg();setPadding(dp(12),dp(12),dp(12),dp(12))}
        addUpdateControls(appearanceCard)
        val settingsUpdateText=updateText
        space(appearanceCard,14)
        // A bounded dropdown presents at most five choices; every remaining choice is scrollable.
        class Choice(val labels:List<String>,initial:Int) {
            var selected=initial.coerceIn(0,labels.lastIndex)
                private set
            val picker=button("",false).apply{gravity=Gravity.START or Gravity.CENTER_VERTICAL;background=fieldBackground();setTextColor(ink);typeface=uiFont();setPadding(dp(10),0,dp(10),0)}
            fun setSelection(index:Int){selected=index.coerceIn(0,labels.lastIndex);picker.text=labels[selected]+"   ▾"}
            init {
                setSelection(selected)
                picker.setOnClickListener{
                    val popup=ListPopupWindow(this@MainActivity).apply{
                        anchorView=picker
                        isModal=true
                        width=picker.width
                        height=dp(minOf(5,labels.size)*44)
                        setBackgroundDrawable(rounded(surface,8))
                    }
                    val items=object:ArrayAdapter<String>(this@MainActivity,android.R.layout.simple_list_item_1,labels){
                        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View{
                            return txt((if(position==selected)"✓  " else "     ")+labels[position],13f,if(position==selected)gold else ink).apply{
                                gravity=Gravity.CENTER_VERTICAL;setPadding(dp(10),0,dp(8),0)
                                layoutParams=AbsListView.LayoutParams(-1,dp(44));maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                            }
                        }
                    }
                    popup.setAdapter(items)
                    popup.setOnItemClickListener{_,_,position,_->setSelection(position);popup.dismiss()}
                    popup.show()
                    popup.listView?.apply{divider=null;dividerHeight=0;setSelection(0);isVerticalScrollBarEnabled=true;isScrollbarFadingEnabled=false}
                }
            }
        }
        fun option(label:String,labels:List<String>,selected:Int):Choice{
            appearanceCard.addView(txt(label,13f,muted,true));space(appearanceCard,4)
            val choice=Choice(labels,selected)
            appearanceCard.addView(choice.picker,LinearLayout.LayoutParams(-1,dp(48)));space(appearanceCard,10)
            return choice
        }
        val theme=option("Colour theme",OsrAppearance.themes.map{it.name},appearance.theme)
        val fontSize=option("Font size",OsrAppearance.sizes,appearance.size)
        val fontStyle=option("Font style",OsrAppearance.styles,appearance.style)
        fun selection()=appearance.copy(theme=theme.selected,size=fontSize.selected,style=fontStyle.selected)
        body.addView(appearanceCard)
        space(body,12)
        val notificationCard=column().apply{background=panelBg();setPadding(dp(12),dp(12),dp(12),dp(12))}
        notificationCard.addView(txt("Alerts & notifications",16f,ink,true))
        space(notificationCard,8)
        val push=Switch(this).apply{text="Push notifications (on device)";typeface=uiFont();textSize=controlSize(13f);setTextColor(ink);isChecked=OsrNotifications.enabled(this@MainActivity)&&OsrNotifications.permitted(this@MainActivity)}
        notificationSwitch=push;notificationCard.addView(push,LinearLayout.LayoutParams(-1,dp(48)))
        notificationCard.addView(txt("Show Android reminders from the latest synced dates, even when the app is closed. Android may delay background reminders.",12f,muted))
        push.setOnCheckedChangeListener{_,checked->
            if(checked&&!OsrNotifications.permitted(this@MainActivity)){
                if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),941)
                }else{
                    OsrNotifications.setEnabled(this@MainActivity,false)
                    push.isChecked=false
                    toast("Enable OSR notifications in Android app settings.")
                }
            }else{
                OsrNotifications.setEnabled(this@MainActivity,checked)
                if(checked)refreshReminders(force=true)
            }
        }
        space(notificationCard,10)
        val telegram=Switch(this).apply{text="Telegram alerts";typeface=uiFont();textSize=controlSize(13f);setTextColor(ink)}
        val telegramStatus=txt("",12f,muted)
        notificationCard.addView(telegram,LinearLayout.LayoutParams(-1,dp(48)));notificationCard.addView(telegramStatus)
        var telegramUpdating=false
        fun syncTelegram(){
            val state=reminderData.optJSONObject("telegram")?:JSONObject()
            telegramUpdating=true
            telegram.isChecked=state.optBoolean("enabled")
            telegram.isEnabled=state.optBoolean("configured")
            telegramStatus.text=when{
                reminderLoading&&reminderData.length()==0->"Checking Telegram settings…"
                !state.optBoolean("configured")->"Telegram bot and private chat must be configured on OSR server."
                state.optBoolean("enabled")->"Enabled · server scheduled alerts"
                else->"Disabled"
            }
            telegramUpdating=false
        }
        telegram.setOnCheckedChangeListener{_,checked->
            if(telegramUpdating||!telegram.isEnabled)return@setOnCheckedChangeListener
            telegram.isEnabled=false;telegramStatus.text="Saving Telegram settings…"
            executor.execute{
                val result=runCatching{api.setTelegramAlerts(checked)}
                runOnUiThread{
                    if(isDestroyed||!loggedIn)return@runOnUiThread
                    result.onSuccess{answer->
                        val state=answer.optJSONObject("telegram")?:JSONObject().put("configured",true).put("enabled",checked)
                        reminderData.put("telegram",state);syncTelegram();toast("Telegram settings saved.")
                    }.onFailure{syncTelegram();toast(it.message?.take(120)?:"Unable to save Telegram settings.")}
                }
            }
        }
        settingsAlertRefresh={syncTelegram()}
        syncTelegram();space(notificationCard,10)
        notificationCard.addView(button("Sync latest reminders",false).apply{setOnClickListener{refreshReminders(force=true)}},LinearLayout.LayoutParams(-1,dp(42)))
        body.addView(notificationCard)

        val scroll=ScrollView(this).apply{addView(body)}
        shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));shell.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
        val footer=row().apply{setPadding(dp(10),dp(8),dp(10),dp(8))}
        footer.addView(button("Reset",false).apply{setOnClickListener{theme.setSelection(0);fontSize.setSelection(1);fontStyle.setSelection(0)}},LinearLayout.LayoutParams(-2,dp(44)))
        footer.addView(View(this),LinearLayout.LayoutParams(0,1,1f))
        footer.addView(button("Cancel",false).apply{setOnClickListener{dialog.dismiss()}},LinearLayout.LayoutParams(-2,dp(44)).apply{rightMargin=dp(6)})
        footer.addView(button("Save").apply{withIcon("save",white,15);setOnClickListener{
            val selected=selection();if(selected==appearance){dialog.dismiss();return@setOnClickListener}
            val query=if(::search.isInitialized)search.text.toString()else ""
            appearance=selected;selected.save(this@MainActivity);dialog.dismiss();applyAppearanceTheme()
            if(loggedIn){showHome();if(query.isNotBlank()&&::search.isInitialized)search.setText(query)}
            toast("Settings saved.")
        }},LinearLayout.LayoutParams(-2,dp(44)));shell.addView(footer)
        dialog.setOnDismissListener{
            settingsAlertRefresh=null;notificationSwitch=null
            if(updateText===settingsUpdateText){updateText=previousText;updateButton=previousButton;updateProgress=previousProgress;renderUpdateControls()}
        }
        dialog.setContentView(shell);dialog.show();trackSessionDialog(dialog);dialog.window?.apply{setBackgroundDrawableResource(android.R.color.transparent);setLayout(minOf(resources.displayMetrics.widthPixels-dp(24),dp(580)),minOf((resources.displayMetrics.heightPixels*0.87).toInt(),dp(760)))}
        refreshInstallSession();refreshReminders()
        if(!updateChecked&&!checkingUpdate&&!installingUpdate&&!waitingInstallPermission)checkUpdate()
    }
    private fun navPanel():ScrollView {
        val menu=column().apply{setBackgroundColor(navy);setPadding(dp(12),dp(22),dp(12),dp(20))}
        val brand=row();brand.addView(loginIcon("boxes_stacked",goldLight),LinearLayout.LayoutParams(dp(30),dp(30)).apply{rightMargin=dp(10)})
        brand.addView(txt("OSR Manager",19f,white,true));menu.addView(brand);space(menu,24)
        menu.addView(txt("WORKSPACE",10f,Color.rgb(148,163,184),true).apply{setPadding(dp(10),0,0,dp(8))})
        val destinations=listOf(sections[0],sections[1],sections[2],sections[5])
        destinations.forEachIndexed{i,sec->
            val activeGroup=groupKey(sec)==groupKey()
            menu.addView(button(groupTitle(sec),activeGroup).apply{
                withIcon(listOf("orders","gift","bank","card")[i],goldLight,18);textSize=controlSize(12f);gravity=Gravity.CENTER_VERTICAL;setTextColor(if(activeGroup)white else Color.rgb(226,232,240))
                background=rounded(if(activeGroup)accent else navy,7)
                setOnClickListener{closeDrawer();switchSection(sec)}
            },LinearLayout.LayoutParams(-1,dp(46)).apply{bottomMargin=dp(5)})
        }
        space(menu,24);val acct=column().apply{background=rounded(Color.rgb(22,36,58),10);setPadding(dp(12),dp(14),dp(12),dp(14))}
        acct.addView(txt("Account",12f,Color.rgb(203,213,225),true));space(acct,6);acct.addView(txt(userEmail,12f,white))
        menu.addView(acct);space(menu,12)
        menu.addView(button("Logout",false).apply{withIcon("logout",goldLight);setTextColor(white);background=rounded(Color.rgb(30,41,59),7);setOnClickListener{
            closeDrawer();lockSession(false,logout=true)
        }},LinearLayout.LayoutParams(-1,dp(46)))
        return ScrollView(this).apply{isFillViewport=true;setBackgroundColor(navy);addView(menu)}
    }
    private fun toggleDrawer(){
        if(drawer!=null){closeDrawer();return}
        val frame=root.parent as? ViewGroup ?: return
        val overlay=FrameLayout(this).apply{setBackgroundColor(0x66000000);setOnClickListener{closeDrawer()}}
        val menu=navPanel().apply{isClickable=true}
        overlay.addView(menu,FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels,dp(292)),-1,Gravity.START))
        frame.addView(overlay,ViewGroup.LayoutParams(-1,-1));drawer=overlay
    }
    private fun closeDrawer(){drawer?.let{(it.parent as? ViewGroup)?.removeView(it)};drawer=null}
    override fun onBackPressed(){if(drawer!=null)closeDrawer() else super.onBackPressed()}
    private fun switchSection(s:Section){active=s;page=0;analyticsPage=0;statusFilter="";sortKey=s.date;sortDesc=true;showHome()}
    private fun spinnerAdapter(values:List<String>,multiline:Boolean=false):ArrayAdapter<String> =
        object:ArrayAdapter<String>(this@MainActivity,android.R.layout.simple_spinner_item,values){
            init{setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}
            override fun getView(position:Int,convertView:View?,parent:ViewGroup):View=super.getView(position,convertView,parent).apply{
                (this as? TextView)?.apply{typeface=uiFont();textSize=controlSize(12f);setTextColor(ink);includeFontPadding=false;if(multiline){setSingleLine(false);maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}}
            }
            override fun getDropDownView(position:Int,convertView:View?,parent:ViewGroup):View=super.getDropDownView(position,convertView,parent).apply{
                (this as? TextView)?.apply{typeface=uiFont();textSize=controlSize(13f);setTextColor(ink);if(multiline){setSingleLine(false);maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}}
            }
        }
    private fun spinner(values:List<String>,selected:Int,multiline:Boolean=false):Spinner=Spinner(this).apply{
        adapter=spinnerAdapter(values,multiline)
        background=fieldBackground();setPopupBackgroundDrawable(rounded(surface,8));setSelection(selected.coerceIn(0,values.lastIndex));setPadding(dp(8),0,dp(8),0)
    }
    private fun showHome(){
        hideGiftSecrets();ready=false;closeDrawer();updateText=null;updateButton=null;updateProgress=null;setRoot()
        val wide=resources.configuration.screenWidthDp>=820
        val shell=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        root.addView(shell,LinearLayout.LayoutParams(-1,-1))
        if(wide)shell.addView(navPanel(),LinearLayout.LayoutParams(dp(210),-1))
        val main=column();shell.addView(main,LinearLayout.LayoutParams(0,-1,1f))
        main.addView(header(!wide),LinearLayout.LayoutParams(-1,dp(64)))
        pullRefreshing=false
        val refreshContainer=FrameLayout(this)
        val pullHint=txt("",13f,white,true).apply{
            gravity=Gravity.CENTER;setPadding(dp(18),dp(10),dp(18),dp(10));background=rounded(accent,22);visibility=View.GONE
        }
        pullStatus=pullHint
        val scroll=OsrRefreshScrollView(this,
            canRefresh={loggedIn&&ready&&!loading&&drawer==null&&!pullRefreshing},
            onPull={fraction->
                if(!pullRefreshing){pullHint.visibility=if(fraction>0f)View.VISIBLE else View.GONE;pullHint.text=if(fraction>=1f)"Release to refresh" else "↓  Pull to refresh"}
            },
            onRefresh={
                pullRefreshing=true;pullHint.text="Refreshing…";pullHint.visibility=View.VISIBLE;cacheKey="";loadSection()
            }
        ).apply{isFillViewport=true}
        homeScroll=scroll
        refreshContainer.addView(scroll,FrameLayout.LayoutParams(-1,-1))
        refreshContainer.addView(pullHint,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply{topMargin=dp(7)})
        main.addView(refreshContainer,LinearLayout.LayoutParams(-1,0,1f))
        content=column().apply{setPadding(dp(10),dp(10),dp(10),dp(16))};scroll.addView(content,FrameLayout.LayoutParams(-1,-2))
        filterPanel=column().apply{background=panelBg();setPadding(dp(12),dp(10),dp(12),dp(10))}
        val periodHeading=row();periodHeading.addView(txt("Financial period",14f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
        val reset=button("Reset",false);periodHeading.addView(reset,LinearLayout.LayoutParams(-2,dp(35)));filterPanel.addView(periodHeading);space(filterPanel,8)
        val modes=row();monthButton=button("Monthly",false);yearButton=button("Yearly",false)
        modes.addView(monthButton,LinearLayout.LayoutParams(0,dp(38),1f).apply{rightMargin=dp(6)});modes.addView(yearButton,LinearLayout.LayoutParams(0,dp(38),1f))
        filterPanel.addView(modes)
        val selectors=row()
        year=spinner(yearValues.map{"FY "+it+"-"+(it+1)},chosenYear)
        chosenMonth=chosenMonth.coerceIn(0,selectableMonths().lastIndex.coerceAtLeast(0))
        month=spinner(monthLabels(),chosenMonth)
        selectors.addView(month,LinearLayout.LayoutParams(0,dp(44),1f).apply{rightMargin=dp(6)})
        selectors.addView(year,LinearLayout.LayoutParams(0,dp(44),1f))
        space(filterPanel,8);filterPanel.addView(selectors);content.addView(filterPanel);space(content,12)
        fun mode(){month.visibility=if(monthly)View.VISIBLE else View.GONE;monthButton.background=rounded(if(monthly)accent else goldBg,6);monthButton.setTextColor(if(monthly)white else gold);yearButton.background=rounded(if(!monthly)accent else goldBg,6);yearButton.setTextColor(if(!monthly)white else gold)}
        monthButton.setOnClickListener{if(!monthly){monthly=true;mode();cacheKey="";loadSection()}}
        yearButton.setOnClickListener{if(monthly){monthly=false;mode();cacheKey="";loadSection()}}
        fun updateMonthOptions(){
            val labels=monthLabels()
            chosenMonth=chosenMonth.coerceIn(0,labels.lastIndex.coerceAtLeast(0))
            month.adapter=spinnerAdapter(labels)
            month.setSelection(chosenMonth)
        }
        reset.setOnClickListener{
            monthly=false;chosenYear=0;chosenMonth=selectableMonths().lastIndex.coerceAtLeast(0)
            year.setSelection(0);updateMonthOptions();statusFilter="";tableFilters.clear();mode();cacheKey="";loadSection()
        }
        year.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(p:AdapterView<*>?){}
            override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){
                if(pos!=chosenYear){chosenYear=pos;updateMonthOptions();if(ready){cacheKey="";loadSection()}}
            }
        }
        month.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(p:AdapterView<*>?){}
            override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){
                if(pos in selectableMonths().indices&&pos!=chosenMonth&&pos==month.selectedItemPosition){
                    chosenMonth=pos;if(ready&&monthly){cacheKey="";loadSection()}
                }
            }
        }
        mode()
        dashboardNotice=txt("",12f,red).apply{visibility=View.GONE;setPadding(dp(12),dp(8),dp(12),dp(8))}
        content.addView(dashboardNotice)
        grid=column();content.addView(grid);space(content,8)
        reminderBox=column();content.addView(reminderBox);renderReminderCards()
        val group=groupSections()
        if(group.size>1){
            val tabs=row();group.forEach{section->tabs.addView(button(section.title,section==active).apply{textSize=controlSize(12f);setOnClickListener{switchSection(section)}},LinearLayout.LayoutParams(0,dp(46),1f).apply{rightMargin=dp(5)})};content.addView(tabs);space(content,10)
        }
        val actions=row();refresh=button("Refresh",false).apply{withIcon("refresh");setOnClickListener{cacheKey="";loadSection()}}
        add=button(when(active.key){"orders"->"Add Order";"gift_cards"->"Add Gift Card";"bank_accounts"->"Add Bank Account";"cash_deposits"->"Add Cash Deposit";"debit_cards"->"Add Debit Card";"credit_cards"->"Add Credit Card";else->"Add Bill Payment"}).apply{withIcon("plus",goldLight);setOnClickListener{openForm(null)}}
        actions.addView(refresh,LinearLayout.LayoutParams(0,dp(42),1f));actions.addView(add,LinearLayout.LayoutParams(-2,dp(42)).apply{leftMargin=dp(8)});content.addView(actions);space(content,8)
        val box=column().apply{background=panelBg();clipToOutline=true};content.addView(box);recordBox=box;statusChips.clear()
        summary=txt("",12f,white,true)
        val dataHeader=sectionHeader(sectionTitle(),sectionIcon(),summary)
        tablePdfButton=tableExportIcon{
            if(!cachedReadOnly&&!loading&&!loadError){
                val data=visibleRows.toList();val cols=columns().filter{monthly||it.k!="statement"||active.key=="credit_cards"}
                chooseTablePdf(sectionTitle(),cols.map{it.t},data.size,{i,j->OsrTablePdfRules.privateValue(cols[j].k,displayedCell(data[i],cols[j]))},widths=cols.map{it.w})
            }
        }.apply{isEnabled=false}
        dataHeader.addView(tablePdfButton,LinearLayout.LayoutParams(dp(44),dp(44)).apply{leftMargin=dp(4)})
        box.addView(dataHeader,LinearLayout.LayoutParams(-1,-2))
        val controls=row().apply{setPadding(dp(10),dp(8),dp(10),dp(8))}
        search=EditText(this).apply{hint="Search "+active.title.lowercase(Locale.US);textSize=controlSize(12f);typeface=uiFont();setTextColor(ink);setHintTextColor(muted);includeFontPadding=false;setSingleLine(true);background=fieldBackground();setPadding(dp(10),0,dp(10),0)}
        val sizes=spinner(listOf("10","25","50"),listOf(10,25,50).indexOf(pageSize).coerceAtLeast(0))
        controls.addView(search,LinearLayout.LayoutParams(0,dp(42),1f))
        tableFilterButton=button(filterTitle(active.key),false).apply{
            withIcon("filter",gold,15);setPadding(dp(6),0,dp(6),0)
            setOnClickListener{openTableFilters(active.key,active.title,rows.filter{withinPeriod(it)}){page=0;display()}}
        }
        controls.addView(tableFilterButton,LinearLayout.LayoutParams(dp(96),dp(42)).apply{leftMargin=dp(6)})
        controls.addView(sizes,LinearLayout.LayoutParams(dp(62),dp(42)).apply{leftMargin=dp(6)})
        box.addView(controls)
        val filters=when(active.key){
            "orders"->listOf("All" to "", "Pending" to "pending","In stock" to "stock","Cash pending" to "cash")
            "gift_cards"->listOf("All" to "", "Available" to "available","Redeemed" to "redeemed")
            "credit_cards"->listOf("All" to "","Main Active" to "active_main","Active" to "active","Closed" to "closed")
            "bank_accounts","debit_cards"->listOf("All" to "","Active" to "active","Closed" to "closed")
            else->emptyList()
        }
        if(filters.isNotEmpty()){
            val r=row().apply{setPadding(dp(10),0,dp(10),dp(8))}
            for((title,key) in filters)r.addView(button(title,key==statusFilter).apply{textSize=controlSize(11f);statusChips[key]=this;setOnClickListener{statusFilter=key;page=0;display()}},LinearLayout.LayoutParams(0,dp(36),1f).apply{rightMargin=dp(4)})
            box.addView(r)
        }
        progress=ProgressBar(this).apply{visibility=View.GONE;indeterminateTintList=android.content.res.ColorStateList.valueOf(accent)};box.addView(progress,LinearLayout.LayoutParams(dp(30),dp(30)).apply{gravity=Gravity.CENTER})
        table=column();tableScroll=HorizontalScrollView(this).apply{isFillViewport=true;isHorizontalScrollBarEnabled=true;addView(table,FrameLayout.LayoutParams(-2,-2))}
        box.addView(tableScroll)
        pages=txt("",12f,muted)
        prev=button("‹",false).apply{contentDescription="Previous page";setOnClickListener{page--;display()}}
        next=button("›",false).apply{contentDescription="Next page";setOnClickListener{page++;display()}}
        addPagination(box,pages,prev,next,10)
        space(content,12);analyticsBox=column();content.addView(analyticsBox)
        chartsBox=column();content.addView(chartsBox);alertsBox=column();content.addView(alertsBox)
        space(content,14);content.addView(centered("© "+today.get(Calendar.YEAR)+" OSR · Order Management System",11f,muted))
        trackInput(search)
        search.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){page=0;display()};override fun afterTextChanged(e:Editable?){} })
        sizes.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){pageSize=listOf(10,25,50)[pos];page=0;display()}}
        ready=true
        if(cachedReadOnly&&cachedScope==periodKey()&&dashboard.optJSONObject("tables")?.optJSONArray(active.key)!=null){
            rows=jsonRows(dashboard.optJSONObject("tables")?.optJSONArray(active.key));loading=false;loadError=false;add.isEnabled=false
            renderDashboard();display();loadSection()
        }else if(!cachedReadOnly&&cacheKey==periodKey()&&fullDashboard){rows=jsonRows(dashboard.optJSONObject("tables")?.optJSONArray(active.key));loading=false;loadError=false;add.isEnabled=true;cachedScope=cacheKey;renderDashboard();display();persistDashboardCache(periodKey(),active.key,dashboard);refreshReminders()}else loadSection()
    }
    private fun refreshReminders(force:Boolean=false){
        if(!loggedIn||isDestroyed||reminderLoading)return
        if(!force&&System.currentTimeMillis()-reminderFetchedAt<90_000L)return
        val owner=userEmail;reminderLoading=true;reminderError="";settingsAlertRefresh?.invoke()
        executor.execute{
            val result=runCatching{api.reminders()}
            runOnUiThread{
                if(isDestroyed||!loggedIn||owner!=userEmail){reminderLoading=false;return@runOnUiThread}
                reminderLoading=false
                result.onSuccess{data->reminderData=data;reminderFetchedAt=System.currentTimeMillis();OsrNotifications.cache(this@MainActivity,data.optJSONArray("alerts"))}
                    .onFailure{if(it is SessionExpired){lockSession(true);return@runOnUiThread};reminderError=it.message?.take(100)?:"Unable to sync reminders."}
                renderReminderCards();settingsAlertRefresh?.invoke()
            }
        }
    }
    private fun renderReminderCards(){
        if(!::reminderBox.isInitialized||!loggedIn)return
        reminderBox.removeAllViews()
        val card=column().apply{background=panelBg();setPadding(dp(12),dp(12),dp(12),dp(12))}
        card.addView(txt("Upcoming reminders",15f,ink,true));space(card,5)
        if(reminderFetchedAt>0L)card.addView(txt("Last sync: "+SimpleDateFormat("dd MMM, HH:mm",Locale.US).apply{timeZone=OsrReminderRules.zone}.format(Date(reminderFetchedAt))+" IST",11f,muted))
        fun deadline(a:JSONObject):String=OsrReminderRules.effectiveDate(
            a.optString("type"),a.optString("date"),a.optJSONObject("details")?.optString("order_date").orEmpty())
        val alerts=jsonRows(reminderData.optJSONArray("alerts")).filter{
            val days=OsrReminderRules.daysUntil(deadline(it))?:999
            val type=OsrReminderRules.type(it.optString("type"))
            days in 0..3&&type in setOf("emi","due","statement","order_delivery","bank_statement")
        }.sortedBy{deadline(it)}
        fun alertRow(parent:LinearLayout,a:JSONObject){
            val date=deadline(a)
            val type=OsrReminderRules.type(a.optString("type"))
            val isEmi=type=="emi"
            val days=OsrReminderRules.daysUntil(date)?:0
            val subtitle=when(days){0->"Today";1->"1 day left";else->"$days days left"}
            val line=column().apply{
                background=panelBg(8);setPadding(dp(10),dp(8),dp(10),dp(8))
            }
            val upper=row().apply{minimumHeight=dp(44);isClickable=true;isFocusable=true}
            val title=a.optString("title","Reminder")
            upper.addView(txt(title,13f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
            upper.addView(txt(subtitle,12f,if(days==0)amber else gold,true))
            val chevron=txt("⌄",18f,muted,true).apply{gravity=Gravity.CENTER}
            upper.addView(chevron,LinearLayout.LayoutParams(dp(32),-2))
            line.addView(upper)
            val expanded=column().apply{visibility=View.GONE;setPadding(0,dp(2),0,dp(3))}
            line.addView(expanded)
            upper.contentDescription="$title, $subtitle, collapsed. Tap to expand."
            upper.setOnClickListener{
                val open=expanded.visibility!=View.VISIBLE
                expanded.visibility=if(open)View.VISIBLE else View.GONE
                chevron.text=if(open)"⌃" else "⌄"
                upper.contentDescription="$title, $subtitle, ${if(open)"expanded. Tap to collapse." else "collapsed. Tap to expand."}"
            }
            val body=a.optString("body")
            if(!isEmi&&body.isNotBlank())expanded.addView(txt(body,12f,muted).apply{setPadding(0,dp(3),0,0)})
            val detail=a.optJSONObject("details")?:JSONObject()
            fun field(label:String,value:String){
                if(value.isBlank())return
                val item=row().apply{gravity=Gravity.TOP;setPadding(0,dp(4),0,dp(2))}
                item.addView(txt(label,12f,muted),LinearLayout.LayoutParams(dp(106),-2))
                item.addView(txt(value,12f,ink,true).apply{setTextIsSelectable(true)},LinearLayout.LayoutParams(0,-2,1f))
                expanded.addView(item)
            }
            fun dateField(key:String,label:String){
                val raw=detail.optString(key)
                if(raw.isNotBlank()&&raw!=date)field(label,displayDateText(raw))
            }
            fun amountField(key:String,label:String){
                val v=detail.optDouble(key,Double.NaN)
                if(v.isFinite())field(label,money(v))
            }
            field(if(isEmi)"Last date" else "Date",displayDateText(date))
            field("Order number",detail.optString("order_number"))
            field("Card number",OsrReminderRules.cardLabel(detail.optString("bank_name"),detail.optString("card_last4")))
            val amountLabel=detail.optString("amount_label","Amount").ifBlank{"Amount"}
            if(!isEmi||(!amountLabel.contains("purchase",true)&&!amountLabel.contains("sell",true))){
                amountField("amount",amountLabel)
            }
            if(type in setOf("due","statement")&&!detail.optDouble("amount",Double.NaN).isFinite())field("Amount","Not recorded")
            if(!isEmi){
                if(!detail.has("amount")||amountLabel!="Purchase amount")amountField("purchase_amount","Purchase amount")
                if(!detail.has("amount")||amountLabel!="Sell amount")amountField("sell_amount","Sell amount")
            }
            dateField("order_date","Order date");dateField("delivery_date","Delivery date")
            dateField("statement_date","Statement date");dateField("due_date","Due date")
            parent.addView(line,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
        }
        if(alerts.isEmpty())card.addView(txt(when{reminderLoading->"Syncing reminders…";reminderError.isNotBlank()->"Reminders unavailable. Open Settings to retry.";else->"No upcoming alerts in the next 3 days."},12f,muted))
        alerts.take(5).forEach{alertRow(card,it)}
        if(alerts.size>5){space(card,5);card.addView(button("View all ${alerts.size} reminders",false).apply{setOnClickListener{
            showTapDialog("Upcoming reminders","clock","Next 3 days"){body,_->alerts.forEach{alertRow(body,it)}}
        }},LinearLayout.LayoutParams(-1,dp(40)))}
        reminderBox.addView(card);space(reminderBox,10)
        if(active.key in setOf("bank_accounts","cash_deposits")){
            val bankRows=jsonRows(reminderData.optJSONArray("cash_deposits")).filter{it.optInt("count",0)>0||(it.optBoolean("limit_configured")&&!it.isNull("limit")&&it.optInt("limit",0)>0)}
            val panel=column().apply{background=panelBg();clipToOutline=true}
            val depositsHeader=sectionHeader("Monthly cash deposits","bank");panel.addView(depositsHeader)
            val month=Calendar.getInstance(OsrReminderRules.zone)
            val period=SimpleDateFormat("MMMM yyyy",Locale.US).apply{timeZone=OsrReminderRules.zone}.format(month.time)
            depositsHeader.addView(tableExportIcon{
                chooseTablePdf("Monthly cash deposits",listOf("Bank account","Deposits","Limit","Left"),bankRows.size,{i,j->
                    val b=bankRows[i];val count=b.optInt("count",0);val limit=b.optInt("limit",0).takeIf{b.optBoolean("limit_configured")&&!b.isNull("limit")&&it>0}
                    when(j){0->b.optString("name","Bank account");1->IndianNumbers.units(count.toString());2->limit?.toString()?:"—";else->limit?.let{(it-count).coerceAtLeast(0).toString()}?:"—"}
                },period)
            }.apply{isEnabled=bankRows.isNotEmpty()},LinearLayout.LayoutParams(dp(44),dp(44)))
            panel.addView(txt(period+" · Actual recorded cash deposits",12f,muted).apply{setPadding(dp(12),dp(10),dp(12),dp(10))})
            if(bankRows.isEmpty()){
                panel.addView(txt(if(reminderLoading)"Loading deposit counts…" else "No recorded cash deposits this month.",12f,muted).apply{setPadding(dp(12),dp(10),dp(12),dp(12))})
            }else{
                val headers=row().apply{setBackgroundColor(tableHeader);setPadding(dp(8),dp(8),dp(8),dp(8))}
                headers.addView(txt("Bank account",12f,muted,true),LinearLayout.LayoutParams(0,-2,1f))
                for(label in listOf("Deposits","Limit","Left"))headers.addView(centered(label,11f,muted,true),LinearLayout.LayoutParams(dp(62),-2))
                panel.addView(headers)
                bankRows.forEachIndexed{i,b->
                    val tr=row().apply{setBackgroundColor(if(i%2==0)surface else bg);setPadding(dp(8),dp(8),dp(8),dp(8))}
                    val count=b.optInt("count",0);val limit=b.optInt("limit",0).takeIf{b.optBoolean("limit_configured")&&!b.isNull("limit")&&it>0}
                    val remaining=limit?.let{(it-count).coerceAtLeast(0)}
                    tr.addView(txt(b.optString("name","Bank account"),12f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
                    tr.addView(centered(IndianNumbers.units(count.toString()),12f,ink),LinearLayout.LayoutParams(dp(62),-2))
                    tr.addView(centered(limit?.toString()?:"—",12f,muted),LinearLayout.LayoutParams(dp(62),-2))
                    tr.addView(centered(remaining?.toString()?:"—",12f,if(remaining==0)red else muted),LinearLayout.LayoutParams(dp(62),-2))
                    panel.addView(tr)
                    panel.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
                }
                panel.addView(txt("Counts refresh from cash deposit records. Limit is shown only when configured for that account.",11f,muted).apply{setPadding(dp(12),dp(9),dp(12),dp(10))})
            }
            reminderBox.addView(panel);space(reminderBox,10)
        }
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==941){
            val allowed=OsrNotifications.permitted(this)
            OsrNotifications.setEnabled(this,allowed)
            notificationSwitch?.isChecked=allowed
            if(allowed)refreshReminders(force=true)else toast("Notification permission not granted.")
        }
    }
    private fun finishPullRefresh(){pullRefreshing=false;pullStatus?.visibility=View.GONE}
    private fun fail(e:Exception){
        if(e is SessionExpired){if(loggedIn)lockSession(true)}
        else toast(e.message?:"Request failed.")
    }
    private fun loadSection(){
        if(!loggedIn||!ready)return
        val generation=++requestGeneration;val section=active;val group=groupKey();val yr=periodYear();val mm=monthValues[chosenMonth.coerceIn(0,11)];val isMonthly=monthly;val key=periodKey()
        hideGiftSecrets()
        val keep=beginDashboardRefresh(key,section.key)
        executor.execute{
            try{
                val data=try{dashboardRequest(group,yr,isMonthly,mm)}catch(e:Exception){
                    if(e.message!="Native API not deployed yet.")throw e
                    JSONObject().put("legacy",true).put("tables",JSONObject().put(section.key,JSONArray(api.list(section))))
                }
                runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){
                    applyDashboardRefresh(key,section.key,data)
                    persistDashboardCache(key,section.key,data);refreshReminders()
                }}
            }catch(e:Exception){runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){finishDashboardFailure(keep);fail(e)}}}
        }
    }
    private fun beginDashboardRefresh(key:String,section:String):Boolean{
        // cacheKey is invalidated by explicit Refresh; cachedScope records what is actually rendered.
        val selected=dashboard.optJSONObject("tables")?.optJSONArray(section)
        val keep=loggedIn&&fullDashboard&&cachedScope==key&&selected!=null
        loading=true;loadError=false
        if(!keep){
            cachedReadOnly=false;cachedScope="";cachedSaved=0L;fullDashboard=false;dashboard=JSONObject();cacheKey="";rows=emptyList();page=0;analyticsPage=0
            grid.removeAllViews();chartsBox.removeAllViews();analyticsBox.removeAllViews();alertsBox.removeAllViews();dashboardNotice.visibility=View.GONE
        }else{
            cachedReadOnly=true;rows=jsonRows(selected);showCacheNotice(true)
        }
        display();progress.visibility=View.VISIBLE;add.isEnabled=false;refresh.isEnabled=false
        return keep
    }
    private fun applyDashboardRefresh(key:String,section:String,data:JSONObject){
        dashboard=data;cachedReadOnly=false;fullDashboard=!data.optBoolean("legacy")
        cachedScope=if(fullDashboard)key else "";cachedSaved=System.currentTimeMillis()
        if(fullDashboard)cacheKey=key else cacheKey=""
        rows=jsonRows(data.optJSONObject("tables")?.optJSONArray(section));loading=false;loadError=false
        finishPullRefresh();progress.visibility=View.GONE;add.isEnabled=true;refresh.isEnabled=true
        renderDashboard();display()
    }
    private fun finishDashboardFailure(keep:Boolean){
        loading=false;loadError=true;finishPullRefresh();progress.visibility=View.GONE;refresh.isEnabled=true
        if(keep)showCacheNotice(false);display()
    }
    private fun withinPeriod(obj:JSONObject):Boolean {
        if(fullDashboard||active.date.isEmpty())return true
        val d=value(obj,active.date)
        if(d.length<10)return false
        val y=periodYear()
        if(monthly){val m=monthValues[chosenMonth.coerceIn(0,11)];return d.startsWith(String.format(Locale.US,"%04d-%02d",if(m<4)y+1 else y,m))}
        return d>="${y}-04-01"&&d<"${y+1}-04-01"
    }
    private fun delivered(o:JSONObject)=value(o,"is_delivered") in setOf("1","1.0","true","True")
    private fun inStock(o:JSONObject)=delivered(o)&&o.optDouble("sell",0.0)==0.0&&o.optDouble("cash_received",0.0)==0.0
    private fun cashPendingFilter(o:JSONObject)=OsrCashPendingFilter.matches(o.opt("cash_pending_filter") as? Boolean,o.opt("is_delivered"),value(o,"to_supply"),o.optDouble("sell",0.0),o.optDouble("cash_received",0.0))
    private fun persistDashboardCache(scope:String,section:String,data:JSONObject){
        if(data.optBoolean("ok"))executor.execute{vault.cacheDashboard(scope,section,data)}
    }
    private fun showCacheNotice(refreshing:Boolean){
        dashboardNotice.text="Read-only snapshot · "+(if(cachedSaved>0)SimpleDateFormat("dd MMM, HH:mm",Locale.US).format(Date(cachedSaved)) else "Last loaded data")+(if(refreshing)" · Refreshing…" else " · Refresh failed. Tap Refresh.")
        dashboardNotice.visibility=View.VISIBLE
    }
    private fun renderDashboard(){
        grid.removeAllViews();chartsBox.removeAllViews();analyticsBox.removeAllViews();alertsBox.removeAllViews()
        if(!fullDashboard){
            dashboardNotice.text="Dashboard API update required for complete cards, analytics and all columns. Existing records are available."
            dashboardNotice.visibility=View.VISIBLE
            return
        }
        if(cachedReadOnly)showCacheNotice(true)else dashboardNotice.visibility=View.GONE
        val metrics=jsonRows(dashboard.optJSONArray("metrics"))
        fun metricIcon(m:JSONObject):String{
            val name=m.optString("label").lowercase(Locale.ROOT)
            return when{
                "pending" in name||"due" in name->"clock"
                "stock" in name->"box"
                "bank" in name->"bank"
                "card" in name->"card"
                "profit" in name||"loss" in name->"trend"
                m.optString("kind")=="money"->"money"
                else->"orders"
            }
        }
        val width=resources.configuration.screenWidthDp
        val five=metrics.size==5
        val columns=if(five){if(width>=1050)4 else 2}else if(width>=1050)metrics.size.coerceAtLeast(1) else if(width>=650)3 else 2
        val metricRows=if(five)listOf(metrics.take(1))+metrics.drop(1).chunked(columns) else metrics.chunked(columns)
        metricRows.forEachIndexed{index,pair->
            val centeredFirst=five&&index==0
            val r=row()
            if(centeredFirst){
                r.setPadding(dp((columns-1)*4),0,dp((columns-1)*4),0)
                r.addView(Space(this),LinearLayout.LayoutParams(0,1,(columns-1)/2f))
            }
            pair.forEachIndexed{i,m->
                val kind=m.optString("kind");val value=if(kind=="money")money(m.optDouble("value",0.0)) else IndianNumbers.units(m.optString("value"))
                val card=row().apply{background=panelBg(9);minimumHeight=dp((76*appearance.scale.coerceAtLeast(1f)).roundToInt());setPadding(dp(8),dp(9),dp(8),dp(9))}
                val badge=ImageView(this).apply{
                    setImageDrawable(icon(metricIcon(m),gold,20));scaleType=ImageView.ScaleType.CENTER_INSIDE
                    background=rounded(goldBg,30);setPadding(dp(7),dp(7),dp(7),dp(7));importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                card.addView(badge,LinearLayout.LayoutParams(dp(34),dp(34)).apply{rightMargin=dp(7)})
                val body=column();body.addView(txt(m.optString("label"),12f,muted));space(body,3);body.addView(txt(value,if(value.length>12)14f else 18f,ink,true).apply{maxLines=2})
                card.addView(body,LinearLayout.LayoutParams(0,-2,1f))
                r.addView(card,LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(if(i<pair.lastIndex)8 else 0)})
                val filter=m.optString("filter")
                if(active.key=="orders"&&filter=="cash"){
                    card.isFocusable=true;card.isClickable=true;card.contentDescription="Cash Pending, $value. Show matching orders."
                    card.setOnClickListener{showCashPendingOrders()}
                    if(m.optDouble("value",0.0)>0){
                        card.addView(recordActionIcon("edit","Edit Cash Pending",!cachedReadOnly&&!loading&&!loadError,17){openCashReceipt()},LinearLayout.LayoutParams(dp(40),dp(40)))
                    }

                }else if(active.key=="orders"&&filter=="all"){
                    card.isFocusable=true;card.isClickable=true;card.contentDescription="Total Orders, $value. Show all orders."
                    card.setOnClickListener{showAllOrders()}
                }else if(filter.isNotEmpty()){card.isFocusable=true;card.setOnClickListener{statusFilter=if(filter=="all"||statusFilter==filter)"" else filter;page=0;display()}}
            }
            if(centeredFirst)r.addView(Space(this),LinearLayout.LayoutParams(0,1,(columns-1)/2f))
            else if(pair.size<columns)for(j in pair.size until columns)r.addView(View(this),LinearLayout.LayoutParams(0,dp(76),1f).apply{leftMargin=dp(8)})
            grid.addView(r,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        }
        val analytics=jsonRows(dashboard.optJSONObject("tables")?.optJSONArray("cash_analytics"))
        if(groupKey()=="orders"&&!cachedReadOnly)renderCashAnalytics(analytics)
        val charts=jsonRows(dashboard.optJSONArray("charts"))
        val perRow=if(resources.configuration.screenWidthDp>=900)2 else 1
        charts.chunked(perRow).forEach{pair->
            val r=row().apply{gravity=Gravity.TOP}
            pair.forEachIndexed{i,d->r.addView(chartCard(d),LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(if(i<pair.lastIndex)8 else 0)})}
            chartsBox.addView(r,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(10)})
        }
        val alerts=dashboard.optJSONArray("alerts")
        if(alerts!=null&&alerts.length()>0){
            val box=column().apply{background=panelBg();setPadding(dp(12),dp(12),dp(12),dp(12))}
            box.addView(txt("Alerts & reminders",16f,ink,true));space(box,6)
            for(i in 0 until alerts.length())box.addView(txt(alerts.optString(i),13f,muted).apply{setPadding(0,dp(8),0,dp(8))})
            alertsBox.addView(box);space(alertsBox,10)
        }
    }
    /** One spacing rule for record tables, analytics tables and every graph pager. */
    private fun addPagination(parent:LinearLayout,count:TextView,previous:Button,next:Button,horizontalInset:Int=0){
        val pager=row().apply{setPadding(dp(horizontalInset),dp(12),dp(horizontalInset),dp(12))}
        count.maxLines=2;count.ellipsize=android.text.TextUtils.TruncateAt.END
        pager.addView(count,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(12)})
        listOf(previous,next).forEachIndexed{i,b->
            b.textSize=controlSize(20f);b.gravity=Gravity.CENTER;b.minimumWidth=dp(48);b.minimumHeight=dp(48)
            pager.addView(b,LinearLayout.LayoutParams(dp(48),dp(48)).apply{if(i>0)marginStart=dp(12)})
        }
        parent.addView(pager,LinearLayout.LayoutParams(-1,-2))
    }
    private fun pagedData(parent:LinearLayout,total:Int,render:(LinearLayout,Int,Int)->Unit){
        val content=column();parent.addView(content)
        var current=0
        val count=txt("",12f,muted)
        val prev=button("‹",false).apply{contentDescription="Previous 5 entries"}
        val next=button("›",false).apply{contentDescription="Next 5 entries"}
        if(total>5)addPagination(parent,count,prev,next)
        fun draw(){
            val first=current*5;val end=minOf(first+5,total);content.removeAllViews();render(content,first,end)
            count.text=if(total==0)"0 entries" else "${first+1}–$end of "+IndianNumbers.units(total.toString())
            prev.isEnabled=current>0;next.isEnabled=end<total
        }
        prev.setOnClickListener{if(current>0){current--;draw()}};next.setOnClickListener{if((current+1)*5<total){current++;draw()}}
        draw()
    }
    private fun chartCard(data:JSONObject):LinearLayout{
        val box=column().apply{background=panelBg();clipToOutline=true}
        box.addView(sectionHeader(data.optString("title"),"trend"),LinearLayout.LayoutParams(-1,-2))
        val body=column().apply{setPadding(dp(12),dp(10),dp(12),dp(12))};box.addView(body)
        val surface=column();body.addView(surface)
        fun render(d:JSONObject,filter:String="",periodType:String=""){
            surface.removeAllViews()
            val labels=d.optJSONArray("labels")?:JSONArray()
            val series=jsonRows(d.optJSONArray("datasets")).filter{filter.isEmpty()||it.optString("label")==filter}
            val chart=DashboardChart(this,labels,series,data.optString("type"),appearance.chartColors(),ink,muted,this@MainActivity.surface,border,uiFont(),appearance.scale)
            surface.addView(chart,LinearLayout.LayoutParams(-1,dp(220)))
            val points=series.sumOf{(it.optJSONArray("data")?:JSONArray()).length()}
            if(points==0)surface.addView(centered("No data for this period",13f,muted))
            // Five exact legend entries per page; chart itself retains all data.
            if(data.optString("type")=="donut"&&series.size==1){
                val values=series[0].optJSONArray("data")?:JSONArray()
                pagedData(surface,labels.length()){list,first,end->
                    for(i in first until end){
                        val r=row();r.addView(txt("●",12f,appearance.chartColors()[i%appearance.chartColors().size]),LinearLayout.LayoutParams(dp(20),-2))
                        r.addView(txt(labels.optString(i),12f,muted),LinearLayout.LayoutParams(0,-2,1f));r.addView(txt(money(values.optDouble(i,0.0)),12f,ink,true));list.addView(r,LinearLayout.LayoutParams(-1,dp(30)))
                    }
                }
            }else{
                pagedData(surface,series.size){list,first,end->
                    for(i in first until end){val ds=series[i];val a=ds.optJSONArray("data")?:JSONArray();val total=(0 until a.length()).sumOf{a.optDouble(it,0.0)}
                        val line=row();line.addView(txt("●",12f,appearance.chartColors()[i%appearance.chartColors().size]),LinearLayout.LayoutParams(dp(20),-2));line.addView(txt(ds.optString("label"),12f,muted),LinearLayout.LayoutParams(0,-2,1f));line.addView(txt(money(total),12f,ink,true));list.addView(line,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
                    }
                }
            }
            if(labels.length()>0&&series.isNotEmpty())surface.addView(button("View Data",false).apply{setOnClickListener{
                val cards=series.map{it.optString("label")}.toSet()
                val fy=periodYear().toString()
                val breakdown=if(periodType.isBlank())null else jsonRows(data.optJSONArray("transactions")).filter{tx->
                    tx.optString("card") in cards&&when(periodType){
                        "quarterly"->tx.optString("quarter").startsWith("$fy-")
                        else->tx.optString("financial_year")==fy
                    }
                }
                showChartData(data.optString("title"),labels,series,breakdown)
            }},LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(12);bottomMargin=dp(4)})
        }
        if(data.optString("type")=="cashback"){
            val periods=data.optJSONObject("periods")?:JSONObject()
            val choices=listOf("monthly","quarterly","yearly");var selected=0
            val list=spinner(listOf("Monthly","Quarterly","Yearly"),0)
            val cardList=linkedSetOf<String>();choices.forEach{key->jsonRows(periods.optJSONObject(key)?.optJSONArray("datasets")).forEach{cardList.add(it.optString("label"))}}
            val cardOptions=listOf("All cards")+cardList.toList();val card=spinner(cardOptions,0)
            body.addView(list,0,LinearLayout.LayoutParams(-1,dp(42)));body.addView(card,1,LinearLayout.LayoutParams(-1,dp(42)))
            fun refreshChart(){selected=list.selectedItemPosition.coerceIn(0,2);render(periods.optJSONObject(choices[selected])?:JSONObject(),cardOptions.getOrNull(card.selectedItemPosition)?.takeIf{it!="All cards"}?:"",choices[selected])}
            val listener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){refreshChart()}}
            list.onItemSelectedListener=listener;card.onItemSelectedListener=listener;refreshChart()
        }else render(data)
        return box
    }
    private fun chartDataTable(parent:LinearLayout,headings:List<Pair<String,Int>>,rowCount:Int,title:String,period:String=pdfPeriod(),note:String="",cell:(Int,Int)->String){
        val bar=row().apply{gravity=Gravity.END}
        bar.addView(tableExportIcon(false){chooseTablePdf(title,headings.map{it.first},rowCount,cell,period,note,headings.map{it.second})}.apply{isEnabled=rowCount>0},LinearLayout.LayoutParams(dp(44),dp(44)))
        parent.addView(bar)
        pagedData(parent,rowCount){content,first,end->
            val table=column().apply{background=panelBg();clipToOutline=true}
            val horizontal=HorizontalScrollView(this).apply{isFillViewport=true;addView(table,FrameLayout.LayoutParams(-2,-2))}
            val heading=row().apply{setBackgroundColor(goldBg)}
            headings.forEach{(label,width)->heading.addView(centered(label,12f,gold,true),LinearLayout.LayoutParams(dp(width),dp(44)))}
            table.addView(heading)
            for(i in first until end){
                val r=row().apply{setBackgroundColor(if(i%2==0)surface else bg)}
                headings.forEachIndexed{j,(_,width)->
                    val v=cell(i,j)
                    r.addView(txt(v.ifBlank{"—"},13f,ink,j==0).apply{
                        gravity=(if(j==0)Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(8),dp(8),dp(8))
                    },LinearLayout.LayoutParams(dp(width),-2))
                }
                table.addView(r,LinearLayout.LayoutParams(-1,-2));table.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
            }
            content.addView(horizontal)
        }
    }
    private fun showChartData(title:String,labels:JSONArray,series:List<JSONObject>,transactions:List<JSONObject>?=null){
        showTapDialog(title+" · View Data","trend",labels.length().toString()+" rows · "+series.size+" series"){content,_->
            val headers=listOf("Period / Category" to 148)+series.map{it.optString("label") to 145}
            chartDataTable(content,headers,labels.length(),title,note=if(transactions!=null)OsrTablePdfRules.CASHBACK_NOTE else ""){i,j->if(j==0)labels.optString(i) else money(series[j-1].optJSONArray("data")?.optDouble(i,0.0)?:0.0)}
            if(transactions!=null){
                space(content,16);content.addView(txt("Cashback Transactions",16f,ink,true));space(content,5)
                content.addView(txt("Calculated cashback from matching orders; actual bank credit is not verified.",12f,muted));space(content,8)
                if(transactions.isEmpty()){content.addView(txt("No matching cashback transactions",13f,muted))}
                else{
                    val monthKeys=listOf("")+transactions.map{it.optString("month")}.filter{it.isNotBlank()}.distinct().sortedDescending()
                    val monthLabels=monthKeys.map{k->if(k.isBlank())"All months" else runCatching{val p=k.split("-");java.text.DateFormatSymbols(Locale.US).months[p[1].toInt()-1]+" "+p[0]}.getOrDefault(k)}
                    val monthFilter=spinner(monthLabels,0)
                    content.addView(monthFilter,LinearLayout.LayoutParams(-1,dp(46)));space(content,8)
                    val filteredBox=column();content.addView(filteredBox)
                    fun refresh(){
                        val pick=monthKeys.getOrElse(monthFilter.selectedItemPosition.coerceAtLeast(0)){""}
                        val selected=transactions.filter{pick.isBlank()||it.optString("month")==pick}
                        filteredBox.removeAllViews()
                        filteredBox.addView(txt(IndianNumbers.units(selected.size.toString())+" transactions · "+money(selected.sumOf{it.optDouble("cashback",0.0)}),12f,muted,true));space(filteredBox,6)
                        val cols=listOf("Order Date" to 132,"Order Number" to 168,"Platform" to 125,"Card" to 200,"Amount Spent" to 128,"Rate" to 80,"Cashback" to 125)
                        chartDataTable(filteredBox,cols,selected.size,"Cashback Transactions",OsrTablePdfRules.cashbackPeriod(periodYear(),pick),OsrTablePdfRules.CASHBACK_NOTE){i,j->
                            val tx=selected[i]
                            when(j){
                                0->displayDateText(tx.optString("order_date"));1->tx.optString("order_number");2->tx.optString("platform");3->tx.optString("card")
                                4->money(tx.optDouble("amount_spent",0.0));5->tx.optDouble("rate_percent",0.0).toString()+"%";else->money(tx.optDouble("cashback",0.0))
                            }
                        }
                    }
                    monthFilter.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                        override fun onNothingSelected(p:AdapterView<*>?){}
                        override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){refresh()}
                    };refresh()
                }
            }
        }
    }
    private fun renderCashAnalytics(data:List<JSONObject>){
        analyticsBox.removeAllViews()
        val box=column().apply{background=panelBg();clipToOutline=true}
        val analyticsHeader=sectionHeader("Stock Out & Cash Analytics","trend")
        box.addView(analyticsHeader,LinearLayout.LayoutParams(-1,-2))
        val body=column().apply{setPadding(dp(10),dp(8),dp(10),dp(10))};box.addView(body)
        val filtered=data.filter{r->filterState("cash_analytics").matches("cash_analytics"){key->value(r,key)}}
        val filterRow=row()
        filterRow.addView(txt(IndianNumbers.units(filtered.size.toString())+" records",12f,muted),LinearLayout.LayoutParams(0,-2,1f))
        filterRow.addView(button(filterTitle("cash_analytics"),false).apply{
            withIcon("filter",gold,15);setOnClickListener{openTableFilters("cash_analytics","Stock Out & Cash Analytics",data){analyticsPage=0;renderCashAnalytics(data)}}
        },LinearLayout.LayoutParams(-2,dp(42)))
        body.addView(filterRow);space(body,6)
        val cols=listOf(Col("to_supply_val","To Supply",138),Col("stock_out_as_date","Stock Out",124),Col("model_names","Models",190),Col("quantity_pcs","Quantity",95),Col("cash_pending","Cash Pending",130,true),Col("cash_received","Cash Received",135,true),Col("receipts","Receipts / Tags",200),Col("order_numbers","Order Numbers",190))
        fun analyticsCell(r:JSONObject,c:Col)=if(c.num)money(r.optDouble(c.k,0.0)) else if(c.k=="quantity_pcs")IndianNumbers.units(value(r,c.k)) else if(c.k in displayedDateFields)displayDateText(value(r,c.k)) else value(r,c.k)
        analyticsHeader.addView(tableExportIcon{chooseTablePdf("Stock Out & Cash Analytics",cols.map{it.t},filtered.size,{i,j->analyticsCell(filtered[i],cols[j])},widths=cols.map{it.w})}.apply{isEnabled=filtered.isNotEmpty()},LinearLayout.LayoutParams(dp(44),dp(44)))
        val grid=column();val scroll=HorizontalScrollView(this).apply{addView(grid,FrameLayout.LayoutParams(-2,-2))}
        val hd=row().apply{setBackgroundColor(tableHeader)};cols.forEach{c->hd.addView(centered(c.t,12f,muted,true),LinearLayout.LayoutParams(dp(c.w),dp((40*appearance.scale.coerceAtLeast(1f)).roundToInt())))};grid.addView(hd)
        analyticsPage=analyticsPage.coerceIn(0,maxOf(0,(filtered.size-1)/10));val start=analyticsPage*10;val end=minOf(start+10,filtered.size)
        for(r in filtered.subList(start,end)){
            val line=row();for(c in cols){val text=analyticsCell(r,c);line.addView(centered(text.ifBlank{"—"},12f,ink).apply{setPadding(dp(5),dp(7),dp(5),dp(7));maxLines=5;setOnClickListener{showCellDetail(c.t,text,"Stock Out & Cash Analytics")}},LinearLayout.LayoutParams(dp(c.w),dp(76)))}
            grid.addView(line);grid.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
        }
        if(filtered.isEmpty())grid.addView(txt("No stock out / cash records",13f,muted).apply{setPadding(dp(8),dp(12),0,dp(12))})
        body.addView(scroll)
        val count=txt(if(filtered.isEmpty())"0 entries" else "${start+1}–$end of ${filtered.size}",12f,muted)
        val previous=button("‹",false).apply{contentDescription="Previous page";isEnabled=start>0;setOnClickListener{analyticsPage--;renderCashAnalytics(data)}}
        val nextPage=button("›",false).apply{contentDescription="Next page";isEnabled=end<filtered.size;setOnClickListener{analyticsPage++;renderCashAnalytics(data)}}
        addPagination(body,count,previous,nextPage)
        analyticsBox.addView(box);space(analyticsBox,12)
    }
    private data class Col(val k:String,val t:String,val w:Int=120,val num:Boolean=false,val sortable:Boolean=false)
    private fun columns():List<Col> = when(active.key){
        "orders"->listOf(Col("platform","Platform"),Col("order_number","Order #",140),Col("model_number","Model",165),Col("imei_number","IMEI",155),Col("purchase","Purchase (₹)",120,true,true),Col("sell","Sell (₹)",120,true,true),Col("profit_loss","Profit/Loss (₹)",130,true,true),Col("tpc","TPC",100),Col("payment_mode","Payment Mode",165),Col("spent","Spent (₹)",120,true,true),Col("order_date","Order Date",125,false,true),Col("order_delivered","Delivery Date",125,false,true),Col("mobile_number","Mobile Number",145),Col("files","Files",115),Col("to_supply","To Supply"),Col("cash_received","Cash Received (₹)",145,true,true),Col("memo","Memo",190),Col("is_delivered","Delivery Status",135))
        "gift_cards"->listOf(Col("brand","Brand"),Col("voucher_number","Voucher Number",220),Col("voucher_pin","PIN",155),Col("expiry_date","Expiry Date",125,false,true),Col("balance","Balance (₹)",120,true,true),Col("remaining_balance","Remaining (₹)",130,true,true),Col("gc_platform","App/Website",145),Col("gc_percent","Discount (%)"),Col("mobile_number","Mobile",130),Col("gc_payment_mode","Bank Account/Card",150),Col("display_spent","Spent (₹)",120,true,true),Col("redeem_status","Redeem Status"))
        "bank_accounts"->listOf(Col("bank_account_name","Bank Name",145),Col("holder_name","Account Holder",160),Col("account_number","Account Number",140),Col("ifsc_code","IFSC Code"),Col("status","Status"),Col("total_deposits","Total Deposits",135,true,true),Col("deposit_count","Deposit Count",125),Col("statement","Statement",135),Col("updated_at","Updated At",140))
        "cash_deposits"->listOf(Col("bank_name","Bank Name",150),Col("holder_name","Holder",155),Col("account_number","Account Number",140),Col("ifsc_code","IFSC Code"),Col("deposit_amount","Amount (₹)",130,true,true),Col("transaction_id","Transaction/Reference Number",200),Col("deposit_date","Deposit Date",135,false,true))
        "debit_cards"->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Card Holder",155),Col("card_type","Type"),Col("card_number","Card Number"),Col("total_spends","Spends",130,true,true),Col("status","Status"),Col("updated_at","Updated At",140))
        "credit_cards"->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Card Holder",155),Col("card_type","Type"),Col("card_limit","Card Limit (₹)",130,true,true),Col("card_number","Card Number"),Col("statement_date","Stmt / Due",170),Col("total_payments","Total Payments",145,true,true),Col("payment_count","Payment Count",125),Col("status","Status"),Col("statement","Statement",135),Col("updated_at","Updated At",140))
        else->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Holder",135),Col("card_number","Card #",115),Col("debit_by","Debit By",190),Col("transaction_id","Reference #",150),Col("app_name","App"),Col("order_id","Order ID",140),Col("payment_amount","Amount (₹)",130,true,true),Col("screenshots","Screenshots",130),Col("payment_date","Date",130,false,true))
    }
    private fun previewAttachment(name:String,local:Uri?=null,link:String?=null,section:Section?=null,key:String?=null,onDeleted:(()->Unit)?=null,statementMonth:String?=null){
        if(!loggedIn||isDestroyed)return
        activeAttachmentPreview?.close()
        val viewer=OsrAttachmentPreview(this,accent,uiFont(),::trackSessionDialog)
        activeAttachmentPreview=viewer
        val remove:(()->Unit)?=if(local==null&&link!=null&&section!=null&&!key.isNullOrBlank()&&section.key in setOf("orders","bill_payments","bank_accounts","credit_cards")){
            {confirmDeleteAttachment(viewer,section,key,link,name,onDeleted)}
        }else null
        val source=api
        val download:((java.io.File)->Unit)?=if(section?.key=="credit_cards"&&!key.isNullOrBlank()&&statementMonth!=null&&OsrCreditStatements.validMonth(statementMonth)) { target->source.downloadStatement(key,statementMonth,target) } else null
        viewer.show(name,local,link,deleteAction=remove,authenticatedSource=download)
    }
    private fun confirmDeleteAttachment(viewer:OsrAttachmentPreview,section:Section,key:String,link:String,name:String,onDeleted:(()->Unit)?){
        if(!loggedIn||isDestroyed||formBlocker!=null)return
        val confirmation=android.app.Dialog(this)
        confirmation.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val shell=column().apply{background=rounded(surface,16);clipToOutline=true}
        val header=sectionHeader("DELETE UPLOADED FILE","file")
        val close=button("×",false).apply{contentDescription="Close delete form";background=rounded(Color.TRANSPARENT,6);setTextColor(white);setOnClickListener{confirmation.dismiss()}}
        header.addView(close,LinearLayout.LayoutParams(dp(40),dp(42)));shell.addView(header)
        val body=column().apply{setPadding(dp(16),dp(16),dp(16),dp(18))}
        val fileCard=row().apply{background=panelBg(10);setPadding(dp(10),dp(10),dp(10),dp(10))}
        fileCard.addView(ImageView(this).apply{setImageDrawable(icon(if(name.endsWith(".pdf",true))"pdf" else "image",gold,24));scaleType=ImageView.ScaleType.CENTER_INSIDE},LinearLayout.LayoutParams(dp(40),dp(40)).apply{rightMargin=dp(8)})
        fileCard.addView(txt(name,13f,ink,true).apply{maxLines=4;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
        body.addView(fileCard);space(body,13)
        body.addView(txt("Remove this uploaded file?",15f,ink,true));space(body,6)
        body.addView(txt("Only this attachment will be removed. The order, payment or account record and its other files will remain.",13f,muted).apply{setLineSpacing(dp(2).toFloat(),1f)})
        shell.addView(body)
        shell.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
        val footer=row().apply{gravity=Gravity.END;setPadding(dp(12),dp(10),dp(12),dp(12))}
        val cancel=button("Cancel",false).apply{background=fieldBackground();setTextColor(muted);setOnClickListener{confirmation.dismiss()}}
        val remove=button("Delete file").apply{background=rounded(accent,8)}
        footer.addView(cancel,LinearLayout.LayoutParams(0,dp(44),1f).apply{rightMargin=dp(8)})
        footer.addView(remove,LinearLayout.LayoutParams(0,dp(44),1f));shell.addView(footer)
        remove.setOnClickListener{
            if(!loggedIn||isDestroyed||formBlocker!=null)return@setOnClickListener
            remove.isEnabled=false;cancel.isEnabled=false;close.isEnabled=false
            confirmation.setCancelable(false);confirmation.setCanceledOnTouchOutside(false)
            showFormBlocker(confirmation,"DELETING FILE...","Please wait while the uploaded file is removed.")
            executor.execute{
                val result=runCatching{api.deleteAttachment(section,key,link)}
                runOnUiThread{
                    if(isDestroyed)return@runOnUiThread
                    hideFormBlocker();confirmation.dismiss()
                    result.fold(onSuccess={message->
                        viewer.close();onDeleted?.invoke();toast(message);if(loggedIn)loadSection()
                    },onFailure={error->
                        if(error is SessionExpired)viewer.close()
                        fail(error as? Exception?:Exception("Unable to delete attachment.",error))
                    })
                }
            }
        }
        confirmation.setContentView(shell);confirmation.show();trackSessionDialog(confirmation)
        confirmation.window?.apply{setBackgroundDrawableResource(android.R.color.transparent);addFlags(WindowManager.LayoutParams.FLAG_SECURE);setLayout(minOf(resources.displayMetrics.widthPixels-dp(24),dp(500)),ViewGroup.LayoutParams.WRAP_CONTENT)}
    }
    private fun attachmentName(a:JSONObject,fallback:String):String=
        OsrAttachmentNames.stored(a.optString("filename").ifBlank{a.optString("path").substringAfterLast('/')}.ifBlank{a.optString("name")}.ifBlank{fallback})
    // The dashboard snapshot already contains authorized file links and actual filenames.
    // Do not request a separate record or read Drive again when opening the list.
    private fun openRecordAttachments(section:Section,record:JSONObject,summary:JSONArray?){
        if(!loggedIn||isDestroyed||cachedReadOnly||loading||loadError)return
        val context=when(section.key){
            "orders"->value(record,"order_number").takeIf{it.isNotBlank()}?.let{"Order #"+it}
            "bill_payments"->value(record,"transaction_id").takeIf{it.isNotBlank()}?.let{"Payment · "+it}
            "credit_cards"->if(monthly)"Credit card statement · "+OsrCreditStatements.label(OsrCreditStatements.iso(periodYear(),monthValues[chosenMonth])) else "Credit card statements · FY "+periodYear()+"–"+(periodYear()+1)
            else->null
        }.orEmpty()
        if(section.key=="credit_cards"&&!monthly){
            val id=value(record,section.id)
            val entries=jsonRows(summary).filter{OsrCreditStatements.validMonth(it.optString("month"))&&OsrAttachmentPreview.isDriveLink(it.optString("link"))}.groupBy{it.optString("month")}
            showTapDialog("Credit card statements","file",context){body,dialog->
                selectableMonths().forEach{number->
                    val iso=OsrCreditStatements.iso(periodYear(),number)
                    val item=entries[iso]?.singleOrNull()
                    val line=row().apply{background=fieldBackground();setPadding(dp(10),dp(5),dp(5),dp(5))}
                    val detail=column()
                    detail.addView(txt(OsrCreditStatements.label(iso),13f,ink,true))
                    detail.addView(txt(if(item==null)"Not uploaded" else attachmentName(item,"Statement.pdf"),12f,muted))
                    line.addView(detail,LinearLayout.LayoutParams(0,-2,1f))
                    if(item!=null)line.addView(button("View",false).apply{
                        contentDescription="View statement "+OsrCreditStatements.label(iso)
                        setOnClickListener{dialog.dismiss();previewAttachment(attachmentName(item,"Statement.pdf"),link=item.optString("link"),section=section,key=id,statementMonth=iso)}
                    },LinearLayout.LayoutParams(dp(76),dp(42)))
                    body.addView(line,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(5)})
                }
            }
        }else openLinks(summary,context,section,value(record,section.id))
    }
    /** A shared, themed tap-open modal. Short content stays compact; long content scrolls. */
    private fun openTableFilters(section:String,title:String,source:List<JSONObject>,onApply:()->Unit){
        if(isDestroyed||isFinishing||!loggedIn)return
        val facets=OsrTableFilters.facets(section)
        if(facets.isEmpty())return
        val draft=filterState(section).copyState()
        var selected=facets.first()
        val dialog=android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val shell=column().apply{setBackgroundColor(surface)}
        val header=row().apply{background=gradient();setPadding(dp(8),dp(10),dp(8),dp(10))}
        header.addView(button("×",false).apply{background=rounded(Color.TRANSPARENT,6);setTextColor(white);contentDescription="Close filters";setOnClickListener{dialog.dismiss()}},LinearLayout.LayoutParams(dp(40),dp(42)))
        header.addView(txt("Filter "+title,16f,white,true),LinearLayout.LayoutParams(0,-2,1f))
        val clear=button("Clear All",false).apply{background=rounded(Color.TRANSPARENT,6);setTextColor(white)}
        header.addView(clear,LinearLayout.LayoutParams(-2,dp(42)));shell.addView(header)
        val body=row().apply{gravity=Gravity.TOP}
        val nav=column().apply{setBackgroundColor(bg)}
        val navScroll=ScrollView(this).apply{isFillViewport=true;addView(nav,FrameLayout.LayoutParams(-1,-2))}
        body.addView(navScroll,LinearLayout.LayoutParams(dp(if(resources.configuration.screenWidthDp>=600)170 else 116),-1))
        body.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(dp(1),-1))
        val pane=column().apply{setPadding(dp(12),dp(12),dp(12),dp(12))}
        val paneScroll=ScrollView(this).apply{isFillViewport=true;addView(pane,FrameLayout.LayoutParams(-1,-2))}
        body.addView(paneScroll,LinearLayout.LayoutParams(0,-1,1f));shell.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        val footer=row().apply{setPadding(dp(12),dp(8),dp(12),dp(8));setBackgroundColor(surface)}
        val count=txt("",12f,muted);footer.addView(count,LinearLayout.LayoutParams(0,-2,1f))
        val apply=button("Apply Filters");footer.addView(apply,LinearLayout.LayoutParams(-2,dp(46)));shell.addView(footer)
        fun status(){
            count.text=IndianNumbers.units(source.count{r->draft.matches(section){key->value(r,key)}}.toString())+" matching"
        }
        fun render(){
            nav.removeAllViews();pane.removeAllViews();paneScroll.scrollTo(0,0)
            for(f in facets){
                nav.addView(button(f.label,f==selected).apply{
                    gravity=Gravity.START or Gravity.CENTER_VERTICAL;maxLines=2;setPadding(dp(9),dp(6),dp(8),dp(6))
                    setOnClickListener{selected=f;render()}
                },LinearLayout.LayoutParams(-1,dp(58)).apply{bottomMargin=dp(2)})
            }
            pane.addView(txt(selected.label,16f,ink,true));space(pane,10)
            if(selected.key=="date"){
                val monthKeys=source.map{r->OsrTableFilters.date(section){key->value(r,key)}.take(7)}.filter{it.length==7}.distinct().sortedDescending().toMutableList()
                if(draft.month.isNotBlank()&&draft.month !in monthKeys)monthKeys.add(draft.month)
                val keys=listOf("")+monthKeys
                val options=keys.map{k->if(k.isBlank())"All months" else runCatching{val parts=k.split("-");java.text.DateFormatSymbols(Locale.US).months[parts[1].toInt()-1]+" "+parts[0]}.getOrDefault(k)}
                pane.addView(txt("Month",12f,muted,true));space(pane,4)
                val picker=spinner(options,keys.indexOf(draft.month).coerceAtLeast(0));pane.addView(picker,LinearLayout.LayoutParams(-1,dp(44)))
                picker.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                    override fun onNothingSelected(p:AdapterView<*>?){}
                    override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){draft.month=keys.getOrElse(pos){""};status()}
                }
                space(pane,12)
                fun dateControl(label:String,isStart:Boolean){
                    pane.addView(txt(label,12f,muted,true));space(pane,4)
                    val line=row()
                    fun current()=if(isStart)draft.from else draft.to
                    val pick=button(current().takeIf{it.isNotBlank()}?.let{displayDateText(it)}?:"dd MMM yyyy",false).apply{
                        withIcon("calendar",gold,16);background=fieldBackground();setTextColor(ink);gravity=Gravity.START or Gravity.CENTER_VERTICAL
                    }
                    fun assign(v:String){if(isStart)draft.from=v else draft.to=v;pick.text=if(v.isBlank())"dd MMM yyyy" else displayDateText(v);status()}
                    pick.setOnClickListener{
                        val cal=Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
                        val parts=current().split("-")
                        if(parts.size==3)runCatching{cal.set(parts[0].toInt(),parts[1].toInt()-1,parts[2].toInt())}
                        val d=android.app.DatePickerDialog(this,{_,y,m,day->assign(String.format(Locale.US,"%04d-%02d-%02d",y,m+1,day))},cal.get(Calendar.YEAR),cal.get(Calendar.MONTH),cal.get(Calendar.DAY_OF_MONTH))
                        d.datePicker.maxDate=System.currentTimeMillis();d.show();trackSessionDialog(d)
                    }
                    line.addView(pick,LinearLayout.LayoutParams(0,dp(46),1f))
                    line.addView(button("×",false).apply{contentDescription="Clear "+label;setOnClickListener{assign("")}},LinearLayout.LayoutParams(dp(40),dp(46)).apply{leftMargin=dp(4)})
                    pane.addView(line);space(pane,12)
                }
                dateControl("From date",true);dateControl("To date",false)
                pane.addView(txt("Date filters apply within the selected financial period.",12f,muted))
            }else{
                val key=selected.key
                val selectedValues=draft.selections.getOrPut(key){linkedSetOf()}
                val options=(source.flatMap{r->OsrTableFilters.values(key){field->value(r,field)}}+selectedValues).distinctBy{it.lowercase(Locale.ROOT)}.sortedWith(String.CASE_INSENSITIVE_ORDER)
                val paymentLabels=if(key in setOf("payment_mode","gc_payment_mode"))jsonRows(dashboard.optJSONArray("filter_payment_options")).associate{
                    val suffix=it.optString("suffix");("****"+suffix) to (it.optString("bank")+" - "+it.optString("holder")+" (****"+suffix+")")
                }else emptyMap()
                fun optionLabel(option:String)=paymentLabels[option]?:option
                val optionSearch=EditText(this).apply{hint="Search options";setSingleLine();setTextColor(ink);setHintTextColor(muted);textSize=controlSize(13f);typeface=uiFont();background=fieldBackground();setPadding(dp(10),0,dp(10),0)}
                pane.addView(optionSearch,LinearLayout.LayoutParams(-1,dp(42)));space(pane,6)
                val optionList=column();pane.addView(optionList)
                fun optionsFor(query:String){
                    optionList.removeAllViews()
                    val shown=options.filter{it.contains(query,true)||optionLabel(it).contains(query,true)}
                    if(shown.isEmpty())optionList.addView(txt("No options available",13f,muted))
                    for(option in shown){
                        val cb=CheckBox(this@MainActivity).apply{
                            text=optionLabel(option);isChecked=selectedValues.any{it.equals(option,true)};setTextColor(ink);textSize=controlSize(13f);typeface=uiFont()
                            buttonTintList=android.content.res.ColorStateList.valueOf(accent);minHeight=dp(44);setPadding(0,dp(4),0,dp(4))
                            setOnCheckedChangeListener{_,checked->if(checked)selectedValues.add(option) else selectedValues.removeAll{it.equals(option,true)};status()}
                        }
                        optionList.addView(cb,LinearLayout.LayoutParams(-1,-2))
                    }
                }
                optionSearch.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){optionsFor(s?.toString().orEmpty())};override fun afterTextChanged(e:Editable?){} })
                optionsFor("")
            }
            status()
        }
        clear.setOnClickListener{draft.clear();render()}
        apply.setOnClickListener{
            if(draft.from.isNotBlank()&&draft.to.isNotBlank()&&draft.from>draft.to){toast("From date must be before To date.");return@setOnClickListener}
            tableFilters[section]=draft.copyState();dialog.dismiss();onApply()
        }
        dialog.setContentView(shell);dialog.show();trackSessionDialog(dialog)
        dialog.window?.apply{
            setBackgroundDrawableResource(android.R.color.transparent);addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        }
        render()
    }
    private fun showTapDialog(title:String,glyph:String,subtitle:String="",build:(LinearLayout,android.app.Dialog)->Unit){
        if(isDestroyed||isFinishing||!loggedIn)return
        val dialog=android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val shell=column().apply{background=rounded(surface,16);clipToOutline=true}
        val header=sectionHeader(title,glyph)
        header.addView(button("×",false).apply{
            contentDescription="Close dialog";background=rounded(Color.TRANSPARENT,8);setTextColor(white)
            setOnClickListener{dialog.dismiss()}
        },LinearLayout.LayoutParams(dp(40),dp(42)));shell.addView(header,LinearLayout.LayoutParams(-1,-2))
        val body=column().apply{setPadding(dp(14),dp(12),dp(14),dp(14))}
        if(subtitle.isNotBlank()){
            body.addView(txt(subtitle,12f,muted).apply{maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END})
            space(body,10)
        }
        build(body,dialog)
        val maxHeight=(resources.displayMetrics.heightPixels*.64f).roundToInt()
        val scroller=object:ScrollView(this){
            override fun onMeasure(w:Int,h:Int){
                val cap=if(MeasureSpec.getMode(h)==MeasureSpec.UNSPECIFIED)maxHeight else minOf(MeasureSpec.getSize(h),maxHeight)
                super.onMeasure(w,MeasureSpec.makeMeasureSpec(cap,MeasureSpec.AT_MOST))
            }
        }.apply{isFillViewport=false;isVerticalScrollBarEnabled=true;addView(body,FrameLayout.LayoutParams(-1,-2))}
        shell.addView(scroller,LinearLayout.LayoutParams(-1,-2))
        shell.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
        val footer=row().apply{gravity=Gravity.END;setPadding(dp(14),dp(8),dp(14),dp(10))}
        footer.addView(button("Close").apply{setOnClickListener{dialog.dismiss()}},LinearLayout.LayoutParams(dp(108),dp(44)));shell.addView(footer)
        dialog.setContentView(shell);dialog.show();trackSessionDialog(dialog)
        dialog.window?.apply{
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setLayout(minOf(resources.displayMetrics.widthPixels-dp(24),dp(640)),ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }
    private fun showCellDetail(title:String,value:String,subtitle:String=""){
        showTapDialog(title,"info",subtitle){body,_->
            val card=column().apply{background=panelBg(9);setPadding(dp(14),dp(14),dp(14),dp(14))}
            card.addView(txt(value.ifBlank{"—"},15f,ink).apply{setTextIsSelectable(true);setLineSpacing(dp(3).toFloat(),1f)})
            body.addView(card,LinearLayout.LayoutParams(-1,-2))
        }
    }
    private fun openLinks(arr:JSONArray?,context:String="",section:Section?=null,key:String?=null){
        val items=jsonRows(arr).filter{OsrAttachmentPreview.isDriveLink(it.optString("link"))}
        val subtitle=listOf(context,items.size.toString()+if(items.size==1)" file" else " files").filter{it.isNotBlank()}.joinToString(" · ")
        showTapDialog("Uploaded files","file",subtitle){body,dialog->
            if(items.isEmpty()){
                body.addView(centered("No uploaded files available",14f,muted).apply{setPadding(dp(8),dp(18),dp(8),dp(18))})
            }else items.forEachIndexed{i,a->
                val name=attachmentName(a,"File "+(i+1))
                val ext=OsrAttachmentNames.extension(name)
                val pdf=ext=="pdf"||name.startsWith("pdf",true)
                val image=ext in setOf("png","jpg","jpeg","gif","webp","bmp","heic","heif")||name.startsWith("screenshot",true)
                val type=if(pdf)"PDF document" else if(image)"Screenshot" else "Attachment"
                val fileColor=if(pdf)red else if(image)green else accent
                val rowCard=row().apply{background=fieldBackground();setPadding(dp(9),dp(9),dp(7),dp(9));gravity=Gravity.CENTER_VERTICAL}
                val badge=FrameLayout(this).apply{background=rounded(if(appearance.dark)goldBg else 0xfff5f4f0.toInt(),10)}
                val badgeIcon=ImageView(this).apply{setImageDrawable(icon(if(pdf)"pdf" else if(image)"image" else "file",fileColor,21));scaleType=ImageView.ScaleType.CENTER_INSIDE}
                badge.addView(badgeIcon,FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
                rowCard.addView(badge,LinearLayout.LayoutParams(dp(44),dp(44)).apply{rightMargin=dp(9)})
                val detail=column().apply{gravity=Gravity.CENTER_VERTICAL}
                detail.addView(txt(name,12f,ink,true).apply{setLineSpacing(0f,1f);letterSpacing=0f;maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END})
                space(detail,3);detail.addView(txt(listOf(OsrCreditStatements.label(a.optString("month")),type).filter{it.isNotBlank()}.joinToString(" · "),11f,muted))
                rowCard.addView(detail,LinearLayout.LayoutParams(0,-2,1f))
                rowCard.addView(button("View",false).apply{
                    withIcon("eye",gold,15);contentDescription="View "+name
                    setOnClickListener{dialog.dismiss();previewAttachment(name,link=a.optString("link"),section=section,key=key,statementMonth=a.optString("month").takeIf{it.isNotBlank()})}
                },LinearLayout.LayoutParams(dp(86),dp(42)).apply{leftMargin=dp(5)})
                body.addView(rowCard,LinearLayout.LayoutParams(-1,-2).apply{if(i>0)topMargin=dp(8)})
            }
        }
    }
    private fun displayedCell(obj:JSONObject,c:Col):String{
        // Voucher/PIN values never escape through display, generic table PDF or search feedback.
        if(active.key=="gift_cards"&&c.k in setOf("voucher_number","voucher_pin")){
            if(c.k=="voucher_pin")return if(value(obj,c.k).isBlank())"—" else "••••"
            val suffix=value(obj,"voucher_last4").takeIf{it.matches(Regex("[A-Za-z0-9]{4}"))}
            return if(value(obj,c.k).isBlank())"—" else if(suffix!=null)"•••• "+suffix else "••••"
        }
        val fileCol=c.k in listOf("files","screenshots","statement");val arr=if(fileCol)obj.optJSONArray(c.k) else null
        var v=if(fileCol)if(arr!=null&&arr.length()>0)arr.length().toString()+" file(s)" else "—" else value(obj,c.k)
        if(active.key=="credit_cards"&&c.k=="statement")v=if(monthly){if((arr?.length()?:0)>0)"View statement" else "Not uploaded"} else "${arr?.length()?:0} / ${selectableMonths().size} months"
        if(c.k=="is_delivered")v=if(delivered(obj))"Delivered" else "Pending"
        if(!fullDashboard&&c.k=="card_number"&&v.isNotBlank())v="•••• "+v.takeLast(4)
        if(c.num&&v.isNotBlank())v=money(obj.optDouble(c.k,0.0))
        else if(c.k in setOf("deposit_count","payment_count"))v=IndianNumbers.units(v)
        else if(c.k in displayedDateFields)v=displayDateText(v)
        if(c.k=="profit_loss"&&obj.optDouble("sell",0.0)<=0)v="—"
        return v
    }
    private fun showAllOrders(){
        if(!loggedIn||!ready||(!cachedReadOnly&&(loading||loadError))||active.key!="orders")return
        statusFilter="";tableFilters.remove("orders");page=0;search.setText("");display()
        scrollToOrders("Showing all orders")
    }
    private fun openCashReceipt(){
        if(!loggedIn||!ready||active.key!="orders"||cachedReadOnly||loading||loadError||openingCashReceipt)return
        val source=api;val generation=requestGeneration
        openingCashReceipt=true;progress.visibility=View.VISIBLE;add.isEnabled=false
        executor.execute{
            val result=runCatching{cashReceiptRequest(source)}
            runOnUiThread{
                openingCashReceipt=false
                if(!isDestroyed&&loggedIn&&api===source&&requestGeneration==generation&&active.key=="orders"){
                    progress.visibility=View.GONE;add.isEnabled=true
                    result.fold(onSuccess={data->
                        val options=OsrCashReceipt.options(data)
                        if(options.suppliers.isEmpty())toast("No suppliers with pending cash.") else cashReceiptForm(options)
                    },onFailure={error->fail(error as? Exception ?: Exception("Could not load Cash Pending."))})
                }
            }
        }
    }
    private fun cashReceiptForm(options:OsrCashReceipt.Options){
        if(!loggedIn||isDestroyed)return
        val source=api
        val dialog=android.app.Dialog(this,if(appearance.dark)R.style.Theme_WebsiteToAPK_Dark_Form else R.style.Theme_WebsiteToAPK_Form)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box=column().apply{setPadding(dp(16),dp(10),dp(16),dp(18));isFocusableInTouchMode=true}
        fun heading(title:String){box.addView(txt(title,13f,muted,true).apply{setPadding(0,dp(8),0,dp(5))})}
        fun chooser(items:List<String>,description:String)=spinner(items,0,multiline=true).apply{contentDescription=description}
        heading("Select Supplier with Pending Cash *")
        val supplier=chooser(listOf("Choose a supplier")+options.suppliers.map{it.name},"Cash supplier")
        box.addView(supplier,LinearLayout.LayoutParams(-1,dp(60)))
        val info=txt("",13f,muted,true).apply{contentDescription="Supplier pending cash and order count";setPadding(0,dp(8),0,dp(8));visibility=View.GONE}
        box.addView(info)
        heading("Cash Received Amount (₹) *")
        val amount=EditText(this).apply{
            contentDescription="Cash received amount";hint="0.00";setSingleLine(true)
            inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            filters=arrayOf(android.text.InputFilter.LengthFilter(18));textSize=controlSize(14f);typeface=uiFont()
            setTextColor(ink);setHintTextColor(muted);background=fieldBackground();setPadding(dp(12),dp(8),dp(12),dp(8));minHeight=dp(48)
        }
        box.addView(amount,LinearLayout.LayoutParams(-1,-2));trackInput(amount)
        heading("Tag (optional)")
        val tag=chooser(listOf("No tag")+OsrCashReceipt.tags,"Cash receipt tag")
        box.addView(tag,LinearLayout.LayoutParams(-1,dp(56)))
        val destination=column().apply{visibility=View.GONE}
        val destinationLabel=txt("",13f,muted,true).apply{setPadding(0,dp(7),0,dp(5))}
        destination.addView(destinationLabel)
        val bank=chooser(listOf("Choose a bank account")+options.banks.map{it.label},"Cash receipt bank account")
        val credit=chooser(listOf("Choose a credit card")+options.cards.map{it.label},"Cash receipt credit card")
        destination.addView(bank,LinearLayout.LayoutParams(-1,dp(64)));destination.addView(credit,LinearLayout.LayoutParams(-1,dp(64)))
        box.addView(destination)
        heading("Cash Received Date *")
        var iso=dateToday()
        val date=button(displayDateText(iso),false).apply{contentDescription="Cash received date";gravity=Gravity.START or Gravity.CENTER_VERTICAL;setTextColor(ink);background=fieldBackground();withIcon("calendar",gold,17)}
        box.addView(date,LinearLayout.LayoutParams(-1,dp(48)))
        fun setDate(value:String){iso=value;date.text=displayDateText(value)}
        date.setOnClickListener{
            val cal=Calendar.getInstance()
            runCatching{cal.time=SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(iso)!!}
            val picker=android.app.DatePickerDialog(this,{_,y,m,d->setDate(String.format(Locale.US,"%04d-%02d-%02d",y,m+1,d))},cal.get(Calendar.YEAR),cal.get(Calendar.MONTH),cal.get(Calendar.DAY_OF_MONTH))
            picker.datePicker.maxDate=System.currentTimeMillis();picker.show();trackSessionDialog(picker)
        }
        fun selectedSupplier()=options.suppliers.getOrNull(supplier.selectedItemPosition-1)
        fun selectedTag()=OsrCashReceipt.tags.getOrNull(tag.selectedItemPosition-1).orEmpty()
        supplier.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                val selected=selectedSupplier()
                info.visibility=if(selected==null)View.GONE else View.VISIBLE
                if(selected!=null)info.text="Pending Cash: "+money(selected.pending.toDouble())+"\nOrders Count: "+selected.count
                setDate(selected?.latestDate?.takeIf{it<=dateToday()}?:dateToday())
            }
            override fun onNothingSelected(parent:AdapterView<*>?){info.visibility=View.GONE}
        }
        fun updateTag(){
            val kind=OsrCashReceipt.destination(selectedTag())
            destination.visibility=if(kind==OsrCashReceipt.Destination.NONE)View.GONE else View.VISIBLE
            bank.visibility=if(kind==OsrCashReceipt.Destination.BANK)View.VISIBLE else View.GONE
            credit.visibility=if(kind==OsrCashReceipt.Destination.CREDIT)View.VISIBLE else View.GONE
            destinationLabel.text=if(kind==OsrCashReceipt.Destination.CREDIT)"Credit Card *" else "Bank Account *"
            bank.setSelection(0);credit.setSelection(0)
        }
        tag.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){updateTag()}
            override fun onNothingSelected(parent:AdapterView<*>?){updateTag()}
        }
        updateTag()
        val shell=column().apply{background=rounded(surface,14);clipToOutline=true}
        var submitting=false
        var sent:OsrCashReceipt.Submission?=null
        var confirmed=false
        val close=button("×",false).apply{contentDescription="Close Cash Pending form";setTextColor(white);background=rounded(Color.TRANSPARENT,6);setOnClickListener{dialog.dismiss()}}
        val hd=sectionHeader("EDIT CASH ANALYTICS","edit");hd.addView(close,LinearLayout.LayoutParams(dp(36),dp(36)));shell.addView(hd)
        val scroll=ScrollView(this).apply{isFillViewport=false;addView(box)}
        shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val divider=View(this).apply{setBackgroundColor(border)};shell.addView(divider,LinearLayout.LayoutParams(-1,dp(1)))
        val footer=row().apply{setPadding(dp(12),dp(9),dp(12),dp(9))}
        val cancel=button("Cancel",false).apply{background=fieldBackground();setTextColor(muted);setOnClickListener{dialog.dismiss()}}
        val save=button("Update Cash").apply{contentDescription="Update Cash";background=rounded(0xff187d89.toInt(),8);withIcon("save",white,16)}
        footer.addView(View(this),LinearLayout.LayoutParams(0,1,1f));footer.addView(cancel,LinearLayout.LayoutParams(-2,dp(44)).apply{rightMargin=dp(6)})
        footer.addView(save,LinearLayout.LayoutParams(-2,dp(44)));shell.addView(footer)
        val error=txt("",12f,red).apply{visibility=View.GONE;setPadding(0,dp(8),0,0)}
        box.addView(error)
        val controls=listOf<View>(supplier,amount,tag,bank,credit,date)
        fun busy(on:Boolean){
            submitting=on;save.isEnabled=!on;cancel.isEnabled=!on;close.isEnabled=!on
            controls.forEach{it.isEnabled=!on&&sent==null}
            dialog.setCancelable(!on);dialog.setCanceledOnTouchOutside(!on)
            if(!on)hideFormBlocker()
        }
        save.setOnClickListener{
            if(submitting||!loggedIn||api!==source||!dialog.isShowing)return@setOnClickListener
            val receipt=sent?:try{
                val selected=selectedSupplier()?:throw IllegalArgumentException("Choose a supplier.")
                val dest=when(OsrCashReceipt.destination(selectedTag())){
                    OsrCashReceipt.Destination.BANK->options.banks.getOrNull(bank.selectedItemPosition-1)
                    OsrCashReceipt.Destination.CREDIT->options.cards.getOrNull(credit.selectedItemPosition-1)
                    else->null
                }
                OsrCashReceipt.submission(selected,amount.text.toString(),iso,dateToday(),selectedTag(),dest)
            }catch(e:IllegalArgumentException){toast(e.message?:"Check receipt details.");return@setOnClickListener}
            sent=receipt;error.visibility=View.GONE
            busy(true);showFormBlocker(dialog,"UPDATING CASH...","Please wait while we record the receipt")
            executor.execute{
                val result=runCatching{cashReceiptSubmit(source,receipt)}
                runOnUiThread{
                    if(!isDestroyed&&loggedIn&&api===source&&dialog.isShowing){
                        busy(false)
                        result.fold(onSuccess={answer->
                            if(!answer.optBoolean("ok")){
                                error.text="Receipt not confirmed. Retry the same payment, or close and refresh before a new payment.";error.visibility=View.VISIBLE;save.text="Retry same payment"
                            }else{
                                confirmed=true;dialog.dismiss();toast("Cash updated successfully");loadSection();refreshReminders(force=true)
                            }
                        },onFailure={err->
                            if(err is SessionExpired){dialog.dismiss();fail(err)}
                            else{
                                error.text="Receipt not confirmed. Retry the same payment, or close and refresh before a new payment.";error.visibility=View.VISIBLE
                                save.text="Retry same payment"
                                toast(err.message?:"Unable to confirm receipt.")
                            }
                        })
                    }
                }
            }
        }
        val overlay=FrameLayout(this).apply{isClickable=true;setOnClickListener{if(!submitting)dialog.dismiss()}}
        shell.isClickable=true;shell.alpha=0f;overlay.addView(shell,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        val viewport=OsrFormViewport(this,dialog,overlay,shell,scroll,box,hd,divider,footer)
        dialog.setOnDismissListener{
            viewport.close()
            if(sent!=null&&!confirmed&&!isDestroyed&&loggedIn&&api===source){loadSection();toast("Refreshing before another payment. Check the receipt history.")}
        }
        dialog.setContentView(overlay);viewport.prepareWindow();box.requestFocus()
        dialog.show();trackSessionDialog(dialog);viewport.attach()
    }
    private fun showCashPendingOrders(){
        if(!loggedIn||!ready||(!cachedReadOnly&&(loading||loadError))||active.key!="orders")return
        // Website retains global text search and sort, replacing prior custom filters.
        statusFilter="cash";page=0;tableFilters.remove("orders")
        display()
        scrollToOrders(if(visibleRows.isEmpty())"No matching cash pending orders" else "${visibleRows.size} cash pending orders")
    }
    private fun scrollToOrders(message:String){
        val current=recordBox
        val scrollingTable=tableScroll
        scrollingTable.post{scrollingTable.scrollTo(0,0)}
        homeScroll.post{if(loggedIn&&active.key=="orders"&&recordBox===current){
            homeScroll.smoothScrollTo(0,current.top+content.top);toast(message)
        }}
    }
    private fun display(){
        if(!ready||!loggedIn)return
        hideGiftTableSecret()
        statusChips.forEach{(key,b)->b.setTextColor(if(key==statusFilter)white else gold);b.background=rounded(if(key==statusFilter)accent else goldBg,6);b.isSelected=key==statusFilter}
        tableFilterButton.text=filterTitle(active.key);tableFilterButton.isEnabled=!loading&&!loadError
        val base=rows.filter{withinPeriod(it)}
        val extra=filterState(active.key)
        val q=search.text.toString().lowercase(Locale.ROOT)
        val cols=columns().filter{monthly||it.k!="statement"||active.key=="credit_cards"};val sort=cols.firstOrNull{it.k==sortKey}?:cols.firstOrNull{it.k==active.date}
        var filtered=base.filter{extra.matches(active.key){key->value(it,key)}&&(q.isBlank()||it.toString().lowercase(Locale.ROOT).contains(q)||displayedDateFields.any{key->displayDateText(value(it,key)).lowercase(Locale.ROOT).contains(q)})&&when(statusFilter){
            "pending"->!delivered(it);"stock"->inStock(it);"cash"->cashPendingFilter(it)
            "available"->it.optDouble("remaining_balance",0.0)>0&& !value(it,"redeem_status").equals("Redeemed",true)
            "redeemed"->value(it,"redeem_status").equals("Redeemed",true)||it.optDouble("remaining_balance",0.0)<=0
            "active_main"->value(it,"status").ifBlank{"Active"}.equals("Active",true)&&value(it,"card_type").lowercase(Locale.ROOT).replace("-"," ")!="add on"
            "active"->value(it,"status").ifBlank{"Active"}.equals("Active",true);"closed"->value(it,"status").equals("Closed",true);else->true}}
        if(sort!=null){filtered=if(sort.num)filtered.sortedBy{it.optDouble(sort.k,0.0)} else filtered.sortedBy{value(it,sort.k)};if(sortDesc)filtered=filtered.reversed()}
        visibleRows=filtered
        if(::tablePdfButton.isInitialized)tablePdfButton.isEnabled=!cachedReadOnly&&!loading&&!loadError&&filtered.isNotEmpty()
        page=page.coerceIn(0,maxOf(0,(filtered.size-1)/pageSize))
        val first=page*pageSize;val last=minOf(first+pageSize,filtered.size)
        val offset=tableScroll.scrollX;table.removeAllViews()
        summary.text=IndianNumbers.units(filtered.size.toString())
        val heading=row().apply{setBackgroundColor(tableHeader)}
        for(c in cols){heading.addView(centered(c.t+if(c.sortable)if(sort?.k==c.k)if(sortDesc)" ▼" else " ▲" else " ↕" else "",12f,muted,true).apply{setPadding(dp(4),0,dp(4),0);if(c.sortable){isFocusable=true;setOnClickListener{sortDesc=if(sortKey==c.k)!sortDesc else true;sortKey=c.k;page=0;display()}}},LinearLayout.LayoutParams(dp(c.w),dp((40*appearance.scale.coerceAtLeast(1f)).roundToInt())))}
        val copyActions=active.key in setOf("orders","gift_cards")
        val actionWidth=if(copyActions)112 else if(active.key=="credit_cards")60 else 94
        heading.addView(centered("Actions",12f,muted,true),LinearLayout.LayoutParams(dp(actionWidth),dp(40)));table.addView(heading)
        for((index,obj) in filtered.subList(first,last).withIndex()){
            val tr=row().apply{setBackgroundColor(if(index%2==0)surface else bg)}
            for(c in cols){
                val fileCol=c.k in listOf("files","screenshots","statement");val arr=if(fileCol)obj.optJSONArray(c.k) else null
                val v=displayedCell(obj,c)
                val color=when{fileCol->gold;c.k=="profit_loss"&&obj.optDouble(c.k,0.0)<0->red;c.k=="profit_loss"->green;c.k=="is_delivered"->if(delivered(obj))green else amber;c.k=="status"||c.k=="redeem_status"->if(v.equals("Active",true)||v.equals("Available",true))green else muted;else->ink}
                if(active.key=="gift_cards"&&c.k in setOf("voucher_number","voucher_pin")){
                    val field=c.k
                    val key=value(obj,active.id)
                    val isRecord=key.isNotBlank()&&!obj.optBoolean("is_sum_row")
                    val item=row().apply{gravity=Gravity.CENTER;setPadding(dp(4),0,dp(4),0)}
                    // Only server-approved last4 values; a short PIN has no suffix.
                    val closedText=if(field=="voucher_number"&&value(obj,"voucher_last4").matches(Regex("[A-Za-z0-9]{4}")))v
                        else if(field=="voucher_pin"&&value(obj,"voucher_pin_last4").matches(Regex("[0-9]{4}")))"•••• "+value(obj,"voucher_pin_last4")
                        else ""
                    val secretText=centered(closedText,13f,ink).apply{
                        visibility=if(closedText.isEmpty())View.GONE else View.VISIBLE
                        setTextIsSelectable(false);isLongClickable=false;isSaveEnabled=false;maxLines=3
                        // Wrap digits tightly next to the eye; cap long revealed values within the cell.
                        maxWidth=dp(c.w-48-8);setPadding(0,0,dp(3),0)
                    }
                    item.addView(secretText,LinearLayout.LayoutParams(-2,-1))
                    if(isRecord){
                        val label=if(field=="voucher_number")"voucher number" else "voucher PIN"
                        val eye=recordActionIcon("eye","View "+label,!cachedReadOnly&&!loading&&!loadError,iconSize=15){}.apply{
                            setBackgroundColor(Color.TRANSPARENT)
                            setPadding(0,0,if(closedText.isEmpty())0 else dp(20),0)
                        }
                        eye.setOnClickListener{revealGiftSecret(key,field,secretText,eye,closedText)}
                        item.addView(eye,LinearLayout.LayoutParams(dp(48),dp(48)))
                    }
                    tr.addView(item,LinearLayout.LayoutParams(dp(c.w),dp((54*appearance.scale.coerceAtLeast(1f)).roundToInt())))
                    continue
                }
                val cell=centered(v.ifBlank{"—"},13f,color).apply{setPadding(dp(7),dp(4),dp(7),dp(4));maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END}
                if(fileCol&&((arr!=null&&arr.length()>0)||(active.key=="credit_cards"&&c.k=="statement"&&!monthly))&&!cachedReadOnly&&!loading&&!loadError){cell.isFocusable=true;cell.setOnClickListener{openRecordAttachments(active,obj,arr)}}
                else if(c.k in listOf("memo","imei_number","model_number"))cell.setOnClickListener{showCellDetail(c.t,v,sectionTitle())}
                tr.addView(cell,LinearLayout.LayoutParams(dp(c.w),dp((54*appearance.scale.coerceAtLeast(1f)).roundToInt())))
            }
            val actions=row().apply{gravity=Gravity.CENTER;setPadding(dp(3),0,dp(3),0)}
            val section=active;val key=value(obj,section.id)
            if(copyActions){
                val objectName=if(section.key=="orders")"Order" else "Gift Card"
                actions.addView(recordActionIcon("copy","Copy $objectName to Add form",key.isNotBlank()&&!cachedReadOnly){openForm(null,copyFrom=key)},LinearLayout.LayoutParams(dp(48),dp(48)).apply{rightMargin=dp(4)})
                actions.addView(recordActionIcon("edit","Edit $objectName",key.isNotBlank()&&!cachedReadOnly){openForm(key)},LinearLayout.LayoutParams(dp(48),dp(48)))
            }else if(section.key=="credit_cards"){
                actions.addView(recordActionIcon("edit","Edit Credit Card",key.isNotBlank()&&!cachedReadOnly&&!loading&&!loadError){openForm(key)},LinearLayout.LayoutParams(dp(48),dp(48)))
            }else{
                actions.addView(button("Edit",false).apply{withIcon("edit",gold,14);isEnabled=key.isNotBlank()&&!cachedReadOnly;setOnClickListener{openForm(key)}},LinearLayout.LayoutParams(dp(82),dp(42)))
            }
            tr.addView(actions,LinearLayout.LayoutParams(dp(actionWidth),dp(if(copyActions||section.key=="credit_cards")54 else 48)))
            table.addView(tr);table.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
        }
        if(filtered.isEmpty())table.addView(txt(if(loading&&!cachedReadOnly)"Loading records…" else if(loadError&&!cachedReadOnly)"Unable to load records. Tap Refresh." else if(active.key=="orders"&&statusFilter=="cash")"No matching cash pending orders" else "No matching records",14f,muted).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(12),0,0,0)},LinearLayout.LayoutParams(dp(300),dp(60)))
        tableScroll.post{tableScroll.scrollTo(offset,0)}
        pages.text=if(loading&&!cachedReadOnly)"Loading…" else if(loadError&&!cachedReadOnly)"Unavailable" else if(filtered.isEmpty())"0 entries" else "${first+1}–$last of ${filtered.size}"
        prev.isEnabled=page>0&&(!loading||cachedReadOnly);next.isEnabled=last<filtered.size&&(!loading||cachedReadOnly)
    }
    private fun hideGiftTableSecret(){
        giftRevealGeneration++;giftRevealPending=false
        giftRevealReset?.invoke();giftRevealReset=null;giftRevealTarget=null
    }
    private fun hideGiftSecrets(){
        hideGiftTableSecret()
        giftFormHiders.values.toList().forEach{it()}
    }
    private fun revealGiftSecret(key:String,field:String,cell:TextView,eye:ImageButton,closedText:String){
        if(field !in setOf("voucher_number","voucher_pin")||!loggedIn||!activityResumed||vault.remaining()<=0||
            !ready||cachedReadOnly||loading||loadError||active.key!="gift_cards"||key.isBlank()||
            rows.none{!it.optBoolean("is_sum_row")&&value(it,"id")==key})return
        val same=giftRevealTarget===cell
        hideGiftTableSecret()
        if(same)return
        val generation=++giftRevealGeneration
        giftRevealTarget=cell
        val label=if(field=="voucher_number")"voucher number" else "voucher PIN"
        fun setEye(revealed:Boolean){
            eye.setImageDrawable(icon(if(revealed)"eye_off" else "eye",gold,15))
            eye.contentDescription=(if(revealed)"Hide " else "View ")+label
            if(android.os.Build.VERSION.SDK_INT>=26)eye.tooltipText=eye.contentDescription
        }
        giftRevealReset={cell.text=closedText;cell.visibility=if(closedText.isEmpty())View.GONE else View.VISIBLE;eye.setPadding(0,0,if(closedText.isEmpty())0 else dp(20),0);setEye(false)}
        setEye(true)
        val uiGeneration=requestGeneration;val owner=userEmail;val source=api
        giftRevealPending=true
        executor.execute{
            val result=runCatching{
                val record=giftDetailRequest(key)
                require(value(record,"id")==key)
                // Retain only the explicitly requested field, never the detail response.
                value(record,field)
            }
            runOnUiThread{
                if(generation!=giftRevealGeneration)return@runOnUiThread
                giftRevealPending=false
                if(isDestroyed||!loggedIn||!activityResumed||vault.remaining()<=0||userEmail!=owner||api!==source||
                    requestGeneration!=uiGeneration||active.key!="gift_cards"||cachedReadOnly||loading||loadError)return@runOnUiThread
                if(result.isFailure){
                    hideGiftTableSecret()
                    if(result.exceptionOrNull() is SessionExpired)lockSession(true)
                    else toast("Unable to view gift card details. Try again.")
                    return@runOnUiThread
                }
                cell.text=result.getOrNull().orEmpty().ifBlank{"—"};cell.visibility=View.VISIBLE;eye.setPadding(0,0,dp(20),0)
            }
        }
    }
    private fun giftSecretField(input:EditText,field:String):LinearLayout{
        val label=if(field=="voucher_number")"voucher number" else "voucher PIN"
        input.transformationMethod=android.text.method.PasswordTransformationMethod.getInstance()
        input.isSaveEnabled=false
        input.imeOptions=input.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        if(android.os.Build.VERSION.SDK_INT>=26)input.importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        input.background=rounded(Color.TRANSPARENT,0)
        val container=row().apply{background=fieldBackground();gravity=Gravity.CENTER_VERTICAL}
        container.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        val toggle=recordActionIcon("eye","Show $label",true){}
        fun setRevealed(revealed:Boolean){
            val start=input.selectionStart.coerceIn(0,input.length());val end=input.selectionEnd.coerceIn(0,input.length())
            input.transformationMethod=if(revealed)null else android.text.method.PasswordTransformationMethod.getInstance()
            input.setSelection(start,end);input.typeface=uiFont()
            toggle.setImageDrawable(icon(if(revealed)"eye_off" else "eye",gold,20))
            toggle.contentDescription=(if(revealed)"Hide " else "Show ")+label
            if(android.os.Build.VERSION.SDK_INT>=26)toggle.tooltipText=toggle.contentDescription
        }
        toggle.setOnClickListener{setRevealed(input.transformationMethod!=null)}
        giftFormHiders[input]={setRevealed(false)}
        container.addView(toggle,LinearLayout.LayoutParams(dp(48),dp(48)))
        return container
    }
    private fun recordActionIcon(name:String,description:String,enabled:Boolean,iconSize:Int=20,action:()->Unit)=ImageButton(this).apply{
        setImageDrawable(icon(name,gold,iconSize));scaleType=ImageView.ScaleType.CENTER_INSIDE
        background=rounded(goldBg,6);contentDescription=description;isEnabled=enabled;isFocusable=true
        if(android.os.Build.VERSION.SDK_INT>=26)tooltipText=description
        setOnClickListener{action()}
    }
    private fun openForm(key:String?,copyFrom:String?=null){
        if(!loggedIn||!add.isEnabled||cachedReadOnly||loading||loadError)return
        val section=active;val gen=requestGeneration
        val copying=copyFrom!=null
        if(copying&&(key!=null||section.key !in setOf("orders","gift_cards")||copyFrom.isNullOrBlank()))return
        val today=dateToday()
        progress.visibility=View.VISIBLE;add.isEnabled=false
        executor.execute{
            try{
                val detail=if(copyFrom!=null){
                    val source=api.detail(section,copyFrom)
                    val draft=OsrCopyDraft.build(section.key,today){value(source,it)}
                    JSONObject().apply{draft.forEach{(field,v)->put(field,v)}}
                }else if(key==null)JSONObject() else api.detail(section,key)
                val banks=if(section.key in setOf("cash_deposits","bill_payments","gift_cards"))api.list(sections.first{it.key=="bank_accounts"}) else emptyList()
                val cards=if(section.key in setOf("bill_payments","gift_cards"))api.list(sections.first{it.key=="credit_cards"}) else emptyList()
                val debitCards=if(section.key=="gift_cards")api.list(sections.first{it.key=="debit_cards"}) else emptyList()
                runOnUiThread{if(!isDestroyed&&loggedIn&&gen==requestGeneration&&active.key==section.key){progress.visibility=View.GONE;add.isEnabled=true;form(section,key,detail,banks,cards,debitCards,copying)}}
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&loggedIn&&gen==requestGeneration&&active.key==section.key){progress.visibility=View.GONE;add.isEnabled=true;fail(e)}}}
        }
    }
    private fun form(section:Section,key:String?,record:JSONObject,banks:List<JSONObject>,cards:List<JSONObject>,debitCards:List<JSONObject>,copying:Boolean=false){
        val box=column().apply{setPadding(dp(16),dp(10),dp(16),dp(18));isFocusableInTouchMode=true}
        val readers=linkedMapOf<String,()->String>()
        var giftPaymentValid:()->Boolean={true}
        val accountChoices=banks.map{OsrPaymentChoices.Account(value(it,"id"),value(it,"bank_account_name"),value(it,"holder_name"),value(it,"account_last4"))}
        val edits=linkedMapOf<String,EditText>()
        val fieldBoxes=linkedMapOf<String,LinearLayout>()
        val dateValues=mutableMapOf<String,String>()
        val dateViews=mutableMapOf<String,Button>()
        val files=mutableMapOf<String,List<Uri>>()
        val mergeOriginals=mutableMapOf<String,List<Uri>>()
        val dialog=android.app.Dialog(this,if(appearance.dark)R.style.Theme_WebsiteToAPK_Dark_Form else R.style.Theme_WebsiteToAPK_Form)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        var submitting=false
        var merging=false
        val order=section.key=="orders"
        val lockedCash=order&&key!=null&&(record.optBoolean("cash_receipt_history_locked")||(record.optJSONArray("cash_in_as_date")?.length()?:0)>1)
        val moneyFields=setOf("purchase","sell","spent","cash_received","deposit_amount","payment_amount","balance","remaining_balance","card_limit")
        val dateFields=setOf("order_date","order_delivered","stock_out_as_date","cash_in_as_date","deposit_date","payment_date","expiry_date")
        val required=when(section.key){
            "orders"->setOf("platform","order_number","purchase","sell","order_date")
            "gift_cards"->setOf("brand","voucher_number","balance","remaining_balance")
            "bank_accounts"->setOf("bank_account_name","holder_name","account_number","ifsc_code","status")
            "cash_deposits"->setOf("bank_id","deposit_amount","deposit_date")
            "debit_cards"->setOf("bank_name","holder_name","card_type","card_number","status")
            "credit_cards"->setOf("bank_name","holder_name","card_number","card_status")
            else->setOf("card_id","payment_amount","payment_date")
        }
        fun title(field:String)=when(field){
            "purchase"->"Purchase Amount (₹)";"sell"->"Sell Amount (₹)";"spent"->"Amount Spent (₹)"
            "cash_received"->"Cash Received (₹)";"order_delivered"->"Delivery Date";"stock_out_as_date"->"Stock Out";"cash_in_as_date"->"Cash In"
            "is_delivered"->"Delivery Status";"tpc"->"TPC";"imei_number"->"IMEI Number";"ifsc_code"->"IFSC Code";"voucher_pin"->"Voucher PIN"
            "gc_platform"->"App / Website";"gc_percent"->"Discount (%)";"gc_payment_mode"->"Bank Account / Card";"bank_id"->"Bank Account";"card_id"->"Credit Card";"debit_by"->"Debit By"
            "card_status"->"Status";"due_date_override"->"Due Date (day)";"statement_date"->"Statement Date (day)";"order_id"->"Order ID"
            "deposit_amount"->"Deposit Amount (₹)";"payment_amount"->"Payment Amount (₹)";"balance"->"Balance (₹)";"remaining_balance"->"Remaining Balance (₹)";"card_limit"->"Card Limit (₹)"
            else->label(field).split(" ").joinToString(" "){it.replaceFirstChar{c->c.uppercase()}}
        }
        fun placeholder(field:String)=when(field){
            "platform"->"Enter Platform (e.g. Amazon)";"order_number"->"Enter Order Number";"model_number"->"Enter Model Number";"imei_number"->"Enter IMEI Number"
            "mobile_number"->"Enter Mobile Number";"payment_mode"->"Enter Payment Mode";"memo"->"Enter Memo";"tpc"->"-";"to_supply"->"Enter Supplier"
            "brand"->"e.g. Amazon";"voucher_number"->"Enter Voucher Number";"voucher_pin"->"Enter PIN";"gc_platform"->"e.g. Amazon, Flipkart";"gc_percent"->"e.g. 5";"gc_payment_mode"->"Enter Bank Account/Card"
            "bank_account_name"->"e.g. State Bank of India";"bank_name"->"e.g. HDFC Bank";"holder_name"->"Full name as per records";"account_number"->"Enter Account Number";"ifsc_code"->"e.g. SBIN0001234"
            "card_number"->"Last 4 digits only";"statement_date"->"e.g. 15";"due_date_override"->"e.g. 05";"transaction_id"->"Enter Transaction / Reference Number"
            "app_name"->"e.g. GPay, PhonePe";"order_id"->"Enter order number if applicable"
            in moneyFields->"0.00";else->"Enter "+title(field)
        }
        fun caption(parent:LinearLayout,field:String){
            parent.addView(txt(title(field)+(if(field in required)" *" else ""),13f,muted,true).apply{setPadding(0,dp(7),0,dp(5))})
        }
        fun displayDate(iso:String):String=if(iso.isBlank())"dd MMM yyyy" else displayDateText(iso)
        fun setDate(field:String,value:String){dateValues[field]=value;dateViews[field]?.apply{text=displayDate(value);setTextColor(if(value.isBlank())muted else ink)}}
        fun readDate(field:String):String{
            val raw=record.opt(field)
            if(raw is JSONArray){
                return (0 until raw.length()).map{raw.optString(it)}.filter{it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))}.maxOrNull().orEmpty()
            }
            return value(record,field).takeIf{it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))}.orEmpty()
        }
        fun plannedName(uri:Uri,attachmentField:String):String{
            val original=runCatching{OsrAttachmentMerge.uploadInfo(this,uri,attachmentField).name}.getOrElse{OsrAttachmentPreview.displayName(this,uri)}
            fun field(key:String)=readers[key]?.invoke().orEmpty()
            return if(order)OsrAttachmentNames.order(original,field("order_date"),field("order_number"),field("platform"),field("payment_mode"))
            else if(section.key=="bill_payments"){
                val card=cards.firstOrNull{value(it,"id")==field("card_id")}
                if(card==null)original else OsrAttachmentNames.payment(original,field("payment_date"),value(card,"holder_name"),value(card,"bank_name"),value(card,"card_number").takeLast(4))
            }else original
        }
        fun addAttachment(name:String){
            val parent=column().apply{setPadding(0,dp(5),0,dp(5))}
            parent.addView(txt(when(name){"screenshots","payment_screenshots"->"Screenshots";else->"PDF Files"},13f,muted,true))
            space(parent,5)
            val picker=row().apply{background=fieldBackground();setPadding(dp(4),dp(3),dp(6),dp(3))}
            val selected=txt("No file chosen",12f,muted).apply{setPadding(dp(8),0,0,0)}
            fun planned(uri:Uri)=plannedName(uri,name)
            fun discardMerged(){
                files[name].orEmpty().filter{it.scheme=="file"}.forEach{OsrAttachmentMerge.delete(this@MainActivity,it)}
                mergeOriginals.remove(name)
            }
            val previewButton=button("Preview",false)
            fun updateSelected(uris:List<Uri>){
                selected.text=when(uris.size){0->"No file chosen";1->"1 file selected";else->"${uris.size} files selected"}
                previewButton.visibility=if(uris.isEmpty())View.GONE else View.VISIBLE
            }
            fun openSelectedPreview(){
                if(merging||submitting||!dialog.isShowing)return
                val uris=files[name].orEmpty().toList()
                if(uris.isEmpty())return
                activeAttachmentPreview?.close()
                val viewer=OsrAttachmentPreview(this@MainActivity,accent,uiFont(),::trackSessionDialog)
                activeAttachmentPreview=viewer
                val originalSelection=mergeOriginals[name]
                val mergeAction:(()->Unit)?=if(uris.size<2)null else {
                    {
                        fun merge(direction:AttachmentLayout.Direction){
                            if(merging||submitting||isDestroyed||!dialog.isShowing)return
                            viewer.close()
                            val originals=files[name].orEmpty().toList()
                            if(originals.size<2)return
                            merging=true
                            showFormBlocker(dialog,"MERGING...","Preparing a new local file. Your originals will not be changed.")
                            attachmentMergeExecutor.execute{
                                val result=runCatching{OsrAttachmentMerge.merge(this@MainActivity,name,originals,direction)}
                                runOnUiThread{
                                    merging=false
                                    if(!isDestroyed)hideFormBlocker()
                                    if(isDestroyed||!dialog.isShowing){result.getOrNull()?.let{OsrAttachmentMerge.delete(this@MainActivity,it)}}
                                    else result.onSuccess{merged->
                                        mergeOriginals[name]=originals;files[name]=listOf(merged);updateSelected(listOf(merged))
                                        openSelectedPreview()
                                    }.onFailure{err->toast(err.message?.take(180)?:"Merge failed. Original selections kept.");openSelectedPreview()}
                                }
                            }
                        }
                        val message=if(name=="pdfs")
                            "Create one visual PDF. All pages are retained; text, links, forms and signatures may be flattened. Originals are unchanged."
                            else "Create one JPG in selection order. Vertical merge uses equal widths and preserves aspect ratios. Originals are unchanged."
                        AlertDialog.Builder(this@MainActivity).setTitle("Merge ${uris.size} files").setMessage(message)
                            .setNegativeButton("Cancel",null)
                            .setNeutralButton("Horizontal"){_,_->merge(AttachmentLayout.Direction.HORIZONTAL)}
                            .setPositiveButton("Vertical"){_,_->merge(AttachmentLayout.Direction.VERTICAL)}.show().also{trackSessionDialog(it)}
                    }
                }
                val undoAction:(()->Unit)?=originalSelection?.let{originals->
                    {viewer.close();discardMerged();files[name]=originals;updateSelected(originals);openSelectedPreview()}
                }
                val removeAction:()->Unit={
                    val marked=BooleanArray(uris.size)
                    AlertDialog.Builder(this@MainActivity).setTitle("Remove selected files")
                        .setMultiChoiceItems(uris.map{OsrAttachmentPreview.displayName(this@MainActivity,it)}.toTypedArray(),marked){_,which,checked->marked[which]=checked}
                        .setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->
                            if(marked.any{it}){
                                viewer.close()
                                if(originalSelection!=null)discardMerged()
                                val remaining=uris.filterIndexed{i,_->!marked[i]}
                                files[name]=remaining;updateSelected(remaining)
                                if(remaining.isNotEmpty())openSelectedPreview()
                            }
                        }.show().also{trackSessionDialog(it)}
                }
                if(uris.size==1){
                    viewer.show(planned(uris.single()),local=uris.single(),undoAction=undoAction,removeAction=removeAction)
                }else{
                    viewer.showSelected(uris.map{planned(it) to it},requireNotNull(mergeAction),removeAction)
                }
            }
            previewButton.setOnClickListener{openSelectedPreview()}
            updateSelected(emptyList())
            picker.addView(button("Choose files",false).apply{setOnClickListener{
                if(merging||submitting)return@setOnClickListener
                pendingFilePreview={picked->
                    // Another picker selection appends; duplicates and cancellation do not
                    // erase earlier files. If a composite existed, restore originals first.
                    val previous=mergeOriginals[name]?:files[name].orEmpty()
                    runCatching{AttachmentLayout.append(previous,picked,OsrAttachmentMerge.MAX_FILES)}.onSuccess{combined->
                        discardMerged();files[name]=combined;updateSelected(combined)
                    }.onFailure{toast(it.message?:"Too many files.")}
                }
                val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
                    addCategory(Intent.CATEGORY_OPENABLE);type=if(name=="pdfs")"application/pdf" else "image/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(intent,721)
            }},LinearLayout.LayoutParams(-2,dp(40)))
            picker.addView(selected,LinearLayout.LayoutParams(0,-2,1f));picker.addView(previewButton,LinearLayout.LayoutParams(-2,dp(40)));parent.addView(picker)
            val stored=if(name=="payment_screenshots")"screenshots" else name
            val existing=record.optJSONArray(stored)
            if(existing!=null&&existing.length()>0){
                parent.addView(txt("Uploaded files",12f,muted,true).apply{setPadding(0,dp(9),0,dp(4))})
                for(i in 0 until existing.length()){
                    val raw=existing.opt(i)
                    val a=if(raw is JSONObject)raw else JSONObject().put("link",raw?.toString().orEmpty())
                    val link=a.optString("link")
                    if(OsrAttachmentPreview.isDriveLink(link)){
                        val filename=attachmentName(a,if(name=="pdfs")"PDF "+(i+1) else "Screenshot "+(i+1))
                        val line=row().apply{background=fieldBackground();setPadding(dp(8),dp(4),dp(4),dp(4))}
                        line.addView(txt(filename,12f,ink).apply{maxLines=3;letterSpacing=0f;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
                        line.addView(button("View",false).apply{setOnClickListener{
                            previewAttachment(filename,link=link,section=section,key=key,onDeleted={parent.removeView(line)})
                        }},LinearLayout.LayoutParams(dp(76),dp(40)))
                        parent.addView(line,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
                    }
                }
            }
            box.addView(parent,LinearLayout.LayoutParams(-1,-2))
        }
        val fields=when(section.key){
            "orders"->"platform order_number model_number imei_number mobile_number purchase sell stock_out_as_date payment_mode spent profit_display tpc order_date order_delivered to_supply cash_received cash_in_as_date screenshots pdfs is_delivered memo"
            "gift_cards"->"brand voucher_number voucher_pin expiry_date balance remaining_balance gc_platform gc_percent mobile_number gc_payment_mode spent highlight_match"
            "bank_accounts"->"bank_account_name holder_name account_number ifsc_code status"
            "cash_deposits"->"bank_id deposit_amount transaction_id deposit_date"
            "debit_cards"->"bank_name holder_name card_type card_number status"
            "credit_cards"->"bank_name holder_name card_type card_status statement_date due_date_override card_limit card_number"
            else->"card_id payment_amount payment_date debit_by transaction_id app_name order_id payment_screenshots"
        }.split(" ")
        var profit:TextView?=null
        for(field in fields){
            if(field in setOf("screenshots","pdfs","payment_screenshots")){addAttachment(field);continue}
            val parent=column();fieldBoxes[field]=parent;box.addView(parent,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(5)})
            if(field=="profit_display"){
                parent.addView(txt("Profit/Loss (₹)",13f,muted,true).apply{setPadding(0,dp(7),0,dp(5))})
                profit=txt("₹0.00",16f,muted,true).apply{setPadding(0,dp(10),0,dp(12))}
                parent.addView(profit);continue
            }
            caption(parent,field)
            val v=value(record,field)
            if(field=="highlight_match"||field=="is_delivered"){
                val sw=Switch(this).apply{typeface=uiFont();textSize=controlSize(14f);thumbTintList=android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(gold,muted));isChecked=v in setOf("1","1.0","true","True");text=if(field=="is_delivered"){if(isChecked)"Delivered" else "Pending"}else "Highlight matching gift cards";setTextColor(if(isChecked)green else muted)}
                sw.setOnCheckedChangeListener{_,checked->if(field=="is_delivered"){sw.text=if(checked)"Delivered" else "Pending";sw.setTextColor(if(checked)green else amber)}}
                parent.addView(sw,LinearLayout.LayoutParams(-1,dp(48)));readers[field]={if(sw.isChecked)"1" else if(field=="highlight_match")"" else "0"};continue
            }
            if(field=="card_id"){
                // Shared add/edit bill payment selector: labels are presentation only; the original ID is submitted.
                val choices=OsrBillCardChoices.build(cards.map{card->
                    OsrBillCardChoices.Card(value(card,"id"),value(card,"bank_name"),value(card,"holder_name"),value(card,"card_type"),value(card,"card_number"))
                },v)
                val spin=spinner(choices.items.map{it.label},choices.selectedIndex,multiline=true)
                parent.addView(spin,LinearLayout.LayoutParams(-1,dp((64*appearance.scale.coerceAtLeast(1f)).roundToInt())))
                readers[field]={choices.idAt(spin.selectedItemPosition)};continue
            }
            if(field in setOf("bank_id","debit_by")){
                val choices=OsrPaymentChoices.banks(accountChoices,v)
                val spin=spinner(choices.items.map{it.label},choices.selectedIndex,multiline=true)
                parent.addView(spin,LinearLayout.LayoutParams(-1,dp((64*appearance.scale.coerceAtLeast(1f)).roundToInt())))
                readers[field]={choices.idAt(spin.selectedItemPosition)};continue
            }
            if(field=="gc_payment_mode"){
                val cardChoices=cards.map{OsrPaymentChoices.Card(value(it,"bank_name"),value(it,"holder_name"),value(it,"card_type"),value(it,"card_number"),"Credit Card")}+
                    debitCards.map{OsrPaymentChoices.Card(value(it,"bank_name"),value(it,"holder_name"),value(it,"card_type"),value(it,"card_number"),"Debit Card")}
                val choices=OsrPaymentChoices.gifts(accountChoices,cardChoices,v,copying)
                val spin=spinner(choices.items.map{it.label},choices.selectedIndex,multiline=true)
                parent.addView(spin,LinearLayout.LayoutParams(-1,dp((64*appearance.scale.coerceAtLeast(1f)).roundToInt())))
                val custom=EditText(this).apply{
                    setSingleLine(true);inputType=InputType.TYPE_CLASS_TEXT;imeOptions=imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI;textSize=controlSize(14f);typeface=uiFont()
                    setTextColor(ink);setHintTextColor(muted);hint="e.g. UPI or Bank 1234";background=fieldBackground()
                    setPadding(dp(11),dp(9),dp(11),dp(9));minHeight=dp(46)
                    filters=arrayOf(android.text.InputFilter.LengthFilter(160),android.text.InputFilter{source,start,end,dest,dstart,dend->
                        val proposed=dest.subSequence(0,dstart).toString()+source.subSequence(start,end)+dest.subSequence(dend,dest.length)
                        if(OsrPaymentChoices.unsafeCustom(proposed)){error="Enter only the last four digits.";""}else null
                    })
                    visibility=View.GONE
                }
                parent.addView(custom,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
                spin.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                    override fun onItemSelected(adapter:AdapterView<*>?,view:View?,position:Int,id:Long){
                        custom.visibility=if(choices.isCustom(position))View.VISIBLE else View.GONE
                    }
                    override fun onNothingSelected(adapter:AdapterView<*>?){custom.visibility=View.GONE}
                }
                giftPaymentValid={choices.payload(spin.selectedItemPosition,custom.text.toString())!=null}
                readers[field]={choices.payload(spin.selectedItemPosition,custom.text.toString()).orEmpty()};continue
            }
            if(field in setOf("status","card_status","card_type")){
                val opts=when(field){"card_type"->if(section.key=="credit_cards")listOf("Cashback Card","Add On","Reward Points")else listOf("Debit Card","Prepaid Card");else->listOf("Active","Closed")}
                val choices=if(v.isNotBlank()&&v !in opts)opts+v else opts
                val spin=spinner(choices,choices.indexOf(v).coerceAtLeast(0));parent.addView(spin,LinearLayout.LayoutParams(-1,dp(46)))
                readers[field]={choices.getOrNull(spin.selectedItemPosition).orEmpty()};continue
            }
            if(field in dateFields){
                val initial=readDate(field).ifBlank{if(key==null&&!copying&&field in setOf("order_delivered","deposit_date","payment_date"))dateToday() else ""}
                val pick=button(displayDate(initial),false).apply{typeface=uiFont();gravity=Gravity.START or Gravity.CENTER_VERTICAL;setTextColor(if(initial.isBlank())muted else ink);background=fieldBackground();withIcon("calendar",gold,17)}
                dateViews[field]=pick;dateValues[field]=initial
                pick.setOnClickListener{
                    val cal=Calendar.getInstance()
                    val iso=dateValues[field].orEmpty()
                    if(iso.isNotBlank())runCatching{cal.time=SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(iso)!!}
                    val d=android.app.DatePickerDialog(this,{_,y,m,day->setDate(field,String.format(Locale.US,"%04d-%02d-%02d",y,m+1,day))},cal.get(Calendar.YEAR),cal.get(Calendar.MONTH),cal.get(Calendar.DAY_OF_MONTH))
                    if(field in setOf("order_date","stock_out_as_date","cash_in_as_date"))d.datePicker.maxDate=System.currentTimeMillis()
                    if(field !in required)d.setButton(AlertDialog.BUTTON_NEUTRAL,"Clear"){_,_->setDate(field,"")}
                    d.show();trackSessionDialog(d)
                }
                parent.addView(pick,LinearLayout.LayoutParams(-1,dp(46)))
                readers[field]={if(parent.visibility==View.VISIBLE)dateValues[field].orEmpty()else ""};continue
            }
            val giftSecret=section.key=="gift_cards"&&field in setOf("voucher_number","voucher_pin")
            val edit=(if(giftSecret)OsrGiftSecretInput(this)else EditText(this)).apply{
                setSingleLine(field!="memo");inputType=when{
                    field in moneyFields||field=="gc_percent"->InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    field=="mobile_number"->InputType.TYPE_CLASS_PHONE
                    field=="card_number"||field=="statement_date"||field=="due_date_override"->InputType.TYPE_CLASS_NUMBER
                    giftSecret->InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    field=="memo"->InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    else->InputType.TYPE_CLASS_TEXT
                }
                imeOptions=imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                textSize=controlSize(14f);typeface=uiFont();setTextColor(ink);setHintTextColor(muted);hint=placeholder(field)
                background=if(field in moneyFields)rounded(Color.TRANSPARENT,0) else fieldBackground()
                setPadding(dp(11),dp(9),dp(11),dp(9));minHeight=dp(46)
                if(field=="card_number")filters=arrayOf(android.text.InputFilter.LengthFilter(4))
                if(field=="memo"){minLines=3;gravity=Gravity.TOP or Gravity.START}
                setText(if(giftSecret)v else if(v.isNotBlank()&&v!="-")v else if(key==null&&order&&field in moneyFields)"0" else if(key==null&&order&&field=="to_supply"&&!copying)"-" else "")
            }
            edits[field]=edit
            if(field in moneyFields){
                // Accept visual grouping commas while preserving raw numeric API payloads.
                edit.keyListener=android.text.method.DigitsKeyListener.getInstance("0123456789.,")
                edit.setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                var formatting=false
                fun groupInput(){
                    if(formatting)return
                    val old=edit.text.toString();val pos=edit.selectionStart.coerceIn(0,old.length)
                    val logical=old.take(pos).count{it!=','}
                    val raw=IndianNumbers.raw(old)
                    if(raw.count{it=='.'}>1)return
                    val formatted=IndianNumbers.group(raw)
                    if(formatted!=old){
                        formatting=true;edit.setText(formatted);var cursor=0;var seen=0
                        while(cursor<formatted.length&&seen<logical){if(formatted[cursor]!=',')seen++;cursor++}
                        edit.setSelection(cursor.coerceIn(0,formatted.length));formatting=false
                    }
                }
                edit.addTextChangedListener(object:TextWatcher{
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
                    override fun afterTextChanged(e:Editable?){groupInput()}
                });groupInput()
            }
            trackInput(edit)
            readers[field]={if(field in moneyFields)IndianNumbers.raw(edit.text.toString())else edit.text.toString()}
            if(giftSecret)parent.addView(giftSecretField(edit,field),LinearLayout.LayoutParams(-1,-2))
            else if(field in moneyFields){
                val currency=row().apply{background=fieldBackground()}
                currency.addView(txt("₹",15f,muted,true).apply{setPadding(dp(12),0,0,0)})
                currency.addView(edit,LinearLayout.LayoutParams(0,-2,1f));parent.addView(currency)
            }else parent.addView(edit,LinearLayout.LayoutParams(-1,-2))
        }
        if(section.key=="credit_cards"&&monthly){
            val month=OsrCreditStatements.iso(periodYear(),monthValues[chosenMonth.coerceIn(0,11)])
            val statementPanel=column().apply{setPadding(0,dp(5),0,dp(5))}
            statementPanel.addView(txt("Upload Statement · "+OsrCreditStatements.label(month),13f,muted,true))
            space(statementPanel,5)
            val existing=jsonRows(record.optJSONArray("statements")).firstOrNull{it.optString("month")==month&&OsrAttachmentPreview.isDriveLink(it.optString("link"))}
            val picker=row().apply{background=fieldBackground();setPadding(dp(4),dp(3),dp(6),dp(3))}
            val selected=txt(if(existing==null)"No PDF chosen" else "Statement uploaded",12f,muted).apply{setPadding(dp(8),0,0,0)}
            val pick=button("Choose PDF",false).apply{contentDescription="Choose credit card statement PDF"}
            val preview=button("View",false).apply{visibility=if(existing==null)View.GONE else View.VISIBLE}
            val clear=button("×",false).apply{contentDescription="Remove selected statement";visibility=View.GONE}
            fun selection(uri:Uri?){
                if(uri==null){files.remove("statement_file");selected.text="No PDF chosen";preview.visibility=View.GONE;clear.visibility=View.GONE}
                else{files["statement_file"]=listOf(uri);selected.text=OsrAttachmentPreview.displayName(this@MainActivity,uri);preview.visibility=View.VISIBLE;clear.visibility=View.VISIBLE}
            }
            pick.isEnabled=existing==null
            pick.setOnClickListener{
                if(merging||submitting)return@setOnClickListener
                pendingFilePreview={picked->
                    if(picked.size==1){
                        val uri=picked.single()
                        runCatching{OsrAttachmentMerge.uploadInfo(this@MainActivity,uri,"statement_file")}.onSuccess{selection(uri)}.onFailure{toast("Choose a PDF statement.")}
                    }
                }
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type="application/pdf";addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)},721)
            }
            clear.setOnClickListener{selection(null)}
            preview.setOnClickListener{
                val uri=files["statement_file"]?.singleOrNull()
                if(uri!=null)previewAttachment(OsrAttachmentPreview.displayName(this@MainActivity,uri),local=uri)
                else if(existing!=null)previewAttachment(attachmentName(existing,"Statement.pdf"),link=existing.optString("link"),section=section,key=key,statementMonth=month,onDeleted={selected.text="Statement deleted. Close and reopen to upload a replacement.";preview.visibility=View.GONE})
            }
            picker.addView(pick,LinearLayout.LayoutParams(-2,dp(42)));picker.addView(selected,LinearLayout.LayoutParams(0,-2,1f))
            picker.addView(preview,LinearLayout.LayoutParams(-2,dp(42)));picker.addView(clear,LinearLayout.LayoutParams(dp(40),dp(42)))
            statementPanel.addView(picker);box.addView(statementPanel,LinearLayout.LayoutParams(-1,-2))
            readers["statement_month"]={month}
        }
        if(order){
            fun numeric(f:String)=edits[f]?.text?.toString()?.let{IndianNumbers.raw(it)}?.trim()?.toDoubleOrNull()?.takeIf{it.isFinite()}?:0.0
            fun conditional(f:String,on:Boolean){fieldBoxes[f]?.visibility=if(on)View.VISIBLE else View.GONE;if(on&&dateValues[f].isNullOrBlank()&&!(lockedCash&&f=="cash_in_as_date"))setDate(f,dateToday())}
            fun refresh(){
                val sell=numeric("sell");val tpc=numeric("tpc").coerceAtLeast(0.0)
                val amount=if(sell>0)sell-numeric("purchase")-tpc else 0.0
                profit?.apply{text=money(amount);setTextColor(if(amount>0)green else if(amount<0)red else muted)}
                conditional("stock_out_as_date",sell>0);conditional("cash_in_as_date",numeric("cash_received")>0)
            }
            for(f in listOf("purchase","sell","tpc","cash_received"))edits[f]?.addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){refresh()}
                override fun afterTextChanged(e:Editable?){}
            })
            refresh()
            if(lockedCash){
                edits["cash_received"]?.isEnabled=false
                dateViews["cash_in_as_date"]?.isEnabled=false
                fieldBoxes["cash_received"]?.addView(txt("Receipt history is preserved. Use Cash Analytics to edit cash receipts.",12f,muted))
            }
        }
        val shell=column().apply{background=rounded(surface,14);clipToOutline=true}
        val objectName=when(section.key){"orders"->"Order";"gift_cards"->"Gift Card";"bank_accounts"->"Bank Account";"cash_deposits"->"Cash Deposit";"debit_cards"->"Debit Card";"credit_cards"->"Credit Card";else->"Bill Payment"}
        val close=button("×",false).apply{contentDescription="Close form";setTextColor(white);background=rounded(Color.TRANSPARENT,6);setOnClickListener{dialog.dismiss()}}
        val hd=sectionHeader((if(key==null)"ADD NEW " else "EDIT ")+objectName.uppercase(Locale.US),if(key==null)"plus" else "edit")
        hd.addView(close,LinearLayout.LayoutParams(dp(36),dp(36)));shell.addView(hd)
        val scroll=ScrollView(this).apply{isFillViewport=false;addView(box)}
        shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val footerDivider=View(this).apply{setBackgroundColor(border)}
        shell.addView(footerDivider,LinearLayout.LayoutParams(-1,dp(1)))
        val footer=row().apply{setPadding(dp(12),dp(9),dp(12),dp(9))}
        val cancel=button("Cancel",false).apply{background=fieldBackground();setTextColor(muted);setOnClickListener{dialog.dismiss()}}
        val save=button(if(key==null)"Add "+objectName else "Save changes").apply{background=rounded(0xff187d89.toInt(),8);withIcon("save",white,16)}
        val del=if(key!=null)button("Delete",false).apply{setTextColor(red);background=rounded(if(appearance.dark)0xff46232d.toInt() else 0xffffedf1.toInt(),8)}else null
        if(del!=null)footer.addView(del,LinearLayout.LayoutParams(-2,dp(44)).apply{rightMargin=dp(6)})
        footer.addView(View(this),LinearLayout.LayoutParams(0,1,1f))
        footer.addView(cancel,LinearLayout.LayoutParams(-2,dp(44)).apply{rightMargin=dp(6)})
        footer.addView(save,LinearLayout.LayoutParams(-2,dp(44)));shell.addView(footer)
        fun busy(on:Boolean){
            submitting=on;save.isEnabled=!on;cancel.isEnabled=!on;close.isEnabled=!on;del?.isEnabled=!on
            dialog.setCancelable(!on);dialog.setCanceledOnTouchOutside(!on)
            if(!on)hideFormBlocker()
        }
        fun mutate(action:String,payload:Map<String,String>,attachments:Map<String,List<Uri>>){
            if(submitting||merging||isDestroyed||!dialog.isShowing)return
            val deleting=action=="delete"
            busy(true)
            showFormBlocker(dialog,if(deleting)"DELETING..." else "SAVING...",if(deleting)"Please wait while we delete the record" else "Please wait while we save your changes")
            executor.execute{
                val result=runCatching{api.mutate(section,action,key,payload,attachments)}
                runOnUiThread{
                    if(!isDestroyed&&loggedIn&&dialog.isShowing){
                        busy(false)
                        result.fold(
                            onSuccess={message->dialog.dismiss();toast(if(deleting)"Deleted" else message);loadSection();refreshReminders(force=true)},
                            onFailure={error->
                                if(error is SessionExpired)dialog.dismiss()
                                fail(error as? Exception ?: Exception("Unable to complete the request.",error))
                            }
                        )
                    }
                }
            }
        }
        save.setOnClickListener{
            if(submitting||merging)return@setOnClickListener
            if(!giftPaymentValid()){toast("Enter only the last four digits in the payment method.");return@setOnClickListener}
            val values=readers.mapValues{it.value().trim()}
            val invalidAmount=moneyFields.firstOrNull{!values[it].isNullOrBlank()&&values[it]?.toDoubleOrNull()?.isFinite()!=true}
            if(invalidAmount!=null){toast("Enter a valid "+title(invalidAmount)+".");return@setOnClickListener}
            val absent=required.firstOrNull{values[it].isNullOrBlank()}
            if(absent!=null){toast(title(absent)+" is required.");fieldBoxes[absent]?.let{scroll.smoothScrollTo(0,it.top)};edits[absent]?.requestFocus();return@setOnClickListener}
            if(order){
                val sell=values["sell"]?.toDoubleOrNull()?:0.0;val cash=values["cash_received"]?.toDoubleOrNull()?:0.0
                if(cash>sell){toast("Cash received cannot be greater than sell amount.");return@setOnClickListener}
                if(lockedCash&&!OsrCashReceipt.preservesHistory(record,values["cash_received"].orEmpty(),values["cash_in_as_date"].orEmpty())){
                    toast("Use Cash Analytics to edit the receipt history.");return@setOnClickListener
                }
            }
            val payload=values.filterValues{it.isNotEmpty()}.toMutableMap()
            if(order&&!payload.containsKey("is_delivered"))payload["is_delivered"]="0"
            mutate(if(key==null)"add" else "update",payload,files.toMap())
        }
        del?.setOnClickListener{
            AlertDialog.Builder(this).setTitle("Delete this record?")
                .setMessage(if(section.key in listOf("bank_accounts","credit_cards","orders"))"This can also remove related payments, deposits or uploaded files. This cannot be undone in the app." else "This permanently deletes the selected record.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                    mutate("delete",emptyMap(),emptyMap())
                }.show().also{trackSessionDialog(it)}
        }
        // The full-window transparent dialog receives IME/system bar insets;
        // only the rounded form card is resized, not the underlying Activity.
        val overlay=FrameLayout(this).apply{
            isClickable=true;setOnClickListener{if(!submitting&&!merging)dialog.dismiss()}
        }
        shell.isClickable=true // Taps inside the card never trigger outside cancellation.
        shell.alpha=0f // Avoid a first-frame flash until safe bounds are measured.
        overlay.addView(shell,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        val viewport=OsrFormViewport(this,dialog,overlay,shell,scroll,box,hd,footerDivider,footer)
        dialog.setOnDismissListener{
            viewport.close()
            if(section.key=="gift_cards")for(field in listOf("voucher_number","voucher_pin")){
                edits[field]?.let{input->giftFormHiders.remove(input)?.invoke();input.text?.clear()};record.remove(field)
            }
            pendingFilePreview=null
            files.values.flatten().filter{it.scheme=="file"}.forEach{OsrAttachmentMerge.delete(this@MainActivity,it)}
        }
        dialog.setContentView(overlay)
        viewport.prepareWindow()
        box.requestFocus() // Opening Add/Edit/Copy must not raise the keyboard.
        dialog.show();trackSessionDialog(dialog)
        viewport.attach()
    }
    @Deprecated("Legacy file picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(loggedIn&&vault.remaining()<=0)lockSession(true)
        if(requestCode==TABLE_PDF_REQUEST){handleTablePdf(if(resultCode==RESULT_OK)data?.data else null);return}
        if(requestCode==OsrAttachmentPreview.DOWNLOAD_REQUEST){activeAttachmentPreview?.onLegacyDownloadResult(if(resultCode==RESULT_OK)data?.data else null);return}
        if(requestCode==OsrUpdate.PERMISSION_REQUEST){
            waitingInstallPermission=false
            if(updater.canInstall()&&updateRelease!=null&&loggedIn&&updateButton?.isShown==true){
                // User explicitly started this update and granted install permission.
                installUpdate()
            }else{updateStatus=if(updater.canInstall())"Verified. Tap Install to continue." else "Installation permission not granted. Tap Install to retry.";renderUpdateControls()}
            return
        }
        if(requestCode==OsrUpdate.INSTALL_REQUEST){
            installingUpdate=false
            val applied=updater.appliedVersion()
            if(applied!=null&&applied==updateRelease?.version){
                appliedUpdateVersion=applied;updateRelease=null;updateStatus="Update applied · v"+applied
            }else if(resultCode==RESULT_OK){
                // Android confirmed the installer action; the next process verifies the actual installed version.
                updateStatus="Applying update · reopen OSR after Android finishes"
            }else{
                updater.cancelPending();updateStatus="Installation not completed. Tap Install to retry."
            }
            renderUpdateControls();return
        }
        if(requestCode==721){
            val callback=pendingFilePreview;pendingFilePreview=null
            if(resultCode!=RESULT_OK||data==null||callback==null)return
            val uris=mutableListOf<Uri>()
            data.clipData?.let{for(i in 0 until it.itemCount)it.getItemAt(i).uri?.let{u->uris.add(u)}}
            data.data?.let{uris.add(it)}
            val picked=uris.distinct().filter{it.scheme=="content"}
            if(picked.size!=uris.distinct().size){toast("Choose files through the system document picker.");return}
            if(picked.isNotEmpty())callback(picked)
        }
    }
    override fun onDestroy(){idleHandler.removeCallbacks(idleCheck);hideGiftSecrets();vault.close();activeAttachmentPreview?.close();activeAttachmentPreview=null;attachmentMergeExecutor.shutdownNow();pdfExecutor.shutdownNow();pendingTablePdf=null;pendingPdfOwner="";installHandler.removeCallbacks(installPoll);hideFormBlocker();loggedIn=false;requestGeneration++;executor.shutdownNow();updatesExecutor.shutdownNow();super.onDestroy()}
}
