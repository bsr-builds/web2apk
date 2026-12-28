package com.example.websitetopk

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** Only official OSR GitHub releases, verified against the installed and pinned signing identity. */
internal class OsrUpdate(private val context:Context) {
    companion object{
        const val INSTALL_REQUEST=731
        const val PERMISSION_REQUEST=732
        const val SESSION_ACTION="com.osr.app.UPDATE_SESSION_RESULT"
    }
    private val progressPrefs=context.getSharedPreferences("osr_update_state",Context.MODE_PRIVATE)
    data class Release(val version:String,val url:String,val bytes:Long,val sha:String)
    private val source="https://github.com/bsr-builds/web2apk/releases/download/"
    private val pin="cab7615a51e0d5f60d6c73765b8c7f09e99fa3ebdf133583616ac35a4dfc11c6"
    private val versionPattern=Regex("[0-9]{1,6}[.][0-9]{1,6}[.][0-9]{1,6}")
    private val allowedHosts=setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com","github-releases.githubusercontent.com")
    private val maxBytes=64L*1024*1024
    private val pm=context.packageManager
    private val folder=File(context.cacheDir,"osr-updates")
    private val verified=File(folder,"verified.apk")
    fun currentVersion()=pm.getPackageInfo(context.packageName,0).versionName.orEmpty()
    private fun compare(a:String,b:String):Int{
        val x=a.split(".");val y=b.split(".")
        for(i in 0..2){val r=(x.getOrNull(i)?.toIntOrNull()?:0).compareTo(y.getOrNull(i)?.toIntOrNull()?:0);if(r!=0)return r}
        return 0
    }
    private fun connection(url:URL):HttpURLConnection=(url.openConnection() as HttpURLConnection).apply{
        connectTimeout=15000;readTimeout=30000;instanceFollowRedirects=false
        setRequestProperty("User-Agent","OSR-Android/"+currentVersion())
        setRequestProperty("Accept-Encoding","identity")
    }
    fun check():Release?{
        val c=connection(URL("https://api.github.com/repos/bsr-builds/web2apk/releases?per_page=30"))
        c.setRequestProperty("Accept","application/vnd.github+json")
        try{
            require(c.responseCode==200){"GitHub update service HTTP "+c.responseCode}
            val bytes=c.inputStream.use{input->val out=java.io.ByteArrayOutputStream();val buf=ByteArray(8192);while(true){val n=input.read(buf);if(n<0)break;require(out.size()+n<=2*1024*1024){"Update response too large"};out.write(buf,0,n)};out.toByteArray()}
            val list=JSONArray(String(bytes,Charsets.UTF_8));var best:Release?=null
            for(i in 0 until list.length()){
                val r=list.optJSONObject(i)?:continue
                if(r.optBoolean("draft")||r.optBoolean("prerelease"))continue
                val tag=r.optString("tag_name");val ver=tag.removePrefix("osr-native-v")
                if(tag!="osr-native-v"+ver||!versionPattern.matches(ver)||compare(ver,currentVersion())<=0)continue
                val assets=r.optJSONArray("assets")?:continue
                val name="OSR-native-v"+ver+".apk"
                for(j in 0 until assets.length()){
                    val a=assets.optJSONObject(j)?:continue
                    val size=a.optLong("size",0);val url=a.optString("browser_download_url")
                    if(a.optString("name")!=name||url!=source+tag+"/"+name||size<=0||size>maxBytes)continue
                    val sha=a.optString("digest").removePrefix("sha256:").lowercase(Locale.ROOT).takeIf{it.matches(Regex("[0-9a-f]{64}"))}
                        ?:Regex("SHA-256:\\s*([0-9a-fA-F]{64})").find(r.optString("body"))?.groupValues?.get(1)?.lowercase(Locale.ROOT)
                        ?:continue
                    if(best==null||compare(ver,best.version)>0)best=Release(ver,url,size,sha)
                }
            }
            return best
        }finally{c.disconnect()}
    }
    fun download(release:Release,onProgress:(Int)->Unit):File{
        require(versionPattern.matches(release.version)&&release.url==source+"osr-native-v"+release.version+"/OSR-native-v"+release.version+".apk"){"Unexpected release URL"}
        require(release.bytes in 1..maxBytes&&release.sha.matches(Regex("[0-9a-f]{64}"))){"Missing APK checksum"}
        require(folder.exists()||folder.mkdirs()){"Update storage unavailable"}
        if(verified.isFile&&runCatching{verify(verified,release);true}.getOrDefault(false))return verified
        val tmp=File(folder,"downloading.apk");tmp.delete();verified.delete()
        var url=URL(release.url);var conn:HttpURLConnection?=null
        try{
            for(i in 0..5){
                require(url.protocol=="https"&&url.host.lowercase(Locale.ROOT) in allowedHosts&&url.userInfo==null&&url.port in listOf(-1,443)){"Update redirect blocked"}
                val c=connection(url);val code=c.responseCode
                if(code in 300..399){val next=c.getHeaderField("Location");c.disconnect();require(next!=null){"Invalid download redirect"};url=URL(url,next);continue}
                if(code!=200){c.disconnect();error("APK download HTTP "+code)}
                conn=c;break
            }
            val c=conn?:error("Too many download redirects")
            var total=0L;var last=-1
            c.inputStream.use{input->tmp.outputStream().use{output->
                val buffer=ByteArray(65536)
                while(true){val n=input.read(buffer);if(n<0)break;total+=n;require(total<=release.bytes&&total<=maxBytes){"APK size mismatch"};output.write(buffer,0,n)
                    val p=(total*100/release.bytes).toInt().coerceIn(0,100);if(p!=last){last=p;onProgress(p)}}
            }}
            verify(tmp,release);require(tmp.renameTo(verified)){"Unable to prepare update"}
            return verified
        }finally{conn?.disconnect();tmp.delete()}
    }
    @Suppress("DEPRECATION")
    private fun code(p:PackageInfo)=if(Build.VERSION.SDK_INT>=28)p.longVersionCode else p.versionCode.toLong()
    private fun digest(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){"%02x".format(it.toInt() and 255)}
    @Suppress("DEPRECATION")
    private fun signers(fetch:(Int)->PackageInfo?):Set<String>{
        if(Build.VERSION.SDK_INT>=28){
            val modern=runCatching{fetch(PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners?.map{digest(it.toByteArray())}?.toSet().orEmpty()}.getOrDefault(emptySet())
            if(modern.isNotEmpty())return modern
        }
        return fetch(PackageManager.GET_SIGNATURES)?.signatures?.map{digest(it.toByteArray())}?.toSet().orEmpty()
    }
    fun verify(file:File,r:Release){
        require(file.isFile&&file.length()==r.bytes){"APK size mismatch"}
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val buf=ByteArray(65536);while(true){val n=input.read(buf);if(n<0)break;hash.update(buf,0,n)}}
        val actual=hash.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        require(actual==r.sha){"APK checksum mismatch"}
        val archive=pm.getPackageArchiveInfo(file.absolutePath,0)?:error("Invalid APK")
        val installed=pm.getPackageInfo(context.packageName,0)
        require(archive.packageName=="com.osr.app"&&archive.packageName==context.packageName&&archive.versionName==r.version&&code(archive)>code(installed)){"Wrong or outdated APK"}
        require(signers{pm.getPackageInfo(context.packageName,it)}==setOf(pin)){"Installed app is not an official OSR build"}
        require(signers{pm.getPackageArchiveInfo(file.absolutePath,it)}==setOf(pin)){"Update signing certificate mismatch"}
    }
    fun canInstall()=Build.VERSION.SDK_INT<26||pm.canRequestPackageInstalls()
    // A newer installed version is the sole proof that Android applied an update.
    fun appliedVersion():String?{
        val pending=progressPrefs.getString("pending",null)
        val current=currentVersion()
        if(pending!=null&&versionPattern.matches(pending)&&compare(current,pending)>=0){
            progressPrefs.edit().remove("pending").remove("session_id").remove("session_token").remove("session_status").remove("session_message").remove("session_started").putString("applied",current).apply()
        }
        return progressPrefs.getString("applied",null)?.takeIf{it==current}
    }
    fun cancelPending(){
        progressPrefs.edit().remove("pending").remove("session_id").remove("session_token")
            .remove("session_status").remove("session_message").remove("session_started").apply()
    }

