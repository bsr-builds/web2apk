package com.example.websitetopk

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
import org.robolectric.annotation.Config

/** Drives the actual created native statistical cards over a synthetic API snapshot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class OsrCashPendingCardInteractionTest {
    private fun field(a:MainActivity,name:String)=MainActivity::class.java.getDeclaredField(name).apply{isAccessible=true}
    private fun set(a:MainActivity,name:String,value:Any?)=field(a,name).set(a,value)
    private fun get(a:MainActivity,name:String)=field(a,name).get(a)
    private fun call(a:MainActivity,name:String):Any?=MainActivity::class.java.getDeclaredMethod(name).apply{isAccessible=true}.invoke(a)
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
}
