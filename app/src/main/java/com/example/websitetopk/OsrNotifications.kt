package com.example.websitetopk

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Only sanitized event types/dates are cached; no login password, cookie, card number or financial amount. */
internal object OsrNotifications {
    private const val PREFS="osr_alert_local"
    private const val CHANNEL="osr_reminders"
    private const val ACTION="com.osr.app.REMINDER_TICK"
    private fun prefs(c:Context)=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    private fun owner(c:Context)=prefs(c).getString("owner","").orEmpty()
    private fun tag(email:String)=MessageDigest.getInstance("SHA-256").digest(email.trim().lowercase(Locale.ROOT).toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun activate(c:Context,email:String){
        val p=prefs(c);val new=tag(email)
        if(owner(c)!=new){
            cancel(c);p.edit().remove("events").remove("last_sent").putString("owner",new).apply()
        }
        schedule(c)
    }
    fun enabled(c:Context)=owner(c).isNotBlank()&&prefs(c).getBoolean("enabled_"+owner(c),false)
    fun permitted(c:Context):Boolean{
        val manager=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return (Build.VERSION.SDK_INT<33||c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)&&manager.areNotificationsEnabled()
    }
    fun setEnabled(c:Context,on:Boolean){
        val who=owner(c);if(who.isBlank())return
        prefs(c).edit().putBoolean("enabled_"+who,on).apply()
        if(on){schedule(c);notifyDue(c)}else cancel(c)
    }
    fun logout(c:Context){
        cancel(c);prefs(c).edit().remove("owner").remove("events").remove("last_sent").apply()
    }
    fun cache(c:Context,source:JSONArray?){
        if(owner(c).isBlank())return
        val sanitized=JSONArray()
        if(source!=null)for(i in 0 until minOf(source.length(),1500)){
            val item=source.optJSONObject(i)?:continue
            val type=OsrReminderRules.type(item.optString("type"))
            val date=OsrReminderRules.effectiveDate(type,item.optString("date"),item.optJSONObject("details")?.optString("order_date").orEmpty())
            val days=OsrReminderRules.daysUntil(date)?:continue
            if(type in setOf("emi","due","statement","order_delivery","bank_statement")&&days in 0..45)sanitized.put(JSONObject().put("date",date).put("type",type))
        }
        prefs(c).edit().putString("events",sanitized.toString()).putInt("emi_deadline_rule",3).apply()
        if(enabled(c)){schedule(c);notifyDue(c)}
    }
    private fun intent(c:Context)=PendingIntent.getBroadcast(c,841,Intent(c,OsrReminderReceiver::class.java).setAction(ACTION),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    fun cancel(c:Context){
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(intent(c))
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(842)
    }
    fun schedule(c:Context){
        if(!enabled(c)||!permitted(c))return
        val alarm=c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        // Inexact, power-friendly daily alarm; Android may defer delivery during Doze.
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,OsrReminderRules.nextMorning(),intent(c))
    }
    fun notifyDue(c:Context){
        if(!enabled(c)||!permitted(c))return
        val now=System.currentTimeMillis()
        if(!OsrReminderRules.morningReached(now))return
        val p=prefs(c);val events=runCatching{JSONArray(p.getString("events","[]"))}.getOrDefault(JSONArray())
        val counts=linkedMapOf<String,Int>()
        for(i in 0 until events.length()){
            val row=events.optJSONObject(i)?:continue
            val date=row.optString("date");val type=row.optString("type");val days=OsrReminderRules.daysUntil(date,now)?:continue
            if(type=="emi"&&p.getInt("emi_deadline_rule",0)!=3)continue
            if(!OsrReminderRules.isDue(type,days))continue
            val label=when{
                "emi" in type->"EMI"
                "delivery" in type->"Order delivery"
                "bank" in type&&"statement" in type->"Bank statement upload"
                "statement" in type->"Card statement"
                "due" in type->"Card payment"
                else->"Reminder"
            }
            counts[label]=(counts[label]?:0)+1
        }
        // A monthly reminder works even offline and does not depend on a dashboard response.
        if(OsrReminderRules.firstOfMonth(now)&&!counts.containsKey("Bank statement upload"))counts["Bank statement upload"]=1
        if(counts.isEmpty())return
        val date=OsrReminderRules.today(now)
        val fingerprint=date+"|"+counts.toSortedMap().entries.joinToString("|"){"${it.key}:${it.value}"}
        if(p.getString("last_sent","")==fingerprint)return
        val manager=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if(Build.VERSION.SDK_INT>=26)manager.createNotificationChannel(NotificationChannel(CHANNEL,"OSR reminders",NotificationManager.IMPORTANCE_DEFAULT).apply{description="Credit card, EMI, order and statement reminders";lockscreenVisibility=Notification.VISIBILITY_PRIVATE})
        val launch=PendingIntent.getActivity(c,842,Intent(c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val summary=counts.entries.joinToString(" · "){"${it.value} ${it.key}"}
        @Suppress("DEPRECATION") val builder=if(Build.VERSION.SDK_INT>=26)Notification.Builder(c,CHANNEL)else Notification.Builder(c)
        val publicVersion=if(Build.VERSION.SDK_INT>=26)Notification.Builder(c,CHANNEL)else Notification.Builder(c)
        publicVersion.setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle("OSR reminder").setContentText("Open OSR to view details.")
        try{
            manager.notify(842,builder.setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle("OSR reminders").setContentText(summary).setStyle(Notification.BigTextStyle().bigText(summary+"\nOpen OSR for details."))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicVersion.build()).setContentIntent(launch).setAutoCancel(true).build())
            p.edit().putString("last_sent",fingerprint).apply()
        }catch(_:SecurityException){}
    }
    fun tick(c:Context){notifyDue(c);schedule(c)}
}
class OsrReminderReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){OsrNotifications.tick(context)}
}