    data class SessionState(val id:Int,val status:String,val message:String)
    fun supportsSessionUpdate()=Build.VERSION.SDK_INT>=31
    fun sessionState():SessionState?{
        val id=progressPrefs.getInt("session_id",-1)
        if(id<0)return null
        val status=progressPrefs.getString("session_status","installing").orEmpty()
        // A missing Android session can occur if the process was interrupted before commit.
        // Allow time for the final broadcast before deciding that a retry is safe.
        if(status in setOf("installing","confirming") &&
            System.currentTimeMillis()-progressPrefs.getLong("session_started",0)>30000L &&
            runCatching{pm.packageInstaller.getSessionInfo(id)==null}.getOrDefault(false)){
            return SessionState(id,"failed","Android installation ended before completion.")
        }
        return SessionState(id,status,progressPrefs.getString("session_message","").orEmpty())
    }
    fun confirmationAvailable(id:Int)=OsrUpdateResultReceiver.hasConfirmation(id)
    fun confirmationIntent(id:Int):Intent?{
        val intent=OsrUpdateResultReceiver.takeConfirmation(id)?:return null
        progressPrefs.edit().putString("session_status","confirming").apply()
        return intent
    }
    fun abandonPendingSession(){
        val id=progressPrefs.getInt("session_id",-1)
        if(id>=0){
            OsrUpdateResultReceiver.takeConfirmation(id)
            runCatching{pm.packageInstaller.abandonSession(id)}
        }
        cancelPending()
    }
    /** Called on the worker after the user explicitly taps Install and the APK is verified. */
    fun installSession(release:Release){
        require(supportsSessionUpdate()&&canInstall()){"Android installation permission required"}
        verify(verified,release)
        require(sessionState()==null){"An update request is already being processed"}
        val installer=pm.packageInstaller
        val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply{
            setAppPackageName(context.packageName)
            setSize(verified.length())
            if(Build.VERSION.SDK_INT>=31)setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id=installer.createSession(params)
        val token=UUID.randomUUID().toString()
        try{
            installer.openSession(id).use{session->
                session.openWrite("base.apk",0,verified.length()).use{output->
                    verified.inputStream().use{it.copyTo(output,65536)}
                    session.fsync(output)
                }
                // Persist before committing: Android can terminate this process to replace the APK.
                require(progressPrefs.edit().putString("pending",release.version)
                    .putInt("session_id",id).putString("session_token",token)
                    .putString("session_status","installing").remove("session_message")
                    .putLong("session_started",System.currentTimeMillis()).commit()){"Unable to save update state"}
                val callback=Intent(context,OsrUpdateResultReceiver::class.java).apply{
                    action=SESSION_ACTION
                    putExtra("osr_token",token)
                }
                // Explicit private receiver; Android must fill in session status and confirmation Intent.
                val pending=PendingIntent.getBroadcast(context,id,callback,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            }
        }catch(failure:Exception){
            runCatching{installer.abandonSession(id)}
            cancelPending()
            throw failure
        }
    }
    @Suppress("DEPRECATION")
    fun install(activity:Activity,release:Release):Boolean{
        if(!canInstall()){
            activity.startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+context.packageName)),PERMISSION_REQUEST)
            return false
        }
        val uri=Uri.parse("content://"+context.packageName+".updates/verified.apk")
        val intent=Intent(Intent.ACTION_INSTALL_PACKAGE).apply{
            setDataAndType(uri,"application/vnd.android.package-archive")
            clipData=android.content.ClipData.newRawUri("Verified OSR APK",uri)
            putExtra(Intent.EXTRA_RETURN_RESULT,true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        require(progressPrefs.edit().putString("pending",release.version).commit()){"Unable to save update state"}
        try{
            activity.startActivityForResult(intent,INSTALL_REQUEST)
        }catch(e:android.content.ActivityNotFoundException){
            // Devices with only the standard APK viewer still provide Android's installer.
            val fallback=Intent(Intent.ACTION_VIEW).apply{
                setDataAndType(uri,"application/vnd.android.package-archive")
                clipData=android.content.ClipData.newRawUri("Verified OSR APK",uri)
                putExtra(Intent.EXTRA_RETURN_RESULT,true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try{activity.startActivityForResult(fallback,INSTALL_REQUEST)}catch(failure:Exception){cancelPending();throw failure}
        }catch(e:Exception){cancelPending();throw e}
        return true
    }
}

/** Session callbacks originate from the private, explicit PendingIntent given to Android. */
class OsrUpdateResultReceiver:BroadcastReceiver(){
    companion object{
        private var confirmation:Pair<Int,Intent>?=null
        internal fun hasConfirmation(id:Int)=confirmation?.first==id
        internal fun takeConfirmation(id:Int):Intent?{
            val item=confirmation?.takeIf{it.first==id}?:return null
            confirmation=null
            return item.second
        }
    }
    @Suppress("DEPRECATION")
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action!=OsrUpdate.SESSION_ACTION)return
        val prefs=context.getSharedPreferences("osr_update_state",Context.MODE_PRIVATE)
        val id=intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1)
        val token=intent.getStringExtra("osr_token")
        if(id<0||id!=prefs.getInt("session_id",-1)||token.isNullOrBlank()||token!=prefs.getString("session_token",null))return
        val status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE)
        val edit=prefs.edit()
        when(status){
            PackageInstaller.STATUS_PENDING_USER_ACTION->{
                val confirm=if(Build.VERSION.SDK_INT>=33)intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent::class.java)
                    else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if(confirm!=null){
                    confirmation=id to confirm
                    edit.putString("session_status","confirmation")
                }else edit.putString("session_status","failed").putString("session_message","Android confirmation unavailable. Tap Install to retry.")
            }
            PackageInstaller.STATUS_SUCCESS->{
                confirmation=null
                edit.putString("session_status","success")
            }
            else->{
                confirmation=null
                edit.putString("session_status","failed")
                    .putString("session_message",intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(100)?: "Android did not complete installation.")
            }
        }
        edit.commit()
    }
}

/** Read-only, non-exported provider serving only the verified update APK to Android's installer. */
class OsrUpdateProvider:ContentProvider(){
    private fun apk(uri:Uri):File{
        val c=requireNotNull(context)
        require(uri.authority==c.packageName+".updates"&&uri.path=="/verified.apk"){"Invalid update URI"}
        val f=File(c.cacheDir,"osr-updates/verified.apk")
        require(f.isFile){"Verified update missing"}
        return f
    }
    override fun onCreate()=true
    override fun getType(uri:Uri)="application/vnd.android.package-archive"
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        require(mode=="r"){"Read-only update"}
        return ParcelFileDescriptor.open(apk(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val f=apk(uri);val cols=projection?.filter{it==OpenableColumns.DISPLAY_NAME||it==OpenableColumns.SIZE}?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols).apply{addRow(cols.map{if(it==OpenableColumns.DISPLAY_NAME)"OSR-update.apk" else f.length()}.toTypedArray())}
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
