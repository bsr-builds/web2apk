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

private class OsrApi(private val activity: Activity) {
    private val root=BuildConfig.WEB_URL.trimEnd('/')
    private val origin=URI(root)
    private val cookies=CookieManager(null,CookiePolicy.ACCEPT_ORIGINAL_SERVER)
    private var csrf=""
    init { require(origin.scheme=="https" && origin.host=="osr-qjr7.onrender.com" && origin.userInfo==null) }
    fun clear(){cookies.cookieStore.removeAll();csrf=""}
    private fun enc(v:String)=URLEncoder.encode(v,"UTF-8")
    private fun endpoint(path:String)=URL(root+path)
    private fun open(path:String,method:String):HttpURLConnection {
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
    private fun cookie(c:HttpURLConnection){cookies.put(c.url.toURI(),c.headerFields.filterKeys{it!=null})}
    private fun read(c:HttpURLConnection):JSONObject {
        try {
            val code=c.responseCode;cookie(c)
            if(code==401 || code==403){clear();throw SessionExpired()}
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
        clear()
        val c=open("/login","POST")
        try{
            val data=("email="+enc(email)+"&password="+enc(password)).toByteArray(Charsets.UTF_8)
            c.doOutput=true;c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use{it.write(data)}
            val status=c.responseCode;cookie(c)
            if(status !in 200..399)throw Exception("Login unavailable. Try again.")
        }finally{c.disconnect()}
        val answer=read(open("/api/native/v1/session","GET"))
        csrf=answer.optString("csrf")
        if(csrf.isBlank())throw Exception("Session could not be verified.")
        if(!answer.optBoolean("drive_connected"))throw Exception("Google Drive is disconnected on the server.")
    }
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
    fun logout(){try{read(open("/api/native/v1/logout","POST"))}finally{clear()}}
    private data class Upload(val field:String,val filename:String,val type:String,val bytes:ByteArray)
    private fun prepareUploads(files:Map<String,List<Uri>>):List<Upload>{
        val result=mutableListOf<Upload>();var total=0L
        for((field,uris) in files)for(uri in uris){
            val resolver=activity.contentResolver
            var name="attachment"
            resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())name=it.getString(0)}
            name=name.replace(Regex("[^A-Za-z0-9._-]"),"_").take(120)
            val type=resolver.getType(uri)?.takeIf{it.startsWith("image/")||it=="application/pdf"}?:throw Exception("Only images or PDF files are supported.")
            val stream=java.io.ByteArrayOutputStream()
            resolver.openInputStream(uri)?.use{input->
                val buf=ByteArray(65536)
                while(true){val n=input.read(buf);if(n<0)break;total+=n;if(total>25L*1024*1024)throw Exception("Attachments exceed 25 MB.");stream.write(buf,0,n)}
            }?:throw Exception("Cannot open attachment.")
            result.add(Upload(field,name,type,stream.toByteArray()))
        }
        return result
    }
    fun mutate(section:Section,action:String,key:String?,fields:Map<String,String>,files:Map<String,List<Uri>>):String{
        // Validate all local attachments before opening the server write request.
        val uploads=prepareUploads(files)
        val c=open("/api/native/v1/records/"+section.key+"/"+action+(key?.let{"?key="+enc(it)}?:""),"POST")
        try{
            c.doOutput=true
            if(uploads.isEmpty()){
                val data=fields.entries.joinToString("&"){enc(it.key)+"="+enc(it.value)}.toByteArray(Charsets.UTF_8)
                c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");c.setFixedLengthStreamingMode(data.size)
                c.outputStream.use{it.write(data)}
            }else{
                val boundary="OSR"+UUID.randomUUID().toString().replace("-","")
                c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);c.setChunkedStreamingMode(65536)
                c.outputStream.buffered().use{out->
                    fun line(t:String){out.write(t.toByteArray(Charsets.UTF_8))}
                    fields.forEach{(name,value)->line("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")}
                    uploads.forEach{upload->
                        line("--$boundary\r\nContent-Disposition: form-data; name=\"${upload.field}\"; filename=\"${upload.filename}\"\r\nContent-Type: ${upload.type}\r\n\r\n")
                        out.write(upload.bytes);line("\r\n")
                    }
                    line("--$boundary--\r\n")
                }
            }
            return read(c).optString("message","Saved.")
        }finally{c.disconnect()}
    }
}

