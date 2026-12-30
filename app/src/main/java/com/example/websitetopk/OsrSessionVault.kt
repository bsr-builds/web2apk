package com.example.websitetopk

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object OsrIdlePolicy {
    const val LIMIT = 15 * 60 * 1000L
    data class Stamp(val wall:Long,val elapsed:Long,val boot:Int)
    fun remaining(last:Stamp,now:Stamp):Long {
        if(last.boot<0||last.boot!=now.boot||last.wall<=0||last.elapsed<0||
            now.wall<last.wall||now.elapsed<last.elapsed)return 0
        return (LIMIT-maxOf(now.wall-last.wall,now.elapsed-last.elapsed)).coerceAtLeast(0)
    }
}

/** Only the server's signed first-party session cookie, never a password. */
internal class OsrSessionVault(context:Context) {
    data class Session(val email:String,val cookie:String,val expiry:Long,val activity:OsrIdlePolicy.Stamp,val id:String)
    private val app=context.applicationContext
    private val file=AtomicFile(File(app.noBackupFilesDir,"osr-session-v1"))
    private val alias="osr-native-session-v1"
    private val dashboardFile=AtomicFile(File(app.noBackupFilesDir,"osr-dashboard-v1"))
    private var session:Session?=null
    private var closed=false
    fun now()=OsrIdlePolicy.Stamp(System.currentTimeMillis(),SystemClock.elapsedRealtime(),
        runCatching{Settings.Global.getInt(app.contentResolver,Settings.Global.BOOT_COUNT)}.getOrDefault(-1))
    private fun key():SecretKey{
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(alias,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun encode(s:Session)=JSONObject().apply{
        put("email",s.email);put("cookie",s.cookie);put("expiry",s.expiry)
        put("wall",s.activity.wall);put("elapsed",s.activity.elapsed);put("boot",s.activity.boot);put("id",s.id)
    }.toString().toByteArray(Charsets.UTF_8)
    private fun validCookie(value:String)=value.isNotBlank()&&value.length<=8192&&value.all{it.isLetterOrDigit()||it in ".-_=~%"}
    private fun valid(s:Session,n:OsrIdlePolicy.Stamp)=s.email.isNotBlank()&&validCookie(s.cookie)&&s.expiry>n.wall&&OsrIdlePolicy.remaining(s.activity,n)>0
    private fun write(s:Session):Boolean=writeEncrypted(file,encode(s))
    private fun writeEncrypted(target:AtomicFile,plain:ByteArray):Boolean=try{
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.ENCRYPT_MODE,key())}
        val bytes=cipher.iv+cipher.doFinal(plain)
        val out=target.startWrite()
        try{out.write(bytes);target.finishWrite(out)}catch(e:Exception){target.failWrite(out);throw e}
        true
    }catch(_:Exception){target.delete();false}
    @Synchronized fun restore():Session?{
        if(closed)return null
        val s=runCatching{
            val bytes=file.readFully();require(bytes.size in 29..16384)
            val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))}
            val j=JSONObject(String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8))
            Session(j.getString("email"),j.getString("cookie"),j.getLong("expiry"),
                OsrIdlePolicy.Stamp(j.getLong("wall"),j.getLong("elapsed"),j.getInt("boot")),j.getString("id"))
        }.getOrNull()
        if(s==null||!valid(s,now())){clear();return null}
        session=s;return s
    }
    @Synchronized fun start(email:String,cookie:String,expiry:Long):Boolean{
        if(closed)return false
        dashboardFile.delete()
        val s=Session(email,cookie,expiry,now(),java.util.UUID.randomUUID().toString())
        if(!valid(s,now()))return false
        session=s
        // In-memory session still works if secure storage is unavailable, but fails closed after process death.
        write(s);return true
    }
    @Synchronized fun refresh(cookie:String,expiry:Long){
        val old=session?:return
        if(closed||!valid(old,now())||!validCookie(cookie)||expiry<=now().wall)return
        val next=old.copy(cookie=cookie,expiry=expiry)
        session=next;write(next)
    }
    @Synchronized fun touch():Boolean{
        val old=session?:return false
        val n=now();if(closed||!valid(old,n))return false
        if(n.elapsed-old.activity.elapsed<250)return true
        val next=old.copy(activity=n);session=next;write(next);return true
    }
    @Synchronized fun remaining():Long{
        val s=session?:return 0
        val n=now()
        return if(closed||!valid(s,n))0 else minOf(OsrIdlePolicy.remaining(s.activity,n),s.expiry-n.wall)
    }
    @Synchronized fun clear(){if(!closed){session=null;file.delete();dashboardFile.delete()}}
    // Last already-loaded table only; never cache detail, attachments or credentials.
    @Synchronized fun cacheDashboard(scope:String,section:String,data:JSONObject){
        val current=session?:return
        if(closed||!valid(current,now())||!data.optBoolean("ok"))return
        val table=data.optJSONObject("tables")?.optJSONArray(section)?:return
        val safe=OsrCachedDashboard.sanitized(section,data.optJSONArray("metrics"),table)?:return
        val payload=JSONObject().put("session",current.id).put("owner",current.email).put("scope",scope)
            .put("section",section).put("saved",now().wall).put("dashboard",safe).toString().toByteArray(Charsets.UTF_8)
        if(payload.size<=OsrCachedDashboard.MAX_BYTES)writeEncrypted(dashboardFile,payload)
        else dashboardFile.delete()
    }
    @Synchronized fun cachedDashboard():JSONObject?{
        val current=session?:return null
        if(closed||!valid(current,now()))return null
        return runCatching{
            val bytes=dashboardFile.readFully();require(bytes.size in 29..(OsrCachedDashboard.MAX_BYTES+28))
            val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))}
            val j=JSONObject(String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8))
            require(j.getString("session")==current.id&&j.getString("owner")==current.email&&j.getLong("saved")<=now().wall)
            j
        }.getOrElse{dashboardFile.delete();null}
    }
    @Synchronized fun invalidateDashboard(){if(!closed)dashboardFile.delete()}
    @Synchronized fun close(){closed=true;session=null}

}
