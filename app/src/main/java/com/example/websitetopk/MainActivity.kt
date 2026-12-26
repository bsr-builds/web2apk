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
    private val navy=Color.rgb(17,34,54);private val ink=Color.rgb(23,42,59)
    private val blue=Color.rgb(29,97,200);private val muted=Color.rgb(95,113,132)
    private val white=Color.WHITE;private val bg=Color.rgb(242,246,251)
    private lateinit var root:LinearLayout
    private lateinit var list:ListView
    private lateinit var summary:TextView
    private lateinit var search:EditText
    private lateinit var period:Spinner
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
    private fun button(value:String,primary:Boolean=true)=Button(this).apply{text=value;isAllCaps=false;setTextColor(if(primary)white else blue);background=rounded(if(primary)blue else Color.rgb(226,236,250),10);minHeight=dp(45);setPadding(dp(9),0,dp(9),0)}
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
    private fun showLogin(){
        loggedIn=false;requestGeneration++;rows=emptyList();visibleRows=emptyList()
        setRoot()
        val panel=column().apply{setPadding(dp(24),dp(36),dp(24),dp(20))}
        root.addView(panel,LinearLayout.LayoutParams(-1,-1))
        panel.addView(txt("OSR",34f,blue,true));panel.addView(txt("Order Management System",19f,ink,true))
        panel.addView(txt("Secure access to your existing Google Drive-backed records",14f,muted).apply{setPadding(0,dp(8),0,dp(24))})
        val email=EditText(this).apply{hint="Email address";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;setSingleLine(true)}
        val password=EditText(this).apply{hint="Password";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;setSingleLine(true)}
        panel.addView(email);panel.addView(password)
        val sign=button("Sign in")
        panel.addView(sign,LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(18)})
        val status=txt("",14f,muted);panel.addView(status)
        sign.setOnClickListener{
            val user=email.text.toString().trim();val pass=password.text.toString()
            if(user.isBlank()||pass.isBlank()){status.text="Email and password required.";return@setOnClickListener}
            sign.isEnabled=false;status.text="Connecting…"
            executor.execute{
                try{api.login(user,pass);runOnUiThread{if(!isDestroyed){password.text.clear();loggedIn=true;showHome()}}}
                catch(e:Exception){api.clear();runOnUiThread{if(!isDestroyed){sign.isEnabled=true;status.text=if(e is SessionExpired)"Incorrect credentials or session expired." else (e.message?:"Login failed.")}}}
            }
        }
    }
    private fun showHome(){
        setRoot()
        val top=row().apply{setPadding(dp(14),dp(8),dp(14),dp(8));setBackgroundColor(navy)}
        top.addView(txt("OSR",24f,white,true),LinearLayout.LayoutParams(0,-2,1f))
        top.addView(button("Logout",false).apply{setOnClickListener{loggedIn=false;requestGeneration++;executor.execute{runCatching{api.logout()};runOnUiThread{if(!isDestroyed)showLogin()}}}})
        root.addView(top)
        val nav=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false}
        val bar=row().apply{setPadding(dp(8),dp(8),dp(8),dp(4))}
        sections.forEach{s->bar.addView(button(s.title,false).apply{setOnClickListener{active=s;loadSection()}},LinearLayout.LayoutParams(-2,dp(42)).apply{setMargins(dp(3),0,dp(3),0)})}
        nav.addView(bar);root.addView(nav)
        val titleRow=row().apply{setPadding(dp(14),dp(8),dp(14),0)}
        summary=txt("",17f,ink,true);titleRow.addView(summary,LinearLayout.LayoutParams(0,-2,1f))
        refresh=button("Refresh",false).apply{setOnClickListener{loadSection()}}
        add=button("+ Add").apply{setOnClickListener{openForm(null)}}
        titleRow.addView(refresh);titleRow.addView(add,LinearLayout.LayoutParams(-2,dp(44)).apply{leftMargin=dp(6)})
        root.addView(titleRow)
        search=EditText(this).apply{hint="Search records";setSingleLine(true);textSize=15f;setPaddingRelative(dp(12),dp(4),dp(12),dp(4))}
        period=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,listOf("All dates","This month","Last month","This financial year"))}
        val filters=row().apply{setPadding(dp(12),dp(6),dp(12),dp(6));addView(search,LinearLayout.LayoutParams(0,dp(45),1f));addView(period,LinearLayout.LayoutParams(-2,dp(45)))}
        root.addView(filters)
        progress=ProgressBar(this).apply{visibility=View.GONE};root.addView(progress,LinearLayout.LayoutParams(dp(30),dp(30)).apply{gravity=Gravity.CENTER})
        list=ListView(this).apply{divider=null;setPadding(dp(9),0,dp(9),dp(12));clipToPadding=false}
        root.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        search.addTextChangedListener(object:TextWatcher{override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){};override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){display()};override fun afterTextChanged(e:Editable?){} })
        period.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,pos:Int,id:Long){display()}}
        list.setOnItemClickListener{_,_,pos,_->visibleRows.getOrNull(pos)?.let{ openForm(value(it,active.id)) }}
        loadSection()
    }
    private fun fail(e:Exception){
        if(e is SessionExpired){api.clear();showLogin();toast("Session expired. Sign in again.")}
        else toast(e.message?:"Request failed.")
    }
    private fun loadSection(){
        if(!loggedIn)return
        val generation=++requestGeneration;val section=active
        rows=emptyList();display();summary.text=section.title+" · Loading…";progress.visibility=View.VISIBLE;add.isEnabled=false
        executor.execute{
            try{val data=api.list(section);runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){rows=data;progress.visibility=View.GONE;add.isEnabled=true;display()}}}
            catch(e:Exception){runOnUiThread{if(loggedIn&&generation==requestGeneration&&!isDestroyed){progress.visibility=View.GONE;summary.text=section.title+" · unavailable";fail(e)}}}
        }
    }
    private fun withinPeriod(obj:JSONObject):Boolean {
        if(active.date.isEmpty()||period.selectedItemPosition==0)return true
        val date=value(obj,active.date)
        if(date.length<7)return false
        val cal=Calendar.getInstance()
        return when(period.selectedItemPosition){
            1->date.startsWith(SimpleDateFormat("yyyy-MM",Locale.US).format(cal.time))
            2->{cal.add(Calendar.MONTH,-1);date.startsWith(SimpleDateFormat("yyyy-MM",Locale.US).format(cal.time))}
            else->{val yr=cal.get(Calendar.YEAR)-(if(cal.get(Calendar.MONTH)<3)1 else 0);date>="${yr}-04-01"&&date<"${yr+1}-04-01"}
        }
    }
    private fun display(){
        if(!::list.isInitialized||!loggedIn)return
        val q=search.text.toString().lowercase(Locale.ROOT)
        visibleRows=rows.filter{withinPeriod(it)&&it.toString().lowercase(Locale.ROOT).contains(q)}
            .let{if(active.date.isNotEmpty())it.sortedByDescending{r->value(r,active.date)} else it}
        val total=visibleRows.sumOf{it.optDouble(active.amount,0.0)}
        summary.text=active.title+" · "+visibleRows.size+(if(active.amount.isNotEmpty())" · "+money(total) else "")
        list.adapter=object:BaseAdapter(){
            override fun getCount()=visibleRows.size
            override fun getItem(position:Int)=visibleRows[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(pos:Int,old:View?,parent:ViewGroup?):View{
                val obj=getItem(pos)
                val card=column().apply{setPadding(dp(13),dp(12),dp(13),dp(12));background=rounded(white,14)}
                val heading=row();heading.addView(txt(value(obj,active.primary).ifBlank{active.title},17f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
                if(active.amount.isNotEmpty())heading.addView(txt(money(obj.optDouble(active.amount,0.0)),16f,blue,true));card.addView(heading)
                val keys=when(active.key){
                    "orders"->listOf("order_number","platform","order_date","purchase","profit_loss","cash_received","payment_mode","to_supply")
                    "gift_cards"->listOf("gc_platform","expiry_date","balance","spent","redeem_status")
                    "bank_accounts"->listOf("holder_name","ifsc_code","status")
                    "cash_deposits"->listOf("bank_id","deposit_date","transaction_id")
                    "debit_cards","credit_cards"->listOf("holder_name","card_number","card_type","status","card_limit")
                    else->listOf("card_id","payment_date","debit_by","transaction_id")
                }
                val info=keys.mapNotNull{k->value(obj,k).takeIf{it.isNotBlank()&&it!="-"}?.let{label(k)+": "+it}}
                card.addView(txt(info.joinToString("  •  "),13f,muted).apply{setPadding(0,dp(6),0,0)})
                val wrapper=FrameLayout(this@MainActivity).apply{setPadding(dp(3),dp(4),dp(3),dp(4));addView(card,FrameLayout.LayoutParams(-1,-2))}
                return wrapper
            }
        }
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
                textSize=15f;isSingleLine=field!="memo";inputType=InputType.TYPE_CLASS_TEXT
                if(field in setOf("purchase","sell","spent","cash_received","deposit_amount","payment_amount","balance","remaining_balance","card_limit"))inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                if(field=="card_number"){inputType=InputType.TYPE_CLASS_NUMBER;filters=arrayOf(android.text.InputFilter.LengthFilter(4));hint="Last 4 digits only"}
                if(field=="voucher_pin")inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                if(field.endsWith("_date")&&field!="statement_date"){hint="YYYY-MM-DD";inputType=InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE}
                setText(if(v.isNotBlank())v else if(key==null&&field in setOf("order_date","deposit_date","payment_date"))dateToday() else if(field=="status"||field=="card_status")"Active" else "")
            }
            box.addView(edit,LinearLayout.LayoutParams(-1,-2));readers[field]={edit.text.toString()}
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
        val dialog=AlertDialog.Builder(this).setTitle((if(key==null)"Add " else "Edit ")+section.title).setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Save",null).apply{
            if(key!=null)setNeutralButton("Delete",null)
        }.create()
        dialog.setOnDismissListener{pendingFileField=null;pendingFiles=null;pendingFileLabel=null}
        dialog.setOnShowListener{
            val save=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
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