class MainActivity: Activity() {
    private lateinit var api:OsrApi
    private val executor=Executors.newSingleThreadExecutor()
    private val navy=Color.rgb(11,23,43);private val ink=Color.rgb(15,23,42)
    private val accent=0xff955f08.toInt();private val muted=Color.rgb(100,116,139)
    private val gold=0xffa66b08.toInt();private val goldLight=0xfff4cf75.toInt();private val goldBg=0xfffff7df.toInt()
    private val white=Color.WHITE;private val bg=Color.rgb(248,250,252)
    private val green=Color.rgb(22,163,74);private val amber=Color.rgb(217,119,6)
    private val teal=Color.rgb(37,99,235);private val red=Color.rgb(225,29,72)
    private lateinit var content:LinearLayout
    private lateinit var grid:LinearLayout
    private lateinit var chartsBox:LinearLayout
    private lateinit var alertsBox:LinearLayout
    private lateinit var analyticsBox:LinearLayout
    private lateinit var dashboardNotice:TextView
    private var dashboard=JSONObject()
    private var fullDashboard=false
    private var analyticsPage=0
    private var cacheKey=""
    private val border=Color.rgb(226,232,240)
    private fun panelBg(radius:Int=10)=GradientDrawable().apply{setColor(white);cornerRadius=dp(radius).toFloat();setStroke(dp(1),border)}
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
    private var userEmail=""
    private var drawer:View?=null
    private var ready=false
    private var loading=false
    private var loadError=false
    private val today=Calendar.getInstance()
    private val fiscalStart=today.get(Calendar.YEAR)-(if(today.get(Calendar.MONTH)<3)1 else 0)
    private val yearValues=(fiscalStart downTo minOf(2022,fiscalStart)).toList()
    private val monthValues=listOf(4,5,6,7,8,9,10,11,12,1,2,3)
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
    private var requestGeneration=0
    private var loggedIn=false
    private var pendingFileField:String?=null
    private var pendingFiles:MutableMap<String,List<Uri>>?=null
    private var pendingFileLabel:TextView?=null
    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
    private fun rounded(c:Int,r:Int=14)=GradientDrawable().apply{setColor(c);cornerRadius=dp(r).toFloat()}
    private fun uiFont(medium:Boolean=false)=Typeface.create(if(medium)"sans-serif-medium" else "sans-serif",Typeface.NORMAL)
    private fun uiSize(size:Float)=(size*0.92f).coerceAtLeast(10f)
    private fun txt(value:String,size:Float=14f,color:Int=ink,bold:Boolean=false)=TextView(this).apply{
        text=value;textSize=uiSize(size);setTextColor(color);typeface=uiFont(bold);includeFontPadding=false
    }
    private fun icon(name:String,color:Int=gold,size:Int=18)=OsrIcon(name,color,dp(size)).apply{setBounds(0,0,dp(size),dp(size))}
    private fun Button.withIcon(name:String,color:Int=gold,size:Int=18){
        setCompoundDrawablesRelative(icon(name,color,size),null,null,null);compoundDrawablePadding=dp(7)
    }
    private fun button(value:String,primary:Boolean=true)=Button(this).apply{
        text=value;isAllCaps=false;textSize=12f;typeface=uiFont(true);includeFontPadding=false;setTextColor(if(primary)white else accent)
        background=rounded(if(primary)accent else goldBg,6);minHeight=dp(40);minimumHeight=0;minWidth=0;minimumWidth=0
        setPadding(dp(10),0,dp(10),0)
    }
    private fun gradient(r:Int=0)=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xff9a6208.toInt(),0xff784809.toInt())).apply{cornerRadius=dp(r).toFloat()}
    private fun fieldBackground()=GradientDrawable().apply{setColor(white);cornerRadius=dp(8).toFloat();setStroke(dp(1),Color.rgb(218,220,224))}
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
    private fun sectionHeader(title:String,glyph:String,tail:TextView?=null):LinearLayout=row().apply{
        background=gradient();minimumHeight=dp(44);setPadding(dp(12),dp(10),dp(12),dp(10))
        val symbol=ImageView(this@MainActivity).apply{setImageDrawable(icon(glyph,white,19));scaleType=ImageView.ScaleType.CENTER_INSIDE;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        addView(symbol,LinearLayout.LayoutParams(dp(21),dp(21)).apply{rightMargin=dp(9)})
        val heading=txt(title,16f,white,true).apply{if(android.os.Build.VERSION.SDK_INT>=28)isAccessibilityHeading=true}
        addView(heading,LinearLayout.LayoutParams(0,-2,1f))
        if(tail!=null)addView(tail,LinearLayout.LayoutParams(-2,-2).apply{leftMargin=dp(8)})
    }
    private fun header(menu:Boolean):LinearLayout {
        val top=row().apply{setPadding(dp(12),dp(8),dp(12),dp(8));setBackgroundColor(white)}
        if(menu)top.addView(button("",false).apply{withIcon("menu");gravity=Gravity.CENTER;setPadding(dp(13),0,dp(13),0);contentDescription="Open navigation";setOnClickListener{toggleDrawer()}},LinearLayout.LayoutParams(dp(46),dp(44)).apply{rightMargin=dp(10)})
        val middle=column().apply{gravity=Gravity.CENTER_VERTICAL}
        middle.addView(txt(groupTitle(),20f,ink,true))
        middle.addView(txt("Manage your OSR records",12f,muted))
        top.addView(middle,LinearLayout.LayoutParams(0,-2,1f))
        top.addView(centered("OSR",12f,gold,true).apply{background=rounded(goldBg,22)},LinearLayout.LayoutParams(dp(44),dp(44)))
        return top
    }
    private fun column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun label(field:String)=field.replace("_"," ").replaceFirstChar{it.uppercase()}
    private fun value(obj:JSONObject,key:String)=obj.optString(key,"").let{if(it=="null")"" else it}
    private fun money(n:Double)=String.format(Locale.US,"₹%,.2f",n)
    private fun dateToday()=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.statusBarColor=navy;window.navigationBarColor=navy
        api=OsrApi(this)
        showLogin()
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
        textSize=size;includeFontPadding=false;typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
    }
    private data class LoginField(val box:FrameLayout,val input:EditText,val feedback:TextView,val refresh:(Boolean)->Unit)
    private fun loginInput(h:String,iconName:String,type:Int):LoginField {
        val subtle=Color.rgb(98,108,113);val fill=Color.WHITE;val dark=Color.rgb(15,23,42)
        val container=FrameLayout(this)
        val isPassword=(type and InputType.TYPE_MASK_VARIATION)==InputType.TYPE_TEXT_VARIATION_PASSWORD
        val input=EditText(this).apply{
            setSingleLine(true);inputType=type
            if(isPassword)transformationMethod=android.text.method.PasswordTransformationMethod.getInstance()
            textSize=13f;setTextColor(dark);setHintTextColor(Color.TRANSPARENT)
            hint=h;setPadding(dp(11),dp(15),dp(if(isPassword)54 else 11),0)
            setBackgroundColor(Color.TRANSPARENT);includeFontPadding=false
            isSaveEnabled=false
            if(android.os.Build.VERSION.SDK_INT>=26)importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        container.addView(input,FrameLayout.LayoutParams(-1,-1))
        val labelRow=row().apply{gravity=Gravity.CENTER_VERTICAL;isClickable=false;isFocusable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS}
        val symbol=loginIcon(iconName,subtle);labelRow.addView(symbol,LinearLayout.LayoutParams(dp(13),dp(13)).apply{rightMargin=dp(7)})
        val label=txt(h,13f,subtle).apply{textSize=13f;includeFontPadding=false}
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
            label.textSize=if(raised)10f else 13f
            symbol.layoutParams=LinearLayout.LayoutParams(dp(if(raised)10 else 13),dp(if(raised)10 else 13)).apply{rightMargin=dp(7)}
            container.background=GradientDrawable().apply{setColor(fill);cornerRadius=dp(6).toFloat();setStroke(dp(if(input.hasFocus()||invalid)2 else 1),if(invalid)red else if(input.hasFocus())accent else Color.rgb(226,232,240))}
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
    private fun showLogin(){
        loggedIn=false;ready=false;requestGeneration++;rows=emptyList();visibleRows=emptyList();drawer=null;cacheKey="";dashboard=JSONObject();fullDashboard=false
        setRoot();root.isFocusableInTouchMode=true;root.requestFocus()
        val compact=resources.configuration.screenWidthDp<=576
        val rem=13f
        val scroll=ScrollView(this).apply{isFillViewport=true;isVerticalScrollBarEnabled=false}
        root.addView(scroll,LinearLayout.LayoutParams(-1,-1))
        val pageColumn=column().apply{setBackgroundColor(Color.rgb(248,250,252))}
        scroll.addView(pageColumn,FrameLayout.LayoutParams(-1,-2))
        val top=row().apply{setPadding(dp(20),0,dp(20),0);setBackgroundColor(accent);elevation=dp(4).toFloat()}
        val left=FrameLayout(this)
        val logo=loginIcon("boxes_stacked",white).apply{background=rounded(0x33ffffff,12);setPadding(dp(12),dp(8),dp(12),dp(8))}
        left.addView(logo,FrameLayout.LayoutParams(dp(45),dp(40),Gravity.CENTER))
        top.addView(left,LinearLayout.LayoutParams(dp(60),-1))
        val middle=column().apply{gravity=Gravity.CENTER}
        middle.addView(loginText("Order Management System",if(compact)rem else 19.5f,white,true))
        middle.addView(loginText("Version 8.7 - Enhanced Edition",9.1f,white).apply{alpha=0.8f})
        top.addView(middle,LinearLayout.LayoutParams(0,-1,1f));top.addView(View(this),LinearLayout.LayoutParams(dp(60),-1))
        pageColumn.addView(top,LinearLayout.LayoutParams(-1,dp(80)))
        val main=column().apply{gravity=Gravity.CENTER;setPadding(dp(10),dp(15),dp(10),dp(15))}
        pageColumn.addView(main,LinearLayout.LayoutParams(-1,-2,1f))
        val wrap=column().apply{gravity=Gravity.CENTER;setPadding(dp(20),dp(20),dp(20),dp(20));background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(Color.rgb(248,250,252),Color.rgb(233,236,239)))}
        main.addView(wrap,LinearLayout.LayoutParams(-1,-2,1f))
        val card=column().apply{background=rounded(white,20);clipToOutline=true;elevation=dp(11).toFloat()}
        val widthDp=(resources.configuration.screenWidthDp-60).coerceIn(240,450)
        wrap.addView(card,LinearLayout.LayoutParams(dp(widthDp),-2))
        val banner=column().apply{background=gradient();gravity=Gravity.CENTER;setPadding(dp(20),dp(30),dp(20),dp(30))}
        val shield=loginIcon("shield_halved",white)
        banner.addView(shield,LinearLayout.LayoutParams(dp(if(compact)33 else 39),dp(if(compact)33 else 39)))
        space(banner,15)
        banner.addView(loginText("WELCOME BACK!",if(compact)19.5f else 23.4f,white,true).apply{letterSpacing=0.09f})
        space(banner,10)
        banner.addView(loginText("OMS v8.7 Enhanced",11.05f,white,true).apply{background=rounded(0x33ffffff,20);setPadding(dp(15),dp(5),dp(15),dp(5))})
        card.addView(banner)
        val panel=column().apply{setPadding(dp(if(compact)20 else 30),dp(if(compact)30 else 40),dp(if(compact)20 else 30),dp(if(compact)30 else 40))}
        card.addView(panel,LinearLayout.LayoutParams(-1,-2))
        panel.addView(loginText("ORDER MANAGEMENT SYSTEM",14f,Color.rgb(31,33,33),true).apply{letterSpacing=0.08f})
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
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xffe3f2fd.toInt(),0xffbbdefb.toInt())).apply{cornerRadius=dp(8).toFloat()}
            clipToOutline=true;gravity=Gravity.CENTER_VERTICAL
        }
        notice.addView(View(this).apply{setBackgroundColor(0xff2196f3.toInt())},LinearLayout.LayoutParams(dp(4),-1))
        val noticeBody=row().apply{setPadding(dp(12),dp(15),dp(15),dp(15));gravity=Gravity.TOP}
        noticeBody.addView(loginIcon("circle_info",0xff1976d2.toInt()),LinearLayout.LayoutParams(dp(12),dp(12)).apply{topMargin=dp(2);rightMargin=dp(7)})
        val security=android.text.SpannableString("Security Notice: Your session will expire after 15 minutes of inactivity for security purposes.").apply{setSpan(android.text.style.StyleSpan(Typeface.BOLD),0,16,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}
        noticeBody.addView(txt("",11.7f,0xff1976d2.toInt()).apply{text=security;includeFontPadding=false;setLineSpacing(dp(2).toFloat(),1f)},LinearLayout.LayoutParams(0,-2,1f))
        notice.addView(noticeBody,LinearLayout.LayoutParams(0,-2,1f));panel.addView(notice,LinearLayout.LayoutParams(-1,-2))
        val footer=loginText("© "+today.get(Calendar.YEAR)+" Order Management System v8.7 - Enhanced Edition",11f,white).apply{background=gradient();setPadding(dp(8),0,dp(8),0)}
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
            val overlay=FrameLayout(this).apply{setBackgroundColor(0xb3000000.toInt());isClickable=true;isFocusable=true}
            val loading=column().apply{gravity=Gravity.CENTER;setPadding(dp(16),0,dp(16),0)}
            loading.addView(ProgressBar(this).apply{indeterminateTintList=android.content.res.ColorStateList.valueOf(white)},LinearLayout.LayoutParams(dp(44),dp(44)))
            space(loading,15);loading.addView(loginText("AUTHENTICATING...",15.6f,white,true).apply{letterSpacing=0.04f})
            space(loading,8);loading.addView(loginText("Please wait while we verify your credentials",13f,white))
            overlay.addView(loading,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
            val frame=root.parent as? ViewGroup;frame?.addView(overlay,ViewGroup.LayoutParams(-1,-1))
            executor.execute{
                try{api.login(user,pass);runOnUiThread{if(!isDestroyed){frame?.removeView(overlay);password.input.text.clear();userEmail=user;loggedIn=true;showHome()}}}
                catch(e:Exception){api.clear();runOnUiThread{if(!isDestroyed){frame?.removeView(overlay);submitting=false;sign.isEnabled=true;status.visibility=View.VISIBLE;status.text=if(e is SessionExpired)"Incorrect credentials or session expired." else (e.message?:"Login failed.")}}}
            }
        }
        sign.setOnClickListener{submit()}
        email.input.setOnEditorActionListener{_,action,_->if(action==android.view.inputmethod.EditorInfo.IME_ACTION_NEXT){password.input.requestFocus();true}else false}
        password.input.setOnEditorActionListener{_,action,_->if(action==android.view.inputmethod.EditorInfo.IME_ACTION_DONE){submit();true}else false}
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
                withIcon(listOf("orders","gift","bank","card")[i],goldLight,18);textSize=12f;gravity=Gravity.CENTER_VERTICAL;setTextColor(if(activeGroup)white else Color.rgb(226,232,240))
                background=rounded(if(activeGroup)accent else navy,7)
                setOnClickListener{closeDrawer();switchSection(sec)}
            },LinearLayout.LayoutParams(-1,dp(46)).apply{bottomMargin=dp(5)})
        }
        space(menu,24);val acct=column().apply{background=rounded(Color.rgb(22,36,58),10);setPadding(dp(12),dp(14),dp(12),dp(14))}
        acct.addView(txt("Account",12f,Color.rgb(203,213,225),true));space(acct,6);acct.addView(txt(userEmail,12f,white))
        menu.addView(acct);space(menu,12)
        menu.addView(button("Logout",false).apply{withIcon("logout",goldLight);setTextColor(white);background=rounded(Color.rgb(30,41,59),7);setOnClickListener{
            closeDrawer();loggedIn=false;requestGeneration++;cacheKey="";dashboard=JSONObject();executor.execute{runCatching{api.logout()};runOnUiThread{if(!isDestroyed)showLogin()}}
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
    private fun spinner(values:List<String>,selected:Int):Spinner=Spinner(this).apply{
        adapter=object:ArrayAdapter<String>(this@MainActivity,android.R.layout.simple_spinner_item,values){
            init{setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}
            override fun getView(position:Int,convertView:View?,parent:ViewGroup):View=super.getView(position,convertView,parent).apply{
                (this as? TextView)?.apply{typeface=uiFont();textSize=12f;setTextColor(ink);includeFontPadding=false}
            }
            override fun getDropDownView(position:Int,convertView:View?,parent:ViewGroup):View=super.getDropDownView(position,convertView,parent).apply{
                (this as? TextView)?.apply{typeface=uiFont();textSize=13f;setTextColor(ink)}
            }
        }
        background=fieldBackground();setSelection(selected.coerceIn(0,values.lastIndex));setPadding(dp(8),0,dp(8),0)
    }
    private fun showHome(){
        ready=false;closeDrawer();setRoot()
        val wide=resources.configuration.screenWidthDp>=820
        val shell=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        root.addView(shell,LinearLayout.LayoutParams(-1,-1))
        if(wide)shell.addView(navPanel(),LinearLayout.LayoutParams(dp(210),-1))
        val main=column();shell.addView(main,LinearLayout.LayoutParams(0,-1,1f))
        main.addView(header(!wide),LinearLayout.LayoutParams(-1,dp(64)))
        val scroll=ScrollView(this).apply{isFillViewport=true}
        main.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        content=column().apply{setPadding(dp(10),dp(10),dp(10),dp(16))};scroll.addView(content,FrameLayout.LayoutParams(-1,-2))
        filterPanel=column().apply{background=panelBg();setPadding(dp(12),dp(10),dp(12),dp(10))}
        val filterTitle=row();filterTitle.addView(txt("Financial period",14f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
        val reset=button("Reset",false);filterTitle.addView(reset,LinearLayout.LayoutParams(-2,dp(35)));filterPanel.addView(filterTitle);space(filterPanel,8)
        val modes=row();monthButton=button("Monthly",false);yearButton=button("Yearly",false)
        modes.addView(monthButton,LinearLayout.LayoutParams(0,dp(38),1f).apply{rightMargin=dp(6)});modes.addView(yearButton,LinearLayout.LayoutParams(0,dp(38),1f))
        filterPanel.addView(modes)
        val selectors=row()
        year=spinner(yearValues.map{"FY "+it+"-"+(it+1)},chosenYear)
        month=spinner(monthValues.map{java.text.DateFormatSymbols(Locale.US).months[it-1]},chosenMonth)
        selectors.addView(month,LinearLayout.LayoutParams(0,dp(44),1f).apply{rightMargin=dp(6)})
        selectors.addView(year,LinearLayout.LayoutParams(0,dp(44),1f))
        space(filterPanel,8);filterPanel.addView(selectors);content.addView(filterPanel);space(content,12)
        fun mode(){month.visibility=if(monthly)View.VISIBLE else View.GONE;monthButton.background=rounded(if(monthly)accent else goldBg,6);monthButton.setTextColor(if(monthly)white else accent);yearButton.background=rounded(if(!monthly)accent else goldBg,6);yearButton.setTextColor(if(!monthly)white else accent)}
        monthButton.setOnClickListener{if(!monthly){monthly=true;mode();cacheKey="";loadSection()}}
        yearButton.setOnClickListener{if(monthly){monthly=false;mode();cacheKey="";loadSection()}}
        reset.setOnClickListener{monthly=false;chosenYear=0;chosenMonth=monthValues.indexOf(today.get(Calendar.MONTH)+1);year.setSelection(0);month.setSelection(chosenMonth);statusFilter="";mode();cacheKey="";loadSection()}
        val change=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){
            val yy=year.selectedItemPosition.coerceAtLeast(0);val mm=month.selectedItemPosition.coerceAtLeast(0)
            if(yy!=chosenYear||mm!=chosenMonth){chosenYear=yy;chosenMonth=mm;if(ready){cacheKey="";loadSection()}}
        }}
        month.onItemSelectedListener=change;year.onItemSelectedListener=change;mode()
        dashboardNotice=txt("",12f,red).apply{visibility=View.GONE;setPadding(dp(12),dp(8),dp(12),dp(8))}
        content.addView(dashboardNotice)
        grid=column();content.addView(grid);space(content,8)
        val group=groupSections()
        if(group.size>1){
            val tabs=row();group.forEach{section->tabs.addView(button(section.title,section==active).apply{textSize=12f;setOnClickListener{switchSection(section)}},LinearLayout.LayoutParams(0,dp(46),1f).apply{rightMargin=dp(5)})};content.addView(tabs);space(content,10)
        }
        val actions=row();refresh=button("Refresh",false).apply{withIcon("refresh");setOnClickListener{cacheKey="";loadSection()}}
        add=button(when(active.key){"orders"->"Add Order";"gift_cards"->"Add Gift Card";"bank_accounts"->"Add Bank Account";"cash_deposits"->"Add Cash Deposit";"debit_cards"->"Add Debit Card";"credit_cards"->"Add Credit Card";else->"Add Bill Payment"}).apply{withIcon("plus",goldLight);setOnClickListener{openForm(null)}}
        actions.addView(refresh,LinearLayout.LayoutParams(0,dp(42),1f));actions.addView(add,LinearLayout.LayoutParams(-2,dp(42)).apply{leftMargin=dp(8)});content.addView(actions);space(content,8)
        val box=column().apply{background=panelBg();clipToOutline=true};content.addView(box)
        summary=txt("",12f,white,true);box.addView(sectionHeader(sectionTitle(),sectionIcon(),summary),LinearLayout.LayoutParams(-1,-2))
        val controls=row().apply{setPadding(dp(10),dp(8),dp(10),dp(8))}
        search=EditText(this).apply{hint="Search "+active.title.lowercase(Locale.US);textSize=12f;typeface=uiFont();includeFontPadding=false;setSingleLine(true);background=fieldBackground();setPadding(dp(10),0,dp(10),0)}
        val sizes=spinner(listOf("10","25","50"),0)
        controls.addView(search,LinearLayout.LayoutParams(0,dp(42),1f));controls.addView(sizes,LinearLayout.LayoutParams(dp(68),dp(42)).apply{leftMargin=dp(8)})
        box.addView(controls)
        val filters=when(active.key){
            "orders"->listOf("All" to "", "Pending" to "pending","In stock" to "stock","Cash pending" to "cash")
            "gift_cards"->listOf("All" to "", "Available" to "available","Redeemed" to "redeemed")
            "bank_accounts","debit_cards","credit_cards"->listOf("All" to "","Active" to "active","Closed" to "closed")
            else->emptyList()
        }
        if(filters.isNotEmpty()){
            val r=row().apply{setPadding(dp(10),0,dp(10),dp(8))}
            for((title,key) in filters)r.addView(button(title,key=="").apply{textSize=11f;setOnClickListener{statusFilter=key;page=0;for(i in 0 until r.childCount){val b=r.getChildAt(i) as Button;b.setTextColor(if(b===this)white else accent);b.background=rounded(if(b===this)accent else goldBg,6)};display()}},LinearLayout.LayoutParams(0,dp(36),1f).apply{rightMargin=dp(4)})
            box.addView(r)
        }
        progress=ProgressBar(this).apply{visibility=View.GONE;indeterminateTintList=android.content.res.ColorStateList.valueOf(accent)};box.addView(progress,LinearLayout.LayoutParams(dp(30),dp(30)).apply{gravity=Gravity.CENTER})
        table=column();tableScroll=HorizontalScrollView(this).apply{isFillViewport=true;isHorizontalScrollBarEnabled=true;addView(table,FrameLayout.LayoutParams(-2,-2))}
        box.addView(tableScroll)
        val pager=row().apply{setPadding(dp(10),dp(10),dp(10),dp(10))}
        pages=txt("",12f,muted);pager.addView(pages,LinearLayout.LayoutParams(0,-2,1f))
        prev=button("‹",false).apply{setOnClickListener{page--;display()}}
        next=button("›",false).apply{setOnClickListener{page++;display()}}
        pager.addView(prev,LinearLayout.LayoutParams(dp(42),dp(38)));pager.addView(next,LinearLayout.LayoutParams(dp(42),dp(38)).apply{leftMargin=dp(6)});box.addView(pager)
        space(content,12);analyticsBox=column();content.addView(analyticsBox)
        chartsBox=column();content.addView(chartsBox);alertsBox=column();content.addView(alertsBox)
        space(content,14);content.addView(centered("© "+today.get(Calendar.YEAR)+" OSR · Order Management System",11f,muted))
        search.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){page=0;display()};override fun afterTextChanged(e:Editable?){} })
        sizes.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){pageSize=listOf(10,25,50)[pos];page=0;display()}}
        ready=true
        if(cacheKey==periodKey()&&fullDashboard){rows=jsonRows(dashboard.optJSONObject("tables")?.optJSONArray(active.key));loading=false;loadError=false;add.isEnabled=true;renderDashboard();display()}else loadSection()
    }
    private fun fail(e:Exception){
        if(e is SessionExpired){api.clear();showLogin();toast("Session expired. Sign in again.")}
        else toast(e.message?:"Request failed.")
    }
    private fun loadSection(){
        if(!loggedIn||!ready)return
        val generation=++requestGeneration;val section=active;val group=groupKey();val yr=periodYear();val mm=monthValues[chosenMonth.coerceIn(0,11)];val isMonthly=monthly;val key=periodKey()
        loading=true;loadError=false;fullDashboard=false;dashboard=JSONObject();cacheKey="";rows=emptyList();page=0;analyticsPage=0
        grid.removeAllViews();chartsBox.removeAllViews();analyticsBox.removeAllViews();alertsBox.removeAllViews();dashboardNotice.visibility=View.GONE
        display();progress.visibility=View.VISIBLE;add.isEnabled=false
        executor.execute{
            try{
                val data=try{api.dashboard(group,yr,isMonthly,mm)}catch(e:Exception){
                    if(e.message!="Native API not deployed yet.")throw e
                    JSONObject().put("legacy",true).put("tables",JSONObject().put(section.key,JSONArray(api.list(section))))
                }
                runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){
                    dashboard=data;fullDashboard=!data.optBoolean("legacy");if(fullDashboard)cacheKey=key
                    rows=jsonRows(data.optJSONObject("tables")?.optJSONArray(section.key));loading=false;progress.visibility=View.GONE;add.isEnabled=true
                    renderDashboard();display()
                }}
            }catch(e:Exception){runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){loading=false;loadError=true;progress.visibility=View.GONE;display();fail(e)}}}
        }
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
    private fun pendingCash(o:JSONObject):Double=if(delivered(o)&&value(o,"to_supply").trim().let{it.isNotEmpty()&&!it.equals("nil",true)})maxOf(0.0,o.optDouble("sell",0.0)-o.optDouble("cash_received",0.0)) else 0.0
    private fun renderDashboard(){
        grid.removeAllViews();chartsBox.removeAllViews();analyticsBox.removeAllViews();alertsBox.removeAllViews()
        if(!fullDashboard){
            dashboardNotice.text="Dashboard API update required for complete cards, analytics and all columns. Existing records are available."
            dashboardNotice.visibility=View.VISIBLE
            return
        }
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
                val kind=m.optString("kind");val value=if(kind=="money")money(m.optDouble("value",0.0)) else m.optString("value")
                val card=row().apply{background=panelBg(9);minimumHeight=dp(76);setPadding(dp(8),dp(9),dp(8),dp(9))}
                val badge=ImageView(this).apply{
                    setImageDrawable(icon(metricIcon(m),gold,20));scaleType=ImageView.ScaleType.CENTER_INSIDE
                    background=rounded(goldBg,30);setPadding(dp(7),dp(7),dp(7),dp(7));importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                card.addView(badge,LinearLayout.LayoutParams(dp(34),dp(34)).apply{rightMargin=dp(7)})
                val body=column();body.addView(txt(m.optString("label"),12f,muted));space(body,3);body.addView(txt(value,if(value.length>12)14f else 18f,ink,true).apply{maxLines=2})
                card.addView(body,LinearLayout.LayoutParams(0,-2,1f))
                r.addView(card,LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(if(i<pair.lastIndex)8 else 0)})
                val filter=m.optString("filter")
                if(filter.isNotEmpty()){card.isFocusable=true;card.setOnClickListener{statusFilter=if(filter=="all"||statusFilter==filter)"" else filter;page=0;display()}}
            }
            if(centeredFirst)r.addView(Space(this),LinearLayout.LayoutParams(0,1,(columns-1)/2f))
            else if(pair.size<columns)for(j in pair.size until columns)r.addView(View(this),LinearLayout.LayoutParams(0,dp(76),1f).apply{leftMargin=dp(8)})
            grid.addView(r,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        }
        val analytics=jsonRows(dashboard.optJSONObject("tables")?.optJSONArray("cash_analytics"))
        if(groupKey()=="orders")renderCashAnalytics(analytics)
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
    private fun chartCard(data:JSONObject):LinearLayout{
        val box=column().apply{background=panelBg();clipToOutline=true}
        box.addView(sectionHeader(data.optString("title"),"trend"),LinearLayout.LayoutParams(-1,-2))
        val body=column().apply{setPadding(dp(12),dp(10),dp(12),dp(12))};box.addView(body)
        val surface=column();body.addView(surface)
        fun render(d:JSONObject,filter:String=""){
            surface.removeAllViews()
            val labels=d.optJSONArray("labels")?:JSONArray()
            val series=jsonRows(d.optJSONArray("datasets")).filter{filter.isEmpty()||it.optString("label")==filter}
            val chart=DashboardChart(this,labels,series,data.optString("type"),gold,ink,muted)
            surface.addView(chart,LinearLayout.LayoutParams(-1,dp(220)))
            val points=series.sumOf{(it.optJSONArray("data")?:JSONArray()).length()}
            if(points==0)surface.addView(centered("No data for this period",13f,muted))
            // Accessible exact legend values, rather than forcing users to read the graph.
            if(data.optString("type")=="donut"&&series.size==1){
                val values=series[0].optJSONArray("data")?:JSONArray()
                for(i in 0 until labels.length()){
                    val r=row();r.addView(txt("●",12f,DashboardChart.palette[i%DashboardChart.palette.size]),LinearLayout.LayoutParams(dp(20),-2))
                    r.addView(txt(labels.optString(i),12f,muted),LinearLayout.LayoutParams(0,-2,1f));r.addView(txt(money(values.optDouble(i,0.0)),12f,ink,true));surface.addView(r,LinearLayout.LayoutParams(-1,dp(30)))
                }
            }else{
                series.forEachIndexed{i,ds->val a=ds.optJSONArray("data")?:JSONArray();val total=(0 until a.length()).sumOf{a.optDouble(it,0.0)}
                    val line=row();line.addView(txt("●",12f,DashboardChart.palette[i%DashboardChart.palette.size]),LinearLayout.LayoutParams(dp(20),-2));line.addView(txt(ds.optString("label"),12f,muted),LinearLayout.LayoutParams(0,-2,1f));line.addView(txt(money(total),12f,ink,true));surface.addView(line,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
                }
                if(labels.length()>0&&series.isNotEmpty())surface.addView(button("View data",false).apply{setOnClickListener{
                    val values=(0 until labels.length()).map{j->labels.optString(j)+"\n"+series.joinToString("\n"){it.optString("label")+": "+money(it.optJSONArray("data")?.optDouble(j,0.0)?:0.0)}}.toTypedArray()
                    AlertDialog.Builder(this@MainActivity).setTitle(data.optString("title")).setItems(values){_,_->}.setPositiveButton("Close",null).show()
                }})
            }
        }
        if(data.optString("type")=="cashback"){
            val periods=data.optJSONObject("periods")?:JSONObject()
            val choices=listOf("monthly","quarterly","yearly");var selected=0
            val list=spinner(listOf("Monthly","Quarterly","Yearly"),0)
            val cardList=linkedSetOf<String>();choices.forEach{key->jsonRows(periods.optJSONObject(key)?.optJSONArray("datasets")).forEach{cardList.add(it.optString("label"))}}
            val cardOptions=listOf("All cards")+cardList.toList();val card=spinner(cardOptions,0)
            body.addView(list,0,LinearLayout.LayoutParams(-1,dp(42)));body.addView(card,1,LinearLayout.LayoutParams(-1,dp(42)))
            fun refreshChart(){selected=list.selectedItemPosition.coerceIn(0,2);render(periods.optJSONObject(choices[selected])?:JSONObject(),cardOptions.getOrNull(card.selectedItemPosition)?.takeIf{it!="All cards"}?:"")}
            val listener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){refreshChart()}}
            list.onItemSelectedListener=listener;card.onItemSelectedListener=listener;refreshChart()
        }else render(data)
        return box
    }
    private fun renderCashAnalytics(data:List<JSONObject>){
        analyticsBox.removeAllViews()
        val box=column().apply{background=panelBg();clipToOutline=true}
        box.addView(sectionHeader("Stock Out & Cash Analytics","trend"),LinearLayout.LayoutParams(-1,-2))
        val body=column().apply{setPadding(dp(10),dp(8),dp(10),dp(10))};box.addView(body)
        val cols=listOf(Col("to_supply_val","To Supply",138),Col("stock_out_as_date","Stock Out",124),Col("model_names","Models",190),Col("quantity_pcs","Quantity",95),Col("cash_pending","Cash Pending",130,true),Col("cash_received","Cash Received",135,true),Col("receipts","Receipts / Tags",200),Col("order_numbers","Order Numbers",190))
        val grid=column();val scroll=HorizontalScrollView(this).apply{addView(grid,FrameLayout.LayoutParams(-2,-2))}
        val hd=row().apply{setBackgroundColor(Color.rgb(241,245,249))};cols.forEach{c->hd.addView(centered(c.t,12f,muted,true),LinearLayout.LayoutParams(dp(c.w),dp(40)))};grid.addView(hd)
        analyticsPage=analyticsPage.coerceIn(0,maxOf(0,(data.size-1)/10));val start=analyticsPage*10;val end=minOf(start+10,data.size)
        for(r in data.subList(start,end)){
            val line=row();for(c in cols){val text=if(c.num)money(r.optDouble(c.k,0.0)) else value(r,c.k);line.addView(centered(text.ifBlank{"—"},12f,ink).apply{setPadding(dp(5),dp(7),dp(5),dp(7));maxLines=5;setOnClickListener{AlertDialog.Builder(this@MainActivity).setTitle(c.t).setMessage(text).setPositiveButton("Close",null).show()}},LinearLayout.LayoutParams(dp(c.w),dp(76)))}
            grid.addView(line);grid.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
        }
        if(data.isEmpty())grid.addView(txt("No stock out / cash records",13f,muted).apply{setPadding(dp(8),dp(12),0,dp(12))})
        body.addView(scroll);val pager=row();pager.addView(txt(if(data.isEmpty())"0 entries" else "${start+1}–$end of ${data.size}",12f,muted),LinearLayout.LayoutParams(0,-2,1f));pager.addView(button("‹",false).apply{isEnabled=start>0;setOnClickListener{analyticsPage--;renderCashAnalytics(data)}});pager.addView(button("›",false).apply{isEnabled=end<data.size;setOnClickListener{analyticsPage++;renderCashAnalytics(data)}});body.addView(pager)
        analyticsBox.addView(box);space(analyticsBox,12)
    }
    private data class Col(val k:String,val t:String,val w:Int=120,val num:Boolean=false,val sortable:Boolean=false)
    private fun columns():List<Col> = when(active.key){
        "orders"->listOf(Col("platform","Platform"),Col("order_number","Order #",140),Col("model_number","Model",165),Col("imei_number","IMEI",155),Col("purchase","Purchase (₹)",120,true,true),Col("sell","Sell (₹)",120,true,true),Col("profit_loss","Profit/Loss (₹)",130,true,true),Col("tpc","TPC",100),Col("payment_mode","Payment Mode",165),Col("spent","Spent (₹)",120,true,true),Col("order_date","Order Date",125,false,true),Col("order_delivered","Delivery Date",125,false,true),Col("mobile_number","Mobile Number",145),Col("files","Files",115),Col("to_supply","To Supply"),Col("cash_received","Cash Received (₹)",145,true,true),Col("memo","Memo",190),Col("is_delivered","Delivery Status",135))
        "gift_cards"->listOf(Col("brand","Brand"),Col("voucher_number","Voucher Number",150),Col("voucher_pin","PIN",130),Col("expiry_date","Expiry Date",125,false,true),Col("balance","Balance (₹)",120,true,true),Col("remaining_balance","Remaining (₹)",130,true,true),Col("gc_platform","App/Website",145),Col("gc_percent","Discount (%)"),Col("mobile_number","Mobile",130),Col("gc_payment_mode","Bank Account/Card",150),Col("display_spent","Spent (₹)",120,true,true),Col("redeem_status","Redeem Status"))
        "bank_accounts"->listOf(Col("bank_account_name","Bank Name",145),Col("holder_name","Account Holder",160),Col("account_number","Account Number",140),Col("ifsc_code","IFSC Code"),Col("status","Status"),Col("total_deposits","Total Deposits",135,true,true),Col("deposit_count","Deposit Count",125),Col("statement","Statement",135),Col("updated_at","Updated At",140))
        "cash_deposits"->listOf(Col("bank_name","Bank Name",150),Col("holder_name","Holder",155),Col("account_number","Account Number",140),Col("ifsc_code","IFSC Code"),Col("deposit_amount","Amount (₹)",130,true,true),Col("transaction_id","Transaction/Reference Number",200),Col("deposit_date","Deposit Date",135,false,true))
        "debit_cards"->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Card Holder",155),Col("card_type","Type"),Col("card_number","Card Number"),Col("total_spends","Spends",130,true,true),Col("status","Status"),Col("updated_at","Updated At",140))
        "credit_cards"->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Card Holder",155),Col("card_type","Type"),Col("card_limit","Card Limit (₹)",130,true,true),Col("card_number","Card Number"),Col("statement_date","Stmt / Due",170),Col("total_payments","Total Payments",145,true,true),Col("payment_count","Payment Count",125),Col("status","Status"),Col("statement","Statement",135),Col("updated_at","Updated At",140))
        else->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Holder",135),Col("card_number","Card #",115),Col("debit_by","Debit By",190),Col("transaction_id","Reference #",150),Col("app_name","App"),Col("order_id","Order ID",140),Col("payment_amount","Amount (₹)",130,true,true),Col("screenshots","Screenshots",130),Col("payment_date","Date",130,false,true))
    }
    private fun openLinks(arr:JSONArray?){
        val items=jsonRows(arr);if(items.isEmpty())return
        AlertDialog.Builder(this).setTitle("Files").setItems(items.map{it.optString("name","Drive file")}.toTypedArray()){_,i->
            val link=items[i].optString("link");val u=Uri.parse(link)
            if(u.scheme=="https"&&u.host in listOf("drive.google.com","docs.google.com"))runCatching{startActivity(Intent(Intent.ACTION_VIEW,u))}
        }.setNegativeButton("Close",null).show()
    }
    private fun display(){
        if(!ready||!loggedIn)return
        val base=rows.filter{withinPeriod(it)}
        val q=search.text.toString().lowercase(Locale.ROOT)
        val cols=columns().filter{monthly||it.k!="statement"};val sort=cols.firstOrNull{it.k==sortKey}?:cols.firstOrNull{it.k==active.date}
        var filtered=base.filter{(q.isBlank()||it.toString().lowercase(Locale.ROOT).contains(q))&&when(statusFilter){
            "pending"->!delivered(it);"stock"->inStock(it);"cash"->pendingCash(it)>0
            "available"->it.optDouble("remaining_balance",0.0)>0&& !value(it,"redeem_status").equals("Redeemed",true)
            "redeemed"->value(it,"redeem_status").equals("Redeemed",true)||it.optDouble("remaining_balance",0.0)<=0
            "active"->value(it,"status").ifBlank{"Active"}.equals("Active",true);"closed"->value(it,"status").equals("Closed",true);else->true}}
        if(sort!=null){filtered=if(sort.num)filtered.sortedBy{it.optDouble(sort.k,0.0)} else filtered.sortedBy{value(it,sort.k)};if(sortDesc)filtered=filtered.reversed()}
        visibleRows=filtered
        page=page.coerceIn(0,maxOf(0,(filtered.size-1)/pageSize))
        val first=page*pageSize;val last=minOf(first+pageSize,filtered.size)
        val offset=tableScroll.scrollX;table.removeAllViews()
        summary.text=filtered.size.toString()
        val heading=row().apply{setBackgroundColor(Color.rgb(241,245,249))}
        for(c in cols){heading.addView(centered(c.t+if(c.sortable)if(sort?.k==c.k)if(sortDesc)" ▼" else " ▲" else " ↕" else "",12f,muted,true).apply{setPadding(dp(4),0,dp(4),0);if(c.sortable){isFocusable=true;setOnClickListener{sortDesc=if(sortKey==c.k)!sortDesc else true;sortKey=c.k;page=0;display()}}},LinearLayout.LayoutParams(dp(c.w),dp(40)))}
        heading.addView(centered("Actions",12f,muted,true),LinearLayout.LayoutParams(dp(94),dp(40)));table.addView(heading)
        for((index,obj) in filtered.subList(first,last).withIndex()){
            val tr=row().apply{setBackgroundColor(if(index%2==0)white else Color.rgb(248,250,252))}
            for(c in cols){
                val fileCol=c.k in listOf("files","screenshots","statement");val arr=if(fileCol)obj.optJSONArray(c.k) else null
                var v=if(fileCol)if(arr!=null&&arr.length()>0)arr.length().toString()+" file(s)" else "—" else value(obj,c.k)
                if(c.k=="is_delivered")v=if(delivered(obj))"Delivered" else "Pending"
                if(!fullDashboard&&c.k=="card_number"&&v.isNotBlank())v="•••• "+v.takeLast(4)
                if(c.num&&v.isNotBlank())v=money(obj.optDouble(c.k,0.0))
                if(c.k=="profit_loss"&&obj.optDouble("sell",0.0)<=0)v="—"
                val color=when{fileCol->accent;c.k=="profit_loss"&&obj.optDouble(c.k,0.0)<0->red;c.k=="profit_loss"->green;c.k=="is_delivered"->if(delivered(obj))green else amber;c.k=="status"||c.k=="redeem_status"->if(v.equals("Active",true)||v.equals("Available",true))green else muted;else->ink}
                val cell=centered(v.ifBlank{"—"},13f,color).apply{setPadding(dp(7),dp(4),dp(7),dp(4));maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END}
                if(fileCol&&arr!=null&&arr.length()>0){cell.isFocusable=true;cell.setOnClickListener{openLinks(arr)}}
                else if(c.k in listOf("memo","imei_number","model_number"))cell.setOnClickListener{AlertDialog.Builder(this).setTitle(c.t).setMessage(v).setPositiveButton("Close",null).show()}
                tr.addView(cell,LinearLayout.LayoutParams(dp(c.w),dp(54)))
            }
            tr.addView(button("Edit",false).apply{withIcon("edit",gold,14);setOnClickListener{openForm(value(obj,active.id))}},LinearLayout.LayoutParams(dp(94),dp(42)))
            table.addView(tr);table.addView(View(this).apply{setBackgroundColor(border)},LinearLayout.LayoutParams(-1,dp(1)))
        }
        if(filtered.isEmpty())table.addView(txt(if(loading)"Loading records…" else if(loadError)"Unable to load records. Tap Refresh." else "No matching records",14f,muted).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(12),0,0,0)},LinearLayout.LayoutParams(dp(300),dp(60)))
        tableScroll.post{tableScroll.scrollTo(offset,0)}
        pages.text=if(loading)"Loading…" else if(loadError)"Unavailable" else if(filtered.isEmpty())"0 entries" else "${first+1}–$last of ${filtered.size}"
        prev.isEnabled=page>0&&!loading;next.isEnabled=last<filtered.size&&!loading
    }
    private fun openForm(key:String?){
        if(!loggedIn)return
        val section=active;val gen=requestGeneration
        progress.visibility=View.VISIBLE;add.isEnabled=false
        executor.execute{
            try{
                val detail=if(key==null)JSONObject() else api.detail(section,key)
                val banks=if(section.key=="cash_deposits")api.list(sections.first{it.key=="bank_accounts"}) else emptyList()
                val cards=if(section.key=="bill_payments")api.list(sections.first{it.key=="credit_cards"}) else emptyList()
                runOnUiThread{if(!isDestroyed&&loggedIn&&gen==requestGeneration){progress.visibility=View.GONE;add.isEnabled=true;form(section,key,detail,banks,cards)}}
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&loggedIn&&gen==requestGeneration){progress.visibility=View.GONE;add.isEnabled=true;fail(e)}}}
        }
    }
    private fun form(section:Section,key:String?,record:JSONObject,banks:List<JSONObject>,cards:List<JSONObject>){
        val box=column().apply{setPadding(dp(18),dp(10),dp(18),dp(18))}
        val readers=linkedMapOf<String,()->String>()
        val files=mutableMapOf<String,List<Uri>>()
        for(field in section.fields.split(" ")){
            box.addView(txt(label(field),13f,muted,true).apply{setPadding(0,dp(10),0,0)})
            val v=value(record,field)
            if(field=="highlight_match"||field=="is_delivered"){
                val sw=Switch(this).apply{text=if(field=="is_delivered")"Delivered" else "Highlight matching gift cards";isChecked=v=="1"||v=="1.0"||v.equals("true",true)}
                box.addView(sw);readers[field]={if(sw.isChecked)"1" else if(field=="highlight_match")"" else "0"};continue
            }
            if(field=="bank_id"||field=="card_id"){
                val options=if(field=="bank_id")banks else cards
                val spinner=Spinner(this)
                spinner.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item, listOf("Select…")+options.map{value(it,if(field=="bank_id")"bank_account_name" else "bank_name")+" · "+value(it,"holder_name")+(if(field=="card_id")" · "+value(it,"card_number") else "")})
                val idx=options.indexOfFirst{value(it,"id")==v}
                if(idx>=0)spinner.setSelection(idx+1)
                box.addView(spinner,LinearLayout.LayoutParams(-1,dp(46)))
                readers[field]={options.getOrNull(spinner.selectedItemPosition-1)?.let{value(it,"id")}?:""};continue
            }
            val edit=EditText(this).apply{
                background=fieldBackground();setPadding(dp(11),dp(9),dp(11),dp(9));minHeight=dp(46);textSize=14f;typeface=uiFont();isSingleLine=field!="memo";inputType=InputType.TYPE_CLASS_TEXT
                if(field in setOf("purchase","sell","spent","cash_received","deposit_amount","payment_amount","balance","remaining_balance","card_limit"))inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                if(field=="card_number"){inputType=InputType.TYPE_CLASS_NUMBER;filters=arrayOf(android.text.InputFilter.LengthFilter(4));hint="Last 4 digits only"}
                if(field=="voucher_pin")inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                if(field.endsWith("_date")&&field!="statement_date"){hint="YYYY-MM-DD";inputType=InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE}
                setText(if(v.isNotBlank())v else if(key==null&&field in setOf("order_date","deposit_date","payment_date"))dateToday() else if(field=="status"||field=="card_status")"Active" else "")
            }
            box.addView(edit,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4);bottomMargin=dp(4)});readers[field]={edit.text.toString()}
        }
        if(section.key=="orders"||section.key=="bill_payments"){
            val fileNames=if(section.key=="orders")listOf("screenshots","pdfs") else listOf("payment_screenshots")
            for(name in fileNames){
                val selected=txt("No new files",12f,muted);box.addView(selected)
                box.addView(button("Attach "+label(name),false).apply{setOnClickListener{
                    pendingFileField=name;pendingFiles=files;pendingFileLabel=selected
                    val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type=if(name=="pdfs")"application/pdf" else "image/*";putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)}
                    startActivityForResult(intent,721)
                }})
            }
            for(name in listOf("screenshots","pdfs")){
                val ar=record.optJSONArray(name)?:continue
                for(i in 0 until ar.length()){
                    val attach=ar.optJSONObject(i)?:continue
                    val link=attach.optString("link")
                    if(link.startsWith("https://drive.google.com/")){
                        box.addView(button("Open "+label(name)+" "+(i+1),false).apply{setOnClickListener{runCatching{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(link)))}.onFailure{toast("No browser available.")}}})
                    }
                }
            }
        }
        val scroll=ScrollView(this).apply{addView(box)}
        val dialog=AlertDialog.Builder(this).setCustomTitle(txt((if(key==null)"Add " else "Edit ")+section.title,18f,ink,true).apply{setBackgroundColor(white);setPadding(dp(18),dp(14),dp(18),dp(14))}).setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Save",null).apply{
            if(key!=null)setNeutralButton("Delete",null)
        }.create()
        dialog.setOnDismissListener{pendingFileField=null;pendingFiles=null;pendingFileLabel=null}
        dialog.setOnShowListener{
            val save=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setTextColor(navy);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(muted);dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(red)
            save.setOnClickListener{
                val payload=readers.mapValues{it.value()}.filterValues{it.isNotEmpty()}.toMutableMap()
                if(section.key=="orders"&&!payload.containsKey("is_delivered"))payload["is_delivered"]="0"
                save.isEnabled=false
                executor.execute{
                    try{val message=api.mutate(section,if(key==null)"add" else "update",key,payload,files.toMap());runOnUiThread{if(!isDestroyed){dialog.dismiss();toast(message);loadSection()}}}
                    catch(e:Exception){runOnUiThread{if(!isDestroyed){save.isEnabled=true;if(e is SessionExpired)dialog.dismiss();fail(e)}}}
                }
            }
            if(key!=null)dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener{
                AlertDialog.Builder(this).setTitle("Delete this record?")
                    .setMessage(if(section.key in listOf("bank_accounts","credit_cards","orders"))"This can also remove related payments, deposits or uploaded files. This cannot be undone in the app." else "This permanently deletes the selected record.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                        save.isEnabled=false
                        executor.execute{try{api.mutate(section,"delete",key,emptyMap(),emptyMap());runOnUiThread{if(!isDestroyed){dialog.dismiss();toast("Deleted");loadSection()}}}catch(e:Exception){runOnUiThread{if(!isDestroyed){save.isEnabled=true;fail(e)}}}}
                    }.show()
            }
        }
        dialog.show()
    }
    @Deprecated("Legacy file picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==721&&resultCode==RESULT_OK&&data!=null){
            val uris=mutableListOf<Uri>()
            data.clipData?.let{for(i in 0 until it.itemCount)uris.add(it.getItemAt(i).uri)}?:data.data?.let{uris.add(it)}
            pendingFileField?.let{pendingFiles?.set(it,uris)}
            pendingFileLabel?.text=uris.size.toString()+" file(s) selected"
        }
    }
    override fun onDestroy(){loggedIn=false;requestGeneration++;executor.shutdownNow();super.onDestroy()}
}
