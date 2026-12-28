package com.example.websitetopk

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ScrollView
import kotlin.math.abs

/** Recognizes a downward vertical pull beginning at the top, never a horizontal table swipe. */
internal class OsrRefreshScrollView(
    context:Context,
    private val canRefresh:()->Boolean,
    private val onPull:(Float)->Unit,
    private val onRefresh:()->Unit
):ScrollView(context){
    private val threshold=80f*resources.displayMetrics.density
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private var eligible=false
    private var dragging=false
    private var startX=0f
    private var startY=0f
    private var distance=0f
    override fun dispatchTouchEvent(event:MotionEvent):Boolean{
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{
                eligible=!canScrollVertically(-1)&&canRefresh()
                dragging=false;distance=0f;startX=event.x;startY=event.y
                return super.dispatchTouchEvent(event)
            }
            MotionEvent.ACTION_POINTER_DOWN->{
                eligible=false
                if(dragging){distance=0f;onPull(0f);return true}
            }
            MotionEvent.ACTION_MOVE->{
                if(eligible&&event.pointerCount==1){
                    val dx=event.x-startX;val dy=event.y-startY
                    if(!dragging){
                        if(dy < -slop||abs(dx)>slop&&abs(dx)>abs(dy)){eligible=false}
                        else if(dy>slop&&dy>abs(dx)*1.5f&&canRefresh()&&!canScrollVertically(-1)){
                            dragging=true
                            val cancel=MotionEvent.obtain(event);cancel.action=MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel);cancel.recycle()
                        }
                    }
                    if(dragging){distance=dy.coerceAtLeast(0f);onPull((distance/threshold).coerceIn(0f,1f));return true}
                }
                if(dragging)return true
            }
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                if(dragging){
                    val refresh=event.actionMasked==MotionEvent.ACTION_UP&&eligible&&distance>=threshold&&canRefresh()
                    dragging=false;eligible=false;distance=0f;onPull(0f)
                    if(refresh)onRefresh()
                    return true
                }
                eligible=false
            }
        }
        return super.dispatchTouchEvent(event)
    }
}
