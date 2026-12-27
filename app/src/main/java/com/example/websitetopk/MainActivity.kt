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
    private val navy=Color.rgb(184,134,11);private val ink=Color.rgb(44,62,80)
    private val blue=Color.rgb(218,165,32);private val muted=Color.rgb(108,117,125)
    private val white=Color.WHITE;private val bg=Color.rgb(248,249,250)
    private val green=Color.rgb(40,167,69);private val amber=Color.rgb(255,193,7)
    private val teal=Color.rgb(23,162,184);private val red=Color.rgb(231,76,60)
    private lateinit var content:LinearLayout
    private lateinit var grid:LinearLayout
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
    private fun txt(value:String,size:Float=14f,color:Int=ink,bold:Boolean=false)=TextView(this).apply{text=value;textSize=size;setTextColor(color);if(bold)setTypeface(null,Typeface.BOLD)}
    private fun button(value:String,primary:Boolean=true)=Button(this).apply{
        text=value;isAllCaps=false;textSize=13f;setTextColor(if(primary)white else navy)
        background=rounded(if(primary)blue else Color.rgb(255,248,226),6);minHeight=dp(40);minimumHeight=0;minWidth=0;minimumWidth=0
        setPadding(dp(10),0,dp(10),0)
    }
    private fun gradient(r:Int=0)=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(navy,blue)).apply{cornerRadius=dp(r).toFloat()}
    private fun fieldBackground()=GradientDrawable().apply{setColor(white);cornerRadius=dp(8).toFloat();setStroke(dp(1),Color.rgb(218,220,224))}
    private fun centered(value:String,size:Float,color:Int,bold:Boolean=false)=txt(value,size,color,bold).apply{gravity=Gravity.CENTER}
    private fun space(parent:LinearLayout,h:Int){parent.addView(View(this),LinearLayout.LayoutParams(-1,dp(h)))}
    private fun groupTitle(s:Section=active)=when(s.key){
        "orders"->"Orders Management";"gift_cards"->"Gift Card Management"
        "bank_accounts","cash_deposits","debit_cards"->"Bank & Cash Deposits"
        else->"Credit Card & Bill Payments"
    }
    private fun groupSections()=sections.filter{groupTitle(it)==groupTitle()}
    private fun header(menu:Boolean):LinearLayout {
        val top=row().apply{setPadding(dp(14),0,dp(14),0);setBackgroundColor(blue);elevation=dp(4).toFloat()}
        top.addView(centered("▦",26f,white,true).apply{background=rounded(0x33ffffff,12)},LinearLayout.LayoutParams(dp(46),dp(46)))
        val middle=column().apply{gravity=Gravity.CENTER}
        middle.addView(centered("Order Management System",18f,white,true))
        middle.addView(centered("Version 8.7 - Enhanced Edition",11f,white))
        top.addView(middle,LinearLayout.LayoutParams(0,-1,1f))
        val b=centered(if(menu)"☰" else "",26f,white,true).apply{background=rounded(if(menu)0x33ffffff else Color.TRANSPARENT,12);contentDescription="Menu";if(menu)setOnClickListener{toggleDrawer()}}
        top.addView(b,LinearLayout.LayoutParams(dp(46),dp(46)))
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
        includeFontPadding=false;typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
    }
    private data class LoginField(val box:FrameLayout,val input:EditText,val feedback:TextView,val refresh:(Boolean)->Unit)
    private fun loginInput(h:String,iconName:String,type:Int):LoginField {
        val subtle=Color.rgb(98,108,113);val fill=Color.rgb(255,255,253);val dark=Color.rgb(19,52,59)
        val container=FrameLayout(this)
        val input=EditText(this).apply{
            inputType=type;setSingleLine(true);textSize=13f;setTextColor(dark);setHintTextColor(Color.TRANSPARENT)
            hint=h;setPadding(dp(11),dp(15),dp(11),0)
            setBackgroundColor(Color.TRANSPARENT);includeFontPadding=false
            isSaveEnabled=false
            if(android.os.Build.VERSION.SDK_INT>=26)importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        container.addView(input,FrameLayout.LayoutParams(-1,-1))
        val labelRow=row().apply{gravity=Gravity.CENTER_VERTICAL;isClickable=false;isFocusable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS}
        val symbol=loginIcon(iconName,subtle);labelRow.addView(symbol,LinearLayout.LayoutParams(dp(13),dp(13)).apply{rightMargin=dp(7)})
        val label=txt(h,13f,subtle).apply{includeFontPadding=false}
        labelRow.addView(label)
        container.addView(labelRow,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START).apply{leftMargin=dp(11)})
        val feedback=txt("",11f,red).apply{setPadding(dp(2),dp(3),0,0);visibility=View.GONE}
        var invalid=false
        fun update(showError:Boolean){
            invalid=showError
            val raised=input.hasFocus()||input.text.isNotEmpty()
            val lp=labelRow.layoutParams as FrameLayout.LayoutParams
            lp.topMargin=dp(if(raised)7 else 17);labelRow.layoutParams=lp
            label.textSize=if(raised)10f else 13f
            symbol.layoutParams=LinearLayout.LayoutParams(dp(if(raised)10 else 13),dp(if(raised)10 else 13)).apply{rightMargin=dp(7)}
            container.background=GradientDrawable().apply{setColor(fill);cornerRadius=dp(6).toFloat();setStroke(dp(if(input.hasFocus()||invalid)2 else 1),if(invalid)red else if(input.hasFocus())blue else Color.rgb(220,216,210))}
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
        loggedIn=false;ready=false;requestGeneration++;rows=emptyList();visibleRows=emptyList();drawer=null
        setRoot();root.isFocusableInTouchMode=true;root.requestFocus()
        val compact=resources.configuration.screenWidthDp<=576
        val rem=13f
        val scroll=ScrollView(this).apply{isFillViewport=true;isVerticalScrollBarEnabled=false}
        root.addView(scroll,LinearLayout.LayoutParams(-1,-1))
        val pageColumn=column().apply{setBackgroundColor(Color.rgb(252,252,249))}
        scroll.addView(pageColumn,FrameLayout.LayoutParams(-1,-2))
        val top=row().apply{setPadding(dp(20),0,dp(20),0);setBackgroundColor(blue);elevation=dp(4).toFloat()}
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
        val wrap=column().apply{gravity=Gravity.CENTER;setPadding(dp(20),dp(20),dp(20),dp(20));background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(Color.rgb(248,249,250),Color.rgb(233,236,239)))}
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
    private fun toggleDrawer(){
        if(drawer!=null){closeDrawer();return}
        val frame=root.parent as? ViewGroup ?: return
        val overlay=FrameLayout(this).apply{setBackgroundColor(0x66000000);setOnClickListener{closeDrawer()}}
        val menu=column().apply{setBackgroundColor(white);setPadding(dp(16),dp(20),dp(16),dp(20));isClickable=true}
        val sc=ScrollView(this).apply{addView(menu)}
        overlay.addView(sc,FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels,dp(320)),-1,Gravity.END))
        menu.addView(txt("◉  Account",19f,ink,true));menu.addView(txt(userEmail,12f,muted));space(menu,22)
        val destinations=listOf(sections[0],sections[1],sections[2],sections[5])
        destinations.forEachIndexed{i,sec->
            menu.addView(button(listOf("▤  ","✦  ","▥  ","▣  ")[i]+groupTitle(sec),groupTitle(sec)==groupTitle()).apply{gravity=Gravity.CENTER_VERTICAL;setOnClickListener{closeDrawer();switchSection(sec)}},LinearLayout.LayoutParams(-1,dp(52)).apply{bottomMargin=dp(8)})
        }
        space(menu,20);menu.addView(button("↪  Logout",false).apply{setOnClickListener{closeDrawer();loggedIn=false;requestGeneration++;executor.execute{runCatching{api.logout()};runOnUiThread{if(!isDestroyed)showLogin()}}}},LinearLayout.LayoutParams(-1,dp(46)))
        frame.addView(overlay,ViewGroup.LayoutParams(-1,-1));drawer=overlay
    }
    private fun closeDrawer(){drawer?.let{(it.parent as? ViewGroup)?.removeView(it)};drawer=null}
    override fun onBackPressed(){if(drawer!=null)closeDrawer() else super.onBackPressed()}
    private fun switchSection(s:Section){active=s;page=0;statusFilter="";sortKey=s.date;sortDesc=true;showHome()}
    private fun spinner(values:List<String>,selected:Int):Spinner=Spinner(this).apply{
        adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,values)
        background=fieldBackground();setSelection(selected.coerceIn(0,values.lastIndex));setPadding(dp(8),0,dp(8),0)
    }
    private fun showHome(){
        ready=false;closeDrawer();setRoot()
        root.addView(header(true),LinearLayout.LayoutParams(-1,dp(72)))
        val scroll=ScrollView(this).apply{isFillViewport=true}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        content=column().apply{setPadding(dp(12),dp(12),dp(12),dp(18))};scroll.addView(content,FrameLayout.LayoutParams(-1,-2))
        content.addView(txt("⌂ Home  /  "+groupTitle(),13f,navy).apply{background=rounded(white,8);setPadding(dp(12),dp(9),dp(12),dp(9))})
        space(content,10)
        filterPanel=column().apply{background=gradient(8);setPadding(dp(12),dp(10),dp(12),dp(10))}
        filterPanel.addView(txt("Filter By:",12f,white,true));space(filterPanel,5)
        val modes=row();monthButton=button("Monthly",false);yearButton=button("Yearly",false)
        modes.addView(monthButton,LinearLayout.LayoutParams(0,dp(38),1f).apply{rightMargin=dp(6)});modes.addView(yearButton,LinearLayout.LayoutParams(0,dp(38),1f))
        filterPanel.addView(modes)
        val selectors=row();val yearLabels=listOf("All financial years")+yearValues.map{"FY "+it+"-"+(it+1)}
        year=spinner(yearLabels,chosenYear)
        month=spinner(monthValues.map{java.text.DateFormatSymbols(Locale.US).months[it-1]},chosenMonth)
        selectors.addView(month,LinearLayout.LayoutParams(0,dp(44),1f).apply{rightMargin=dp(6)})
        selectors.addView(year,LinearLayout.LayoutParams(0,dp(44),1f))
        val reset=button("Reset",false);selectors.addView(reset,LinearLayout.LayoutParams(-2,dp(44)).apply{leftMargin=dp(6)})
        space(filterPanel,8);filterPanel.addView(selectors);content.addView(filterPanel);space(content,12)
        fun mode(){month.visibility=if(monthly)View.VISIBLE else View.GONE;monthButton.background=rounded(if(monthly)white else navy,5);monthButton.setTextColor(if(monthly)navy else white);yearButton.background=rounded(if(!monthly)white else navy,5);yearButton.setTextColor(if(!monthly)navy else white);page=0;display()}
        monthButton.setOnClickListener{monthly=true;if(chosenYear==0){chosenYear=1;year.setSelection(1)};mode()}
        yearButton.setOnClickListener{monthly=false;mode()}
        reset.setOnClickListener{monthly=false;chosenYear=0;year.setSelection(0);statusFilter="";mode()}
        val change=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){chosenYear=year.selectedItemPosition.coerceAtLeast(0);chosenMonth=month.selectedItemPosition.coerceAtLeast(0);page=0;display()}}
        month.onItemSelectedListener=change;year.onItemSelectedListener=change;mode()
        val group=groupSections()
        if(group.size>1){val tabs=row();group.forEach{section->tabs.addView(button(section.title,section==active).apply{textSize=11f;setOnClickListener{switchSection(section)}},LinearLayout.LayoutParams(0,dp(48),1f).apply{rightMargin=dp(4)})};content.addView(tabs);space(content,10)}
        grid=column();content.addView(grid);space(content,10)
        val actions=row();refresh=button("↻ Refresh",false).apply{setOnClickListener{loadSection()}}
        add=button("+ "+when(active.key){"orders"->"ADD NEW ORDER";"gift_cards"->"ADD GIFT CARD";"bank_accounts"->"Add Bank Account";"cash_deposits"->"Add Cash Deposit";"debit_cards"->"Add Debit Card";"credit_cards"->"Add Credit Card";else->"Add Bill Payment"}).apply{setOnClickListener{openForm(null)}}
        actions.addView(refresh,LinearLayout.LayoutParams(0,dp(44),1f));actions.addView(add,LinearLayout.LayoutParams(-2,dp(44)).apply{leftMargin=dp(8)});content.addView(actions);space(content,8)
        val box=column().apply{background=rounded(white,14);clipToOutline=true;elevation=dp(3).toFloat()};content.addView(box)
        summary=txt(if(active.key in listOf("orders","gift_cards"))groupTitle() else active.title,18f,white,true).apply{setBackgroundColor(blue);setPadding(dp(14),dp(13),dp(14),dp(13))};box.addView(summary)
        val controls=row().apply{setPadding(dp(8),dp(8),dp(8),dp(8))}
        search=EditText(this).apply{hint="Search:";textSize=13f;setSingleLine(true);background=fieldBackground();setPadding(dp(10),0,dp(10),0)}
        val sizes=spinner(listOf("10","25","50"),0)
        controls.addView(sizes,LinearLayout.LayoutParams(dp(72),dp(42)));controls.addView(search,LinearLayout.LayoutParams(0,dp(42),1f).apply{leftMargin=dp(8)})
        box.addView(controls)
        progress=ProgressBar(this).apply{visibility=View.GONE;indeterminateTintList=android.content.res.ColorStateList.valueOf(blue)};box.addView(progress,LinearLayout.LayoutParams(dp(30),dp(30)).apply{gravity=Gravity.CENTER})
        table=column();tableScroll=HorizontalScrollView(this).apply{isFillViewport=true;isHorizontalScrollBarEnabled=true;addView(table,FrameLayout.LayoutParams(-2,-2))}
        box.addView(tableScroll)
        val pager=row().apply{setPadding(dp(8),dp(9),dp(8),dp(9))}
        pages=txt("",12f,muted);pager.addView(pages,LinearLayout.LayoutParams(0,-2,1f))
        prev=button("❮",false).apply{setOnClickListener{page--;display()}}
        next=button("❯",false).apply{setOnClickListener{page++;display()}}
        pager.addView(prev,LinearLayout.LayoutParams(dp(45),dp(40)));pager.addView(next,LinearLayout.LayoutParams(dp(45),dp(40)).apply{leftMargin=dp(4)});box.addView(pager)
        space(content,14);content.addView(centered("© "+today.get(Calendar.YEAR)+" Order Management System v8.7 - Enhanced Edition",11f,muted))
        search.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){page=0;display()};override fun afterTextChanged(e:Editable?){} })
        sizes.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){pageSize=listOf(10,25,50)[pos];page=0;display()}}
        ready=true;loadSection()
    }
    private fun fail(e:Exception){
        if(e is SessionExpired){api.clear();showLogin();toast("Session expired. Sign in again.")}
        else toast(e.message?:"Request failed.")
    }
    private fun loadSection(){
        if(!loggedIn)return
        val generation=++requestGeneration;val section=active
        loading=true;loadError=false;rows=emptyList();page=0;display();progress.visibility=View.VISIBLE;add.isEnabled=false
        executor.execute{
            try{val data=api.list(section);runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){rows=data;loading=false;progress.visibility=View.GONE;add.isEnabled=true;display()}}}
            catch(e:Exception){runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){loading=false;loadError=true;progress.visibility=View.GONE;display();fail(e)}}}
        }
    }
    private fun withinPeriod(obj:JSONObject):Boolean {
        if(active.date.isEmpty()||(!monthly&&chosenYear==0))return true
        val date=value(obj,active.date)
        if(date.length<10)return false
        val y=yearValues.getOrNull(chosenYear-1)?:fiscalStart
        if(monthly){val m=monthValues[chosenMonth.coerceIn(0,11)];return date.startsWith(String.format(Locale.US,"%04d-%02d",if(m<4)y+1 else y,m))}
        return date>="${y}-04-01"&&date<"${y+1}-04-01"
    }
    private fun delivered(o:JSONObject)=value(o,"is_delivered") in setOf("1","1.0","true","True")
    private fun inStock(o:JSONObject)=delivered(o)&&o.optDouble("sell",0.0)==0.0&&o.optDouble("cash_received",0.0)==0.0
    private fun pendingCash(o:JSONObject):Double=if(delivered(o)&&value(o,"to_supply").trim().let{it.isNotEmpty()&&!it.equals("nil",true)})maxOf(0.0,o.optDouble("sell",0.0)-o.optDouble("cash_received",0.0)) else 0.0
    private data class Metric(val title:String,val value:String,val color:Int,val filter:String="")
    private fun stats(data:List<JSONObject>){
        grid.removeAllViews()
        if(loading||loadError)return
        fun sum(k:String)=data.sumOf{it.optDouble(k,0.0)}
        val metrics=when(active.key){
            "orders"->listOf(Metric((if(monthly)"Monthly" else "Yearly")+" Profit",money(data.filter{it.optDouble("sell",0.0)>0}.sumOf{it.optDouble("profit_loss",0.0)}),green),
                Metric("Total Orders",data.size.toString(),blue,"all"),Metric("Pending Orders",data.count{!delivered(it)}.toString(),amber,"pending"),
                Metric("In Stock",data.count{inStock(it)}.toString(),teal,"stock"),Metric("Cash Pending",money(data.sumOf{pendingCash(it)}),red,"cash"))
            "gift_cards"->{val future=Calendar.getInstance().apply{add(Calendar.DAY_OF_YEAR,7)};val end=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(future.time);listOf(
                Metric("Total / Redeemed","${data.size} / ${data.count{it.optDouble("remaining_balance",0.0)<=0}}",blue),
                Metric("Total Balance",money(sum("balance")),green),Metric("Remaining Balance",money(sum("remaining_balance")),blue),
                Metric("To Expire in 7 Days",data.count{value(it,"expiry_date") in dateToday()..end&&it.optDouble("remaining_balance",0.0)>0}.toString(),Color.rgb(253,126,20)))}
            "cash_deposits"->listOf(Metric("Total Deposits",data.size.toString(),blue),Metric("Total Amount",money(sum("deposit_amount")),blue),Metric("Average Deposit",money(if(data.isEmpty())0.0 else sum("deposit_amount")/data.size),blue))
            "credit_cards"->listOf(Metric("Total Cards",data.size.toString(),blue),Metric("Total Card Limit",money(sum("card_limit")),green))
            "bill_payments"->listOf(Metric("Total Payments",money(sum("payment_amount")),blue),Metric("Payments",data.size.toString(),green))
            else->listOf(Metric(active.title,data.size.toString(),blue),Metric("Active",data.count{value(it,"status").equals("active",true)}.toString(),green))
        }
        fun card(m:Metric):View{
            val wrap=row().apply{background=rounded(white,8);clipToOutline=true;elevation=dp(2).toFloat()}
            wrap.addView(View(this).apply{setBackgroundColor(m.color)},LinearLayout.LayoutParams(dp(4),-1))
            val body=column().apply{gravity=Gravity.CENTER;setPadding(dp(4),dp(8),dp(4),dp(8))}
            body.addView(centered(m.value,20f,m.color,true));body.addView(centered(m.title.uppercase(Locale.US),11f,muted,true))
            wrap.addView(body,LinearLayout.LayoutParams(0,-1,1f))
            if(m.filter.isNotEmpty()){wrap.contentDescription=m.title+", "+m.value;wrap.isFocusable=true;wrap.setOnClickListener{statusFilter=if(m.filter=="all"||statusFilter==m.filter)"" else m.filter;page=0;display()}}
            return wrap
        }
        var start=0
        if(metrics.size==5){grid.addView(card(metrics[0]),LinearLayout.LayoutParams(-1,dp(78)).apply{bottomMargin=dp(8)});start=1}
        for(pair in metrics.drop(start).chunked(2)){
            val r=row();pair.forEachIndexed{i,m->r.addView(card(m),LinearLayout.LayoutParams(0,dp(76),1f).apply{if(i==0&&pair.size>1)rightMargin=dp(8)})};grid.addView(r,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        }
    }
    private data class Col(val k:String,val t:String,val w:Int=120,val num:Boolean=false,val sortable:Boolean=false)
    private fun columns():List<Col> = when(active.key){
        "orders"->listOf(Col("platform","Platform"),Col("order_number","Order #",140),Col("model_number","Model",165),Col("purchase","Purchase (₹)",120,true,true),Col("sell","Sell (₹)",120,true,true),Col("profit_loss","Profit/Loss (₹)",130,true,true),Col("payment_mode","Payment Mode",165),Col("order_date","Order Date",125,false,true),Col("order_delivered","Delivery Date",125,false,true),Col("to_supply","To Supply"),Col("cash_received","Cash Received (₹)",145,true,true),Col("is_delivered","Delivery Status",135))
        "gift_cards"->listOf(Col("brand","Brand"),Col("expiry_date","Expiry Date",125,false,true),Col("balance","Balance (₹)",120,true,true),Col("remaining_balance","Remaining (₹)",130,true,true),Col("gc_platform","App/Website",145),Col("gc_percent","Discount (%)"),Col("spent","Spent (₹)",120,true,true),Col("redeem_status","Redeem Status"))
        "bank_accounts"->listOf(Col("bank_account_name","Bank Name",145),Col("holder_name","Account Holder",160),Col("ifsc_code","IFSC Code"),Col("status","Status"))
        "cash_deposits"->listOf(Col("bank_name","Bank Name",150),Col("deposit_amount","Amount (₹)",130,true,true),Col("transaction_id","Transaction/Reference Number",200),Col("deposit_date","Deposit Date",135,false,true))
        "debit_cards"->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Card Holder",155),Col("card_type","Type"),Col("card_number","Card Number"),Col("status","Status"))
        "credit_cards"->listOf(Col("bank_name","Bank Name",145),Col("holder_name","Card Holder",155),Col("card_type","Type"),Col("card_limit","Card Limit (₹)",130,true,true),Col("card_number","Card Number"),Col("statement_date","Stmt Date"),Col("status","Status"))
        else->listOf(Col("bank_name","Bank Name",145),Col("debit_by","Debit By"),Col("transaction_id","Reference #",150),Col("app_name","App"),Col("order_id","Order ID",140),Col("payment_amount","Amount (₹)",130,true,true),Col("payment_date","Date",130,false,true))
    }
    private fun display(){
        if(!ready||!loggedIn)return
        val base=rows.filter{withinPeriod(it)}
        stats(base)
        val q=search.text.toString().lowercase(Locale.ROOT)
        val cols=columns();val sort=cols.firstOrNull{it.k==sortKey}?:cols.firstOrNull{it.k==active.date}
        var filtered=base.filter{(q.isBlank()||it.toString().lowercase(Locale.ROOT).contains(q))&&when(statusFilter){"pending"->!delivered(it);"stock"->inStock(it);"cash"->pendingCash(it)>0;else->true}}
        if(sort!=null){filtered=if(sort.num)filtered.sortedBy{it.optDouble(sort.k,0.0)} else filtered.sortedBy{value(it,sort.k)};if(sortDesc)filtered=filtered.reversed()}
        visibleRows=filtered
        page=page.coerceIn(0,maxOf(0,(filtered.size-1)/pageSize))
        val first=page*pageSize;val last=minOf(first+pageSize,filtered.size)
        val offset=tableScroll.scrollX;table.removeAllViews()
        val header=row().apply{setBackgroundColor(blue)}
        for(c in cols){header.addView(centered(c.t+if(c.sortable)if(sort?.k==c.k)if(sortDesc)" ▼" else " ▲" else " ↕" else "",12f,white,true).apply{setPadding(dp(4),0,dp(4),0);if(c.sortable){isFocusable=true;setOnClickListener{sortDesc=if(sortKey==c.k)!sortDesc else true;sortKey=c.k;page=0;display()}}},LinearLayout.LayoutParams(dp(c.w),dp(46)))}
        header.addView(centered("Actions",12f,white,true),LinearLayout.LayoutParams(dp(105),dp(46)));table.addView(header)
        for((index,obj) in filtered.subList(first,last).withIndex()){
            val tr=row().apply{setBackgroundColor(if(index%2==0)white else Color.rgb(245,245,245))}
            for(c in cols){
                var v=value(obj,c.k);if(c.k=="is_delivered")v=if(delivered(obj))"Delivered" else "Pending";if(c.k=="card_number"&&v.isNotBlank())v="•••• "+v.takeLast(4)
                if(c.num&&v.isNotBlank())v=money(obj.optDouble(c.k,0.0))
                val color=when{c.k=="profit_loss"&&obj.optDouble(c.k,0.0)<0->red;c.k=="profit_loss"->green;c.k=="is_delivered"->if(delivered(obj))green else navy;else->ink}
                tr.addView(centered(v.ifBlank{"—"},13f,color).apply{setPadding(dp(5),dp(7),dp(5),dp(7));maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(dp(c.w),dp(52)))
            }
            tr.addView(button("Edit",false).apply{setOnClickListener{openForm(value(obj,active.id))}},LinearLayout.LayoutParams(dp(105),dp(44)))
            tr.setOnClickListener{openForm(value(obj,active.id))};table.addView(tr)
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
                background=fieldBackground();setPadding(dp(11),dp(9),dp(11),dp(9));minHeight=dp(46);textSize=15f;isSingleLine=field!="memo";inputType=InputType.TYPE_CLASS_TEXT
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
        val dialog=AlertDialog.Builder(this).setCustomTitle(txt((if(key==null)"Add " else "Edit ")+section.title,18f,white,true).apply{setBackgroundColor(blue);setPadding(dp(18),dp(14),dp(18),dp(14))}).setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Save",null).apply{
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
