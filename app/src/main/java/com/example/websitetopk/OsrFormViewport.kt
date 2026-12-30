package com.example.websitetopk

import android.app.Activity
import android.app.Dialog
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout

/**
 * Shared keyboard handling for every Add/Edit/Copy form.
 * The window is full-size and transparent; the rounded card is centered in the
 * unobscured area. Insets and visible display frame are intersected in absolute
 * screen coordinates, so a platform resize and manual IME insets never stack.
 */
internal class OsrFormViewport(
    private val activity:Activity,
    private val dialog:Dialog,
    private val overlay:FrameLayout,
    private val shell:LinearLayout,
    private val scroll:ScrollView,
    private val fields:LinearLayout,
    private val header:View,
    private val divider:View,
    private val footer:LinearLayout
) {
    private fun dp(v:Int)=(v*activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    private var attached=false
    private var measurePosted=false
    private var revealPosted=false
    private var focus:EditText?=null
    private var insets:WindowInsetsCompat?=null
    private var lastPlan:OsrFormGeometry.Plan?=null
    private var observer:ViewTreeObserver?=null

    private val measureTask=Runnable{
        measurePosted=false
        if(attached&&dialog.isShowing)measure()
    }
    private val revealTask=Runnable{
        revealPosted=false
        if(attached&&dialog.isShowing)reveal()
    }
    private val layoutListener=ViewTreeObserver.OnGlobalLayoutListener{scheduleMeasure()}
    private val focusLayoutListener=View.OnLayoutChangeListener{_,l,t,r,b,ol,ot,orr,ob->
        if(l!=ol||t!=ot||r!=orr||b!=ob)scheduleReveal()
    }
    private val scrollLayoutListener=View.OnLayoutChangeListener{_,l,t,r,b,ol,ot,orr,ob->
        if(r-l!=orr-ol||b-t!=ob-ot)scheduleReveal()
    }
    private val focusListener=ViewTreeObserver.OnGlobalFocusChangeListener{_,new->
        val editor=editorInFields(new)
        if(editor!==focus){
            focus?.removeOnLayoutChangeListener(focusLayoutListener)
            focus=editor
            editor?.addOnLayoutChangeListener(focusLayoutListener)
            scheduleReveal()
        }
    }

    fun prepareWindow(){
        dialog.window?.apply{
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or WindowManager.LayoutParams.FLAG_SECURE)
            setDimAmount(0.5f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            // Full-screen non-floating form dialogs receive IME insets reliably.
            // Legacy Android fits bars itself and reports its resized visible frame.
            WindowCompat.setDecorFitsSystemWindows(this,Build.VERSION.SDK_INT<30)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    fun attach(){
        if(attached)return
        attached=true
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        observer=overlay.viewTreeObserver.also{
            it.addOnGlobalLayoutListener(layoutListener)
            it.addOnGlobalFocusChangeListener(focusListener)
        }
        scroll.addOnLayoutChangeListener(scrollLayoutListener)
        ViewCompat.setOnApplyWindowInsetsListener(overlay){_,value->
            insets=value;scheduleMeasure();value
        }
        ViewCompat.requestApplyInsets(overlay)
        focus=editorInFields(dialog.currentFocus)
        focus?.addOnLayoutChangeListener(focusLayoutListener)
        scheduleMeasure();scheduleReveal()
    }

    private fun scheduleMeasure(){
        if(!attached||measurePosted)return
        measurePosted=true
        overlay.postOnAnimation(measureTask)
    }
    private fun scheduleReveal(){
        if(!attached||focus==null||revealPosted)return
        revealPosted=true
        scroll.postOnAnimation(revealTask)
    }
    private fun editorInFields(view:View?):EditText?{
        val edit=view as? EditText?:return null
        var parent=edit.parent
        while(parent!=null){
            if(parent===fields)return edit
            parent=parent.parent
        }
        return null
    }
    private fun Rect.bounds()=OsrFormGeometry.Bounds(left,top,right,bottom)
    private fun measure(){
        if(overlay.width<=0||overlay.height<=0)return
        val location=IntArray(2)
        overlay.getLocationOnScreen(location)
        val root=OsrFormGeometry.Bounds(location[0],location[1],location[0]+overlay.width,location[1]+overlay.height)
        val frame=Rect().also{overlay.getWindowVisibleDisplayFrame(it)}.bounds()
        // The full window metrics include all system bars and are independent of
        // the current measured content. Combined inset types use max, not sum.
        val windowBounds=if(Build.VERSION.SDK_INT>=30)activity.windowManager.currentWindowMetrics.bounds.bounds() else null
        val applied=if(Build.VERSION.SDK_INT>=30)(ViewCompat.getRootWindowInsets(overlay)?:insets)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
        ) else null
        val occlusion=applied?.let{OsrFormGeometry.Edges(it.left,it.top,it.right,it.bottom)}?:OsrFormGeometry.Edges()
        val plan=OsrFormGeometry.plan(root,frame,windowBounds,occlusion,activity.resources.displayMetrics.density)?:return
        if(plan==lastPlan)return
        lastPlan=plan
        if(header.visibility!=(if(plan.hideHeader)View.GONE else View.VISIBLE))header.visibility=if(plan.hideHeader)View.GONE else View.VISIBLE
        placeFooter(plan.inlineFooter)
        val p=shell.layoutParams as FrameLayout.LayoutParams
        p.gravity=Gravity.TOP or Gravity.LEFT;p.width=plan.width;p.height=plan.height
        p.leftMargin=plan.left;p.topMargin=plan.top;p.rightMargin=0;p.bottomMargin=0
        if(shell.alpha==0f)shell.doOnNextLayout{it.alpha=1f}
        shell.layoutParams=p
        // A second reveal is scheduled by the ScrollView's actual layout-size
        // change, after the new card height has reached its children.
        scheduleReveal()
    }
    private fun placeFooter(inline:Boolean){
        val parent=if(inline)fields else shell
        if(footer.parent===parent)return
        (divider.parent as? ViewGroup)?.removeView(divider)
        (footer.parent as? ViewGroup)?.removeView(footer)
        parent.addView(divider,LinearLayout.LayoutParams(-1,dp(1)))
        parent.addView(footer,LinearLayout.LayoutParams(-1,-2))
    }
    private fun reveal(){
        val editor=focus?.takeIf{it.hasFocus()&&it.isShown&&editorInFields(it)!=null}?:return
        if(scroll.height<=0||editor.height<=0)return
        val rect=Rect()
        editor.getFocusedRect(rect)
        val range=OsrFormGeometry.revealRange(editor.height,scroll.height,rect.top,rect.bottom,dp(8))
        editor.requestRectangleOnScreen(Rect(0,range.top,editor.width,range.bottom),true)
    }

    fun close(){
        if(!attached)return
        attached=false
        overlay.removeCallbacks(measureTask);scroll.removeCallbacks(revealTask)
        focus?.removeOnLayoutChangeListener(focusLayoutListener);focus=null
        scroll.removeOnLayoutChangeListener(scrollLayoutListener)
        observer?.takeIf{it.isAlive}?.let{
            it.removeOnGlobalLayoutListener(layoutListener);it.removeOnGlobalFocusChangeListener(focusListener)
        }
        observer=null
        ViewCompat.setOnApplyWindowInsetsListener(overlay,null)
    }
}
