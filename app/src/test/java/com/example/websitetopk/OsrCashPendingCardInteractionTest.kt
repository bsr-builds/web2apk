package com.example.websitetopk

import android.app.Dialog
import android.widget.Spinner
import org.robolectric.shadows.ShadowDialog
import java.math.BigDecimal
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import javax.crypto.spec.SecretKeySpec
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutorService
import org.robolectric.annotation.Config

/** Drives the actual created native statistical cards over a synthetic API snapshot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class OsrCashPendingCardInteractionTest {
    private fun field(a:MainActivity,name:String)=MainActivity::class.java.getDeclaredField(name).apply{isAccessible=true}
    private fun set(a:MainActivity,name:String,value:Any?)=field(a,name).set(a,value)
    private fun get(a:MainActivity,name:String)=field(a,name).get(a)
    private fun call(a:MainActivity,name:String):Any?=MainActivity::class.java.getDeclaredMethod(name).apply{isAccessible=true}.invoke(a)
    private fun drain(a:MainActivity){(get(a,"executor") as ExecutorService).submit{}.get(10,TimeUnit.SECONDS);shadowOf(Looper.getMainLooper()).idle()}
    private fun find(v:View,predicate:(View)->Boolean):View?{
        if(predicate(v))return v
        if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i),predicate)?.let{return it}
        return null
    }
    private fun row(id:String,flag:Boolean)=JSONObject().put("order_number",id).put("order_date","2026-12-10")
        .put("platform","Example").put("sell",100).put("cash_received",20).put("to_supply","Supplier")
        .put("is_delivered",1).put("cash_pending_filter",flag)
    @Suppress("UNCHECKED_CAST")
    private fun visible(a:MainActivity)=(get(a,"visibleRows") as List<JSONObject>).map{it.getString("order_number")}.toSet()
    @Test fun cardClickReplacesCustomFilterKeepsSearchAndNeverTogglesOff(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        val a=controller.get()
        drain(a)
        try{
            // No real authorization or network: only a synthetic already-loaded UI snapshot.
            set(a,"activityResumed",false);set(a,"loggedIn",true);set(a,"reminderFetchedAt",System.currentTimeMillis())
            set(a,"fullDashboard",true);set(a,"cacheKey",call(a,"periodKey"))
            val data=JSONObject().put("ok",true).put("metrics",JSONArray().put(JSONObject().put("label","Cash Pending").put("value",160).put("kind","money").put("filter","cash")).put(JSONObject().put("label","Total Orders").put("value",3).put("kind","count").put("filter","all")))
                .put("tables",JSONObject().put("orders",JSONArray().put(row("match-A",true)).put(row("match-B",false)).put(row("other-C",true))))
            set(a,"dashboard",data);set(a,"statusFilter","pending")
            val custom=get(a,"tableFilters") as MutableMap<String,OsrTableFilters.State>
            custom["orders"]=OsrTableFilters.State(selections=linkedMapOf("platform" to mutableSetOf("Not present")))
            call(a,"showHome")
            val search=get(a,"search") as EditText
            search.setText("match")
            assertTrue(visible(a).isEmpty())
            val root=get(a,"root") as View
            val cash=find(root){it.contentDescription?.toString()?.startsWith("Cash Pending,")==true}!!
            assertTrue(cash.isClickable)
            assertTrue(cash.performClick())
            assertEquals(setOf("match-A"),visible(a))
            assertEquals("cash",get(a,"statusFilter"))
            assertEquals("match",search.text.toString())
            assertEquals(0,custom["orders"]?.count()?:0)
            val chips=get(a,"statusChips") as Map<String,Button>
            assertTrue(chips.getValue("cash").isSelected)
            cash.performClick();assertEquals(setOf("match-A"),visible(a))
            search.setText("missing");cash.performClick();assertTrue(visible(a).isEmpty())
            val all=find(root){it.contentDescription?.toString()?.startsWith("Total Orders,")==true}!!
            assertTrue(all.performClick())
            assertEquals(setOf("match-A","match-B","other-C"),visible(a))
            assertEquals("",search.text.toString())
            assertTrue(chips.getValue("").isSelected)
        }finally{set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    private fun fixture(vararg items:JSONObject)=JSONObject().put("ok",true)
        .put("metrics",JSONArray().put(JSONObject().put("label","Cash Pending").put("value",80).put("kind","money").put("filter","cash"))
            .put(JSONObject().put("label","Total Orders").put("value",items.size).put("kind","count").put("filter","all")))
        .put("tables",JSONObject().put("orders",JSONArray(items.toList())))
    @Test fun restoredReadOnlyRowsThenManualAndPullRefreshRetainFilter(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup();val a=controller.get()
        drain(a);set(a,"activityResumed",false);set(a,"loggedIn",true);set(a,"reminderFetchedAt",System.currentTimeMillis())
        val initial=fixture(row("saved-match",true),row("saved-other",false))
        val fresh=fixture(row("fresh-match",true),row("fresh-other",false))
        val key=call(a,"periodKey") as String
        val cached=JSONObject().put("section","orders").put("scope",key).put("saved",System.currentTimeMillis()).put("dashboard",initial)
        var gate=CountDownLatch(1)
        var entered=CountDownLatch(1)
        var answer=fresh
        var fail=false
        set(a,"dashboardRequest",{_:String,_:Int,_:Boolean,_:Int->
            entered.countDown();check(gate.await(10,TimeUnit.SECONDS));if(fail)throw java.io.IOException("Synthetic network failure");answer
        })
        try{
            // Exercise actual restore rendering after a validated snapshot is supplied.
            MainActivity::class.java.getDeclaredMethod("restoreDashboardCache",JSONObject::class.java).apply{isAccessible=true}.invoke(a,cached)
            call(a,"showHome");assertTrue(entered.await(10,TimeUnit.SECONDS))
            assertTrue(get(a,"cachedReadOnly") as Boolean)
            assertEquals(setOf("saved-match","saved-other"),visible(a))
            assertFalse((get(a,"add") as Button).isEnabled)
            val root=get(a,"root") as View
            val cash=find(root){it.contentDescription?.toString()?.startsWith("Cash Pending,")==true}!!
            cash.performClick();cash.performClick();assertEquals(setOf("saved-match"),visible(a))
            gate.countDown();drain(a)
            assertEquals(setOf("fresh-match"),visible(a));assertFalse(get(a,"cachedReadOnly") as Boolean)
            assertTrue((get(a,"add") as Button).isEnabled)

            gate=CountDownLatch(1);entered=CountDownLatch(1);answer=fixture(row("updated-match",true))
            val refresh=get(a,"refresh") as Button;refresh.performClick()
            assertTrue(entered.await(10,TimeUnit.SECONDS));assertEquals(setOf("fresh-match"),visible(a))
            assertTrue(get(a,"cachedReadOnly") as Boolean);assertFalse((get(a,"add") as Button).isEnabled)
            assertFalse((get(a,"tablePdfButton") as View).isEnabled)
            gate.countDown();drain(a);assertEquals(setOf("updated-match"),visible(a))

            gate=CountDownLatch(1);entered=CountDownLatch(1);fail=true
            // Exercise the real pull-to-refresh callback (the same callback invoked on gesture completion).
            val scroll=get(a,"homeScroll") as OsrRefreshScrollView
            val pull=OsrRefreshScrollView::class.java.getDeclaredField("onRefresh").apply{isAccessible=true}.get(scroll) as Function0<*>
            pull.invoke();assertTrue(entered.await(10,TimeUnit.SECONDS))
            assertEquals(setOf("updated-match"),visible(a));assertTrue(get(a,"cachedReadOnly") as Boolean)
            gate.countDown();drain(a);assertEquals(setOf("updated-match"),visible(a))
            assertTrue(get(a,"cachedReadOnly") as Boolean);assertTrue(get(a,"loadError") as Boolean)
            assertFalse((get(a,"add") as Button).isEnabled)

            // New period cannot display an old period's rows while the new request is pending.
            gate=CountDownLatch(1);entered=CountDownLatch(1);fail=false;answer=fixture()
            set(a,"monthly",true);call(a,"loadSection");assertTrue(entered.await(10,TimeUnit.SECONDS))
            assertTrue(visible(a).isEmpty());assertFalse(get(a,"cachedReadOnly") as Boolean)
            gate.countDown();drain(a);assertTrue(visible(a).isEmpty())
            // Even an authoritative zero-row snapshot remains a zero-row read-only snapshot on refresh.
            gate=CountDownLatch(1);entered=CountDownLatch(1)
            refresh.performClick();assertTrue(entered.await(10,TimeUnit.SECONDS))
            assertTrue(visible(a).isEmpty());assertTrue(get(a,"cachedReadOnly") as Boolean)
            gate.countDown();drain(a)
        }finally{gate.countDown();set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
    @Test fun encryptedVaultReopenValidationExpiryAndAccountSwitch(){
        val ctx=RuntimeEnvironment.getApplication()
        val testKey=SecretKeySpec(ByteArray(32){(it+1).toByte()},"AES")
        val keyThreads=ConcurrentLinkedQueue<String>()
        var stamp=OsrIdlePolicy.Stamp(1_800_000_000_000L,1_000_000L,12)
        fun create()=OsrSessionVault(ctx,{keyThreads.add(Thread.currentThread().name);testKey},{stamp})
        val original=create()
        assertTrue(original.start("example1@example.invalid","synthetic.cookie.one",stamp.wall+900_000L))
        original.cacheDashboard("orders/2026/0","orders",fixture(row("saved-A",true)))
        assertNotNull(original.cachedDashboard())
        val sessionFile=File(ctx.noBackupFilesDir,"osr-session-v1")
        val cacheFile=File(ctx.noBackupFilesDir,"osr-dashboard-v1")
        assertFalse(String(sessionFile.readBytes(),Charsets.UTF_8).contains("synthetic.cookie.one"))
        assertFalse(String(cacheFile.readBytes(),Charsets.UTF_8).contains("saved-A"))
        stamp=stamp.copy(wall=stamp.wall+300_000L,elapsed=stamp.elapsed+300_000L)
        assertTrue(original.touch());original.close()
        val reopened=create();val saved=reopened.restore()!!
        assertEquals("example1@example.invalid",saved.email)
        // Cache remains private until server validation. A retryable network failure
        // deliberately never confirms this session.
        assertNull(reopened.cachedDashboard())
        assertTrue(reopened.confirmValidation())
        val snapshot=reopened.cachedDashboard()!!
        assertEquals("saved-A",snapshot.getJSONObject("dashboard").getJSONObject("tables").getJSONArray("orders").getJSONObject(0).getString("order_number"))
        assertTrue(reopened.remaining()>0)
        // A 401/logout-style clear revokes the non-secret marker synchronously even with pending writes.
        stamp=stamp.copy(wall=stamp.wall+1000L,elapsed=stamp.elapsed+1000L)
        assertTrue(reopened.touch());reopened.clear();reopened.close()
        val afterUnauthorized=create();assertNull(afterUnauthorized.restore());assertNull(afterUnauthorized.cachedDashboard())
        assertTrue(afterUnauthorized.start("example2@example.invalid","synthetic.cookie.two",stamp.wall+900_000L))
        assertNull(afterUnauthorized.cachedDashboard())
        afterUnauthorized.cacheDashboard("orders/2026/0","orders",fixture(row("fresh-B",false)))
        afterUnauthorized.close()
        stamp=stamp.copy(wall=stamp.wall+900_000L,elapsed=stamp.elapsed+900_000L)
        val expired=create();assertNull(expired.restore());assertFalse(expired.confirmValidation());assertNull(expired.cachedDashboard())
        expired.close()
        // Equivalent to a StrictMode boundary assertion: all actual key work runs only
        // on the dedicated background vault worker, never the calling UI/test thread.
        assertTrue(keyThreads.isNotEmpty())
        assertTrue(keyThreads.all{it=="OSR-vault-io"})
    }
    @Test fun snapshotExcludesSensitiveFieldsAndMasksLongNumbers(){
        val row=JSONObject().put("order_number","1234567890123456").put("purchase",10)
            .put("card_number","4111111111111111").put("account_number","1234567890123456")
            .put("memo","secret").put("files",JSONArray().put("https://example.invalid/private"))
            .put("cash_pending_filter",true)
        val data=OsrCachedDashboard.sanitized("orders",JSONArray(),JSONArray().put(row))!!
        val item=data.getJSONObject("tables").getJSONArray("orders").getJSONObject(0)
        assertEquals("••••3456",item.getString("order_number"))
        assertEquals(10,item.getInt("purchase"));assertTrue(item.getBoolean("cash_pending_filter"))
        for(k in listOf("card_number","account_number","memo","files"))assertFalse(item.has(k))
    }
    private fun desc(v:View,label:String)=find(v){it.contentDescription?.toString()==label}!!
    private fun receiptFixture()=JSONObject().put("ok",true)
        .put("suppliers",JSONArray().put(JSONObject().put("name","Synthetic Supplier").put("pending_cash","100.00").put("order_count",2).put("latest_date","2024-04-02")))
        .put("bank_accounts",JSONArray().put(JSONObject().put("label","Demo Bank - Demo Holder (••••1234)").put("value","Demo Bank 1234"))
            .put(JSONObject().put("label","Test 1234567890123456").put("value","Unsafe 1234567890123456")))
        .put("credit_cards",JSONArray().put(JSONObject().put("label","Demo Credit (••••9876)").put("value","Demo Credit 9876")))
    private fun dashboard()=JSONObject().put("ok",true).put("metrics",JSONArray().put(JSONObject().put("label","Cash Pending").put("value",100).put("kind","money").put("filter","cash")))
        .put("tables",JSONObject().put("orders",JSONArray().put(JSONObject().put("order_number","FAKE").put("order_date","2026-12-10").put("platform","Synthetic").put("sell",100).put("cash_received",0).put("to_supply","Synthetic Supplier").put("is_delivered",1).put("cash_pending_filter",true))))
    @Test fun modelRejectsSurplusUnknownDateAndUnmaskedOptions(){
        val data=OsrCashReceipt.options(receiptFixture())
        assertEquals(1,data.banks.size)
        assertEquals(1,data.cards.size)
        val supplier=data.suppliers.single()
        val receipt=OsrCashReceipt.submission(supplier,"25.50","2024-04-03","2024-04-03","UPI",data.banks.single())
        assertEquals(BigDecimal("25.50"),receipt.amount)
        assertEquals("UPI | Demo Bank 1234",receipt.tag)
        assertEquals(receipt.requestId,receipt.toJson().getString("request_id"))
        for(amount in listOf("100.01","0","-1","NaN","1.001"))assertThrows(IllegalArgumentException::class.java){
            OsrCashReceipt.submission(supplier,amount,"2024-04-03","2024-04-03","Cash",null)
        }
        assertThrows(IllegalArgumentException::class.java){OsrCashReceipt.submission(supplier,"1","2024-02-30","2024-04-03","Cash",null)}
        assertThrows(IllegalArgumentException::class.java){OsrCashReceipt.submission(supplier,"1","2024-04-04","2024-04-03","CC Bill",data.cards.single())}
        assertThrows(IllegalArgumentException::class.java){OsrCashReceipt.submission(supplier,"1","2024-04-03","2024-04-03","CC Bill",null)}
        val history=JSONObject().put("cash_received",20).put("cash_in_as_date",JSONArray().put("2024-03-15").put("2024-04-02"))
        assertTrue(OsrCashReceipt.preservesHistory(history,"20.00","2024-04-02"))
        assertFalse(OsrCashReceipt.preservesHistory(history,"21","2024-04-02"))
        assertFalse(OsrCashReceipt.preservesHistory(history,"20","2024-04-03"))
    }
    @Test fun pencilOpensReceiptModalRetriesSameRequestAndRefreshes(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        val a=controller.get();drain(a)
        set(a,"activityResumed",false);set(a,"loggedIn",true);set(a,"reminderFetchedAt",System.currentTimeMillis())
        set(a,"fullDashboard",true);set(a,"cacheKey",call(a,"periodKey"));set(a,"dashboard",dashboard())
        var requests=0;var refreshed=0
        val submitted=mutableListOf<OsrCashReceipt.Submission>()
        set(a,"cashReceiptRequest",{_:Any->requests++;receiptFixture()})
        set(a,"cashReceiptSubmit",{_:Any,receipt:OsrCashReceipt.Submission->
            submitted.add(receipt)
            if(submitted.size==1)throw java.io.IOException("Synthetic response lost")
            JSONObject().put("ok",true).put("updated",JSONArray().put("FAKE"))
        })
        set(a,"dashboardRequest",{_:String,_:Int,_:Boolean,_:Int->refreshed++;dashboard()})
        try{
            call(a,"showHome")
            val root=get(a,"root") as View
            val cash=find(root){it.contentDescription?.toString()?.startsWith("Cash Pending,")==true}!!
            assertTrue(cash.performClick());assertEquals("cash",get(a,"statusFilter"))
            val edit=desc(root,"Edit Cash Pending")
            assertTrue(edit.performClick());drain(a)
            assertEquals(1,requests)
            val form=ShadowDialog.getLatestDialog() as Dialog
            assertTrue(form.isShowing)
            val content=form.window!!.decorView
            val supplier=desc(content,"Cash supplier") as Spinner
            supplier.setSelection(1)
            val amount=desc(content,"Cash received amount") as EditText
            amount.setText("25.50")
            val tag=desc(content,"Cash receipt tag") as Spinner
            tag.setSelection(2) // UPI, after optional empty entry.
            shadowOf(Looper.getMainLooper()).idle()
            val bank=desc(content,"Cash receipt bank account") as Spinner
            bank.setSelection(1)
            shadowOf(Looper.getMainLooper()).idle()
            val save=desc(content,"Update Cash")
            assertTrue(save.performClick());save.performClick();drain(a)
            assertEquals(1,submitted.size);assertEquals("UPI | Demo Bank 1234",submitted.single().tag)
            assertFalse(amount.isEnabled);assertTrue(form.isShowing)
            assertTrue(save.performClick());drain(a);drain(a)
            assertEquals(2,submitted.size);assertEquals(submitted[0],submitted[1])
            assertFalse(form.isShowing);assertTrue(refreshed>=1)
            assertEquals("cash",get(a,"statusFilter"))
        }finally{set(a,"loggedIn",false);controller.pause().stop().destroy()}
    }
}
