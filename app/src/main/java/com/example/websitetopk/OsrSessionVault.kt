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

/** Encrypted first-party session and bounded display snapshot; no credential backup. */
internal class OsrSessionVault(
    context:Context,
    private val testKey:(()->SecretKey)?=null,
    private val testClock:(()->OsrIdlePolicy.Stamp)?=null
) {
    data class Session(val email:String,val cookie:String,val expiry:Long,val activity:OsrIdlePolicy.Stamp,val id:String)
    companion object{
        // File operations from successive Activity instances are serialized. No key work on UI.
        private val io=java.util.concurrent.ScheduledThreadPoolExecutor(1){r->Thread(r,"OSR-vault-io").apply{isDaemon=true}}
        private val markerLock=Any()
    }
    private val app=context.applicationContext
    private val file=AtomicFile(File(app.noBackupFilesDir,"osr-session-v1"))
    private val marker=File(app.noBackupFilesDir,"osr-session-active-v1")
    private val alias="osr-native-session-v1"
    private val dashboardFile=AtomicFile(File(app.noBackupFilesDir,"osr-dashboard-v1"))
    private val stateLock=Any()
    private var session:Session?=null
    private var closed=false
    private var validated=false
    private var pendingWrite=false
    private var generation=0L
    @Volatile private var boot=-1
    private fun prepareClock(){if(testClock==null)boot=runCatching{Settings.Global.getInt(app.contentResolver,Settings.Global.BOOT_COUNT)}.getOrDefault(-1)}
    fun now()=testClock?.invoke()?:OsrIdlePolicy.Stamp(System.currentTimeMillis(),SystemClock.elapsedRealtime(),boot)
    private fun key():SecretKey{
        testKey?.let{return it()}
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
    private fun writeEncrypted(target:AtomicFile,plain:ByteArray):Boolean=try{
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.ENCRYPT_MODE,key())}
        val bytes=cipher.iv+cipher.doFinal(plain)
        val out=target.startWrite()
        try{out.write(bytes);target.finishWrite(out)}catch(e:Exception){target.failWrite(out);throw e}
        true
    }catch(_:Exception){target.delete();false}
    private fun readEncrypted(target:AtomicFile,limit:Int):JSONObject{
        val bytes=target.readFully();require(bytes.size in 29..(limit+28))
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))}
        return JSONObject(String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8))
    }
    // Called only on the IO worker, except the small fail-closed tombstone on lock/logout.
    private fun markerId()=runCatching{marker.readText().takeIf{it.length==36}}.getOrNull()
    private fun removeMarker(){
        synchronized(markerLock){
            if(marker.exists()&&!marker.delete())runCatching{
                java.io.FileOutputStream(marker,false).use{it.fd.sync()}
            }
        }
    }
    private fun writeMarker(id:String)=runCatching{
        java.io.FileOutputStream(marker,false).use{it.write(id.toByteArray(Charsets.UTF_8));it.fd.sync()}
    }.isSuccess
    private fun isCurrent(id:String,g:Long)=synchronized(stateLock){!closed&&generation==g&&session?.id==id}
    /** Blocking IO boundary: only called from the request executor. */
    fun restore():Session?{
        prepareClock()
        val g=synchronized(stateLock){if(closed)return null;generation}
        val s=io.submit<Session?>{
            runCatching{
                val id=markerId()?:return@runCatching null
                val j=readEncrypted(file,16356)
                Session(j.getString("email"),j.getString("cookie"),j.getLong("expiry"),
                    OsrIdlePolicy.Stamp(j.getLong("wall"),j.getLong("elapsed"),j.getInt("boot")),j.getString("id"))
                    .takeIf{it.id==id&&valid(it,now())}
            }.getOrNull()
        }.get()
        synchronized(stateLock){
            if(closed||g!=generation)return null
            if(s!=null){session=s;validated=false;return s}
        }
        clear();return null
    }
    /** Login establishes an encrypted cookie and a non-secret revocable session marker. */
    fun start(email:String,cookie:String,expiry:Long):Boolean{
        prepareClock()
        val s=Session(email,cookie,expiry,now(),java.util.UUID.randomUUID().toString())
        if(!valid(s,now()))return false
        val g=synchronized(stateLock){
            if(closed)return false
            session=s;validated=true;generation++;pendingWrite=false;generation
        }
        io.submit{
            if(!isCurrent(s.id,g))return@submit
            dashboardFile.delete()
            val written=writeEncrypted(file,encode(s))
            // The marker can only be published by active login, not an older queued touch.
            synchronized(stateLock){
                if(!closed&&generation==g&&session?.id==s.id){
                    synchronized(markerLock){if(written)writeMarker(s.id)else removeMarker()}
                }
            }
        }.get()
        return synchronized(stateLock){!closed&&generation==g&&session?.id==s.id}
    }
    fun confirmValidation():Boolean=synchronized(stateLock){
        val s=session?:return false
        if(closed||!valid(s,now()))return false
        validated=true;true
    }
    // Coalesce frequent input stamps, conservatively losing at most the unsaved tail on abrupt death.
    // All timestamps are measured at real input time; writing never advances inactivity.
    private fun scheduleWriteLocked(){
        if(pendingWrite||closed)return
        pendingWrite=true;val g=generation
        io.schedule({
            val next=synchronized(stateLock){
                if(g!=generation||closed)null else {pendingWrite=false;session}
            }
            if(next!=null&&isCurrent(next.id,g)&&markerId()==next.id&&valid(next,now())){
                if(!writeEncrypted(file,encode(next)))removeMarker()
            }
        },500,java.util.concurrent.TimeUnit.MILLISECONDS)
    }
    fun refresh(cookie:String,expiry:Long){
        synchronized(stateLock){
            val old=session?:return
            if(closed||!valid(old,now())||!validCookie(cookie)||expiry<=now().wall)return
            session=old.copy(cookie=cookie,expiry=expiry);scheduleWriteLocked()
        }
    }
    fun touch():Boolean=synchronized(stateLock){
        val old=session?:return false
        val n=now();if(closed||!valid(old,n))return false
        if(n.elapsed-old.activity.elapsed<250)return true
        session=old.copy(activity=n);scheduleWriteLocked();true
    }
    fun remaining():Long=synchronized(stateLock){
        val s=session?:return 0
        val n=now()
        if(closed||!valid(s,n))0 else minOf(OsrIdlePolicy.remaining(s.activity,n),s.expiry-n.wall)
    }
    // Revoke the small non-secret marker BEFORE returning to login. Late writes cannot restore it.
    fun clear(){
        synchronized(stateLock){
            if(closed)return
            session=null;validated=false;generation++;pendingWrite=false;removeMarker()
        }
        io.execute{if(markerId()==null){file.delete();dashboardFile.delete()}}
    }
    // Large JSON sanitation runs on the request executor outside the in-memory state lock.
    fun cacheDashboard(scope:String,section:String,data:JSONObject){
        val (current,g)=synchronized(stateLock){
            val s=session?:return
            if(closed||!validated||!valid(s,now())||!data.optBoolean("ok"))return
            s to generation
        }
        val table=data.optJSONObject("tables")?.optJSONArray(section)?:return
        val safe=OsrCachedDashboard.sanitized(section,data.optJSONArray("metrics"),table)?:return
        val payload=JSONObject().put("session",current.id).put("owner",current.email).put("scope",scope)
            .put("section",section).put("saved",now().wall).put("dashboard",safe).toString().toByteArray(Charsets.UTF_8)
        io.submit{
            if(isCurrent(current.id,g)&&markerId()==current.id){
                if(payload.size<=OsrCachedDashboard.MAX_BYTES)writeEncrypted(dashboardFile,payload)
                else dashboardFile.delete()
            }
        }.get()
    }
    /** Read only after authenticated /session validation; never called on the UI thread. */
    fun cachedDashboard():JSONObject?{
        val (current,g)=synchronized(stateLock){
            val s=session?:return null
            if(closed||!validated||!valid(s,now()))return null
            s to generation
        }
        return io.submit<JSONObject?>{
            if(!isCurrent(current.id,g)||markerId()!=current.id)return@submit null
            runCatching{
                val j=readEncrypted(dashboardFile,OsrCachedDashboard.MAX_BYTES)
                require(j.getString("session")==current.id&&j.getString("owner")==current.email&&j.getLong("saved")<=now().wall)
                j.takeIf{isCurrent(current.id,g)}
            }.getOrElse{dashboardFile.delete();null}
        }.get()
    }
    fun invalidateDashboard(){
        val g=synchronized(stateLock){if(closed)return;generation}
        io.submit{if(synchronized(stateLock){!closed&&generation==g})dashboardFile.delete()}.get()
    }
    fun close(){
        val last=synchronized(stateLock){
            if(closed)return
            val s=session
            closed=true;validated=false;generation++;session=null;pendingWrite=false;s
        }
        // Normal Activity close flushes the most recent real input stamp without blocking UI.
        if(last!=null)io.execute{if(markerId()==last.id&&valid(last,now()))writeEncrypted(file,encode(last))}
    }
}
