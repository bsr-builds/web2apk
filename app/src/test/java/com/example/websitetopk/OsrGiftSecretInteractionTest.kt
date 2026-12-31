package com.example.websitetopk

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec

/** Synthetic authorized gift card only. Exercises the actual created native table and forms. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class OsrGiftSecretInteractionTest {
    private fun field(name:String)=MainActivity::class.java.getDeclaredField(name).apply{isAccessible=true}
    private fun set(a:MainActivity,name:String,value:Any?)=field(name).set(a,value)
    private fun get(a:MainActivity,name:String)=field(name).get(a)
    private fun call(a:MainActivity,name:String):Any?=MainActivity::class.java.getDeclaredMethod(name).apply{isAccessible=true}.invoke(a)
    private fun drain(a:MainActivity){(get(a,"executor") as ExecutorService).submit{}.get(10,TimeUnit.SECONDS);shadowOf(Looper.getMainLooper()).idle()}
    private fun find(v:View,predicate:(View)->Boolean):View?{
        if(predicate(v))return v
        if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i),predicate)?.let{return it}
        return null
    }
    private fun byText(v:View,text:String)=find(v){it is TextView&&it.text.toString()==text}
    private fun byDesc(v:View,label:String)=find(v){it.contentDescription?.toString()==label}
    private fun giftSection():Any{
        val f=Class.forName("com.example.websitetopk.MainActivityKt").getDeclaredField("sections").apply{isAccessible=true}
        return (f.get(null) as List<*>)[1]!!
    }
    private fun authorized(a:MainActivity):OsrSessionVault{
        drain(a)
        val key=SecretKeySpec(ByteArray(32){(it+1).toByte()},"AES")
        val clock=OsrIdlePolicy.Stamp(System.currentTimeMillis(),android.os.SystemClock.elapsedRealtime(),12)
        val vault=OsrSessionVault(a,{key},{clock})
        assertTrue(vault.start("example@example.invalid","synthetic.cookie",clock.wall+900_000))
        set(a,"vault",vault);set(a,"loggedIn",true);set(a,"activityResumed",true);set(a,"userEmail","example@example.invalid")
        set(a,"reminderFetchedAt",System.currentTimeMillis());set(a,"active",giftSection())
        return vault
    }
    private val voucher="VOUCHER-SYNTHETIC-0123"
    private val pin="PIN-SYNTHETIC-0042"
    private fun detail()=JSONObject().put("id","fixture-card").put("brand","Synthetic").put("voucher_number",voucher)
        .put("voucher_pin",pin).put("balance",100).put("remaining_balance",50)
    private fun showGiftTable(a:MainActivity){
        val masked=JSONObject().put("id","fixture-card").put("brand","Synthetic")
            .put("voucher_number","•••• 0123").put("voucher_last4","0123").put("voucher_pin","Tap Edit to view").put("balance",100).put("remaining_balance",50)
        val data=JSONObject().put("ok",true).put("metrics",JSONArray()).put("tables",JSONObject().put("gift_cards",JSONArray().put(masked)))
        set(a,"fullDashboard",true);set(a,"cacheKey",call(a,"periodKey"));set(a,"dashboard",data)
        call(a,"showHome")
    }
    @Test fun tableRevealsExactlyOneFieldAndHidesOnBackground(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup();val a=controller.get()
        val vault=authorized(a)
        var calls=0
        set(a,"giftDetailRequest",{id:String->assertEquals("fixture-card",id);calls++;detail()})
        try{
            showGiftTable(a);drain(a);val root=get(a,"root") as View
            assertNull(byText(root,voucher));assertNull(byText(root,pin))
            assertEquals("•••• 0123",(byText(root,"•••• 0123") as TextView).text.toString())
            val voucherEye=byDesc(root,"View voucher number")!!
            assertTrue(voucherEye.isEnabled);assertTrue(voucherEye.performClick());drain(a)
            val exposed=byText(root,voucher) as TextView
            assertFalse(exposed.isTextSelectable);assertNull(byText(root,pin))
            assertTrue((a.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0)
            assertTrue(byDesc(root,"Hide voucher number")!!.performClick())
            assertEquals("•••• 0123",exposed.text.toString())
            assertTrue(byDesc(root,"View voucher PIN")!!.performClick());drain(a)
            val exposedPin=byText(root,pin) as TextView
            assertNull(byText(root,voucher));assertEquals(2,calls)
            controller.pause();shadowOf(Looper.getMainLooper()).idle()
            assertEquals("••••",exposedPin.text.toString());assertNull(get(a,"giftRevealTarget"))
            controller.resume()
            set(a,"cachedReadOnly",true);call(a,"display")
            assertFalse(byDesc(root,"View voucher number")!!.isEnabled);assertFalse(byDesc(root,"View voucher PIN")!!.isEnabled)
            assertEquals(2,calls)
        }finally{vault.clear();set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    private fun openForm(a:MainActivity,key:String?,record:JSONObject,copy:Boolean,checkBalance:Boolean=false):Dialog{
        MainActivity::class.java.declaredMethods.first{it.name=="form"&&it.parameterCount==8}.apply{isAccessible=true}
            .invoke(a,giftSection(),key,record,emptyList<JSONObject>(),emptyList<JSONObject>(),emptyList<JSONObject>(),copy,checkBalance)
        return (get(a,"sessionDialogs") as Set<*>).filterIsInstance<Dialog>().last{it.isShowing}
    }
    @Test fun addEditCopyEyesAreIndependentAndCopyIsBlocked(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup();val a=controller.get()
        val vault=authorized(a)
        try{
            showGiftTable(a)
            val record=detail()
            val dialog=openForm(a,"fixture-card",record,false)
            val decor=dialog.window!!.decorView
            val v=find(decor){it is OsrGiftSecretInput&&it.hint.toString()=="Enter Voucher Number"} as OsrGiftSecretInput
            val p=find(decor){it is OsrGiftSecretInput&&it.hint.toString()=="Enter PIN"} as OsrGiftSecretInput
            assertEquals(voucher,v.text.toString());assertEquals(pin,p.text.toString())
            assertNotNull(v.transformationMethod);assertNotNull(p.transformationMethod)
            val ve=byDesc(decor,"Show voucher number")!!;val pe=byDesc(decor,"Show voucher PIN")!!
            ve.performClick();assertNull(v.transformationMethod);assertNotNull(p.transformationMethod)
            pe.performClick();assertNull(p.transformationMethod)
            val clipboard=a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("fixture","prior clipboard value"))
            v.selectAll();assertTrue(v.onTextContextMenuItem(android.R.id.copy))
            assertEquals("prior clipboard value",clipboard.primaryClip!!.getItemAt(0).text.toString())
            assertEquals(voucher,v.text.toString());assertEquals(pin,p.text.toString())
            controller.pause();assertNotNull(v.transformationMethod);assertNotNull(p.transformationMethod)
            dialog.dismiss();shadowOf(Looper.getMainLooper()).idle()
            assertEquals("",v.text.toString());assertEquals("",p.text.toString());assertFalse(record.has("voucher_number"));assertFalse(record.has("voucher_pin"))
            controller.resume()
            for(copy in listOf(false,true)){
                val add=openForm(a,null,JSONObject().put("brand","Synthetic"),copy)
                val root=add.window!!.decorView
                assertNotNull(byDesc(root,"Show voucher number"));assertNotNull(byDesc(root,"Show voucher PIN"))
                val newVoucher=find(root){it is OsrGiftSecretInput&&it.hint.toString()=="Enter Voucher Number"} as OsrGiftSecretInput
                val newPin=find(root){it is OsrGiftSecretInput&&it.hint.toString()=="Enter PIN"} as OsrGiftSecretInput
                assertEquals("",newVoucher.text.toString());assertEquals("",newPin.text.toString())
                assertNotNull(newVoucher.transformationMethod);assertNotNull(newPin.transformationMethod)
                add.dismiss();shadowOf(Looper.getMainLooper()).idle()
            }
        }finally{vault.clear();set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    @Test fun manualBalanceGuideRequiresExplicitConfirmation(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup();val a=controller.get()
        val vault=authorized(a)
        try{
            showGiftTable(a)
            val form=openForm(a,"fixture-card",detail().put("brand","Flipkart"),false)
            val root=form.window!!.decorView
            val remaining=find(root){it is android.widget.EditText&&it.text.toString()=="50"} as android.widget.EditText
            assertTrue(byDesc(root,"Check remaining balance")!!.performClick())
            val guide=(get(a,"sessionDialogs") as Set<*>).filterIsInstance<android.app.AlertDialog>().last{it.isShowing}
            val decor=guide.window!!.decorView
            byText(decor,"Check on Flipkart")!!.performClick()
            val intent=shadowOf(a).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_VIEW,intent.action)
            assertEquals("https://www.flipkart.com/rv/egv",intent.data.toString())
            assertNull(intent.extras)
            val amount=find(decor){it is android.widget.EditText&&it.hint.toString()=="Balance shown (₹)"} as android.widget.EditText
            amount.setText("32.50")
            guide.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            assertTrue(guide.isShowing);assertEquals("50",remaining.text.toString())
            val agreed=byText(decor,"I confirmed this amount on the issuer site") as android.widget.CheckBox
            agreed.isChecked=true
            guide.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            assertFalse(guide.isShowing);assertEquals("32.50",remaining.text.toString())
            form.dismiss()
        }finally{vault.clear();set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    @Test fun officialRoutesAndReportedAmountAreStrict(){
        assertEquals(2,OsrGiftBalanceGuide.routes("Flipkart","").size)
        assertTrue(OsrGiftBalanceGuide.routes("https://malicious.invalid","").isEmpty())
        assertNull(OsrGiftBalanceGuide.reportedAmount("1.00",false))
        for(bad in listOf("-1","1e3","12.345","NaN","1234567890123"))assertNull(OsrGiftBalanceGuide.reportedAmount(bad,true))
        assertEquals("0",OsrGiftBalanceGuide.reportedAmount("0",true))
        assertEquals("32.50",OsrGiftBalanceGuide.reportedAmount("32.50",true))
    }

}
