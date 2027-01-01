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
    private val pin="98765432"
    private fun detail()=JSONObject().put("id","fixture-card").put("brand","Synthetic").put("voucher_number",voucher)
        .put("voucher_pin",pin).put("balance",100).put("remaining_balance",50)
    private fun showGiftTable(a:MainActivity,pinSuffix:String="5432"){
        val masked=JSONObject().put("id","fixture-card").put("brand","Synthetic")
            .put("voucher_number","•••• 0123").put("voucher_last4","0123").put("voucher_pin","Tap Edit to view").put("voucher_pin_last4",pinSuffix).put("balance",100).put("remaining_balance",50)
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
            assertNotNull(byText(root,"•••• 0123"));assertNotNull(byText(root,"•••• 5432"))
            val voucherEye=byDesc(root,"View voucher number")!!
            assertTrue(voucherEye.isEnabled);assertTrue(voucherEye.parent is ViewGroup)
            val closed=(voucherEye.parent as ViewGroup).getChildAt(0) as TextView
            assertEquals(View.VISIBLE,closed.visibility);assertEquals("•••• 0123",closed.text.toString())
            val layout=closed.layoutParams as android.widget.LinearLayout.LayoutParams
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT,layout.width);assertEquals(0f,layout.weight,0f)
            assertEquals(Math.round(3*a.resources.displayMetrics.density),closed.paddingRight)
            assertEquals(android.graphics.Color.TRANSPARENT,(voucherEye.background as android.graphics.drawable.ColorDrawable).color)
            assertEquals(Math.round(20*a.resources.displayMetrics.density),voucherEye.paddingRight)
            assertEquals(Math.round(15*a.resources.displayMetrics.density),(voucherEye as android.widget.ImageButton).drawable.intrinsicWidth)
            assertEquals(Math.round(48*a.resources.displayMetrics.density),voucherEye.layoutParams.width)
            assertTrue(voucherEye.performClick());drain(a)
            val exposed=byText(root,voucher) as TextView
            assertEquals(View.VISIBLE,exposed.visibility);assertFalse(exposed.isTextSelectable);assertNull(byText(root,pin))
            assertTrue((a.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0)
            assertTrue(byDesc(root,"Hide voucher number")!!.performClick())
            assertEquals("•••• 0123",exposed.text.toString());assertEquals(View.VISIBLE,exposed.visibility)
            assertTrue(byDesc(root,"View voucher PIN")!!.performClick());drain(a)
            val exposedPin=byText(root,pin) as TextView
            assertNull(byText(root,voucher));assertEquals(2,calls)
            controller.pause();shadowOf(Looper.getMainLooper()).idle()
            assertEquals("•••• 5432",exposedPin.text.toString());assertEquals(View.VISIBLE,exposedPin.visibility);assertNull(get(a,"giftRevealTarget"))
            controller.resume();drain(a)
            assertTrue(byDesc(root,"View voucher number")!!.performClick());drain(a)
            val beforeRefresh=byText(root,voucher) as TextView
            call(a,"display");assertEquals("•••• 0123",beforeRefresh.text.toString());assertEquals(View.VISIBLE,beforeRefresh.visibility)
            assertNull(byText(root,voucher));assertNotNull(byText(root,"•••• 0123"))
            set(a,"cachedReadOnly",true);call(a,"display")
            assertFalse(byDesc(root,"View voucher number")!!.isEnabled);assertFalse(byDesc(root,"View voucher PIN")!!.isEnabled)
            assertEquals(3,calls)
        }finally{vault.clear();set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    @Test fun shortPinIsEyeOnlyAndNotCached(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup();val a=controller.get()
        val vault=authorized(a)
        try{
            showGiftTable(a,"");drain(a);val root=get(a,"root") as View
            val eye=byDesc(root,"View voucher PIN")!!
            val closed=(eye.parent as ViewGroup).getChildAt(0) as TextView
            assertEquals(View.GONE,closed.visibility);assertEquals("",closed.text.toString())
            set(a,"giftDetailRequest",{id:String->assertEquals("fixture-card",id);detail().put("voucher_pin","1234")})
            assertTrue(eye.performClick());drain(a)
            assertEquals("1234",closed.text.toString())
            byDesc(root,"Hide voucher PIN")!!.performClick()
            assertEquals("",closed.text.toString());assertEquals(View.GONE,closed.visibility)
            val input=JSONArray().put(detail().put("voucher_last4","0123").put("voucher_pin_last4","5432"))
            val safe=OsrCachedDashboard.sanitized("gift_cards",JSONArray(),input)!!.getJSONObject("tables").getJSONArray("gift_cards").getJSONObject(0)
            for(field in listOf("voucher_number","voucher_pin","voucher_last4","voucher_pin_last4"))assertFalse(safe.has(field))
        }finally{vault.clear();set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    private fun openForm(a:MainActivity,key:String?,record:JSONObject,copy:Boolean):Dialog{
        MainActivity::class.java.declaredMethods.first{it.name=="form"&&it.parameterCount==7}.apply{isAccessible=true}
            .invoke(a,giftSection(),key,record,emptyList<JSONObject>(),emptyList<JSONObject>(),emptyList<JSONObject>(),copy)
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
    @Test fun monthlyCreditStatementPickerAndYearlyList(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup();val a=controller.get()
        val vault=authorized(a)
        try{
            val sectionField=Class.forName("com.example.websitetopk.MainActivityKt").getDeclaredField("sections").apply{isAccessible=true}
            val section=(sectionField.get(null) as List<*>)[5]!!
            set(a,"active",section);set(a,"monthly",false);set(a,"chosenYear",0);set(a,"chosenMonth",0)
            val fy=MainActivity::class.java.getDeclaredMethod("periodYear").apply{isAccessible=true}.invoke(a) as Int
            val iso=OsrCreditStatements.iso(fy,4)
            val statement=JSONObject().put("month",iso).put("name","fixture-statement.pdf").put("link","https://drive.google.com/open?id=fixtureFileId")
            val record=JSONObject().put("id","42").put("bank_name","Fixture bank").put("holder_name","Fixture person").put("card_number","4321").put("card_status","Active")
                .put("statement",JSONArray().put(statement))
            val data=JSONObject().put("ok",true).put("metrics",JSONArray()).put("tables",JSONObject().put("credit_cards",JSONArray().put(record)))
            set(a,"fullDashboard",true);set(a,"cacheKey",call(a,"periodKey"));set(a,"dashboard",data)
            call(a,"showHome");val root=get(a,"root") as View
            assertNotNull(byText(root,"Statement"));assertNotNull(byDesc(root,"Edit Credit Card"));assertNull(byText(root,"Edit"))
            val summary=find(root){it is TextView&&it.text.toString().matches(Regex("1 / [0-9]+ months"))}!!
            summary.performClick()
            val list=(get(a,"sessionDialogs") as Set<*>).filterIsInstance<Dialog>().last{it.isShowing}
            assertNotNull(byText(list.window!!.decorView,OsrCreditStatements.label(iso)))
            assertNotNull(byDesc(list.window!!.decorView,"View statement "+OsrCreditStatements.label(iso)))
            list.dismiss()
            set(a,"monthly",true);set(a,"chosenMonth",0)
            fun creditForm(key:String?,rec:JSONObject):Dialog{
                MainActivity::class.java.declaredMethods.first{it.name=="form"&&it.parameterCount==7}.apply{isAccessible=true}
                    .invoke(a,section,key,rec,emptyList<JSONObject>(),emptyList<JSONObject>(),emptyList<JSONObject>(),false)
                return (get(a,"sessionDialogs") as Set<*>).filterIsInstance<Dialog>().last{it.isShowing}
            }
            val addForm=creditForm(null,JSONObject())
            val picker=byDesc(addForm.window!!.decorView,"Choose credit card statement PDF")!!
            assertTrue(picker.isEnabled)
            picker.performClick()
            val intent=shadowOf(a).nextStartedActivityForResult.intent
            assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT,intent.action)
            assertEquals("application/pdf",intent.type)
            assertFalse(intent.getBooleanExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE,false))
            addForm.dismiss()
            val editForm=creditForm("42",JSONObject(record.toString()).put("statements",JSONArray().put(statement)))
            assertFalse(byDesc(editForm.window!!.decorView,"Choose credit card statement PDF")!!.isEnabled)
            assertNotNull(byText(editForm.window!!.decorView,"Statement uploaded"))
            editForm.dismiss()
        }finally{vault.clear();set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    @Test fun fiscalStatementMonthsAreCanonical(){
        assertEquals("2026-04",OsrCreditStatements.iso(2026,4))
        assertEquals("2027-01",OsrCreditStatements.iso(2026,1))
        assertEquals("January 2027",OsrCreditStatements.label("2027-01"))
        for(invalid in listOf("2026-00","2026-13","2026-1","2026-04-01","../2026-04"))assertFalse(OsrCreditStatements.validMonth(invalid))
    }

}
