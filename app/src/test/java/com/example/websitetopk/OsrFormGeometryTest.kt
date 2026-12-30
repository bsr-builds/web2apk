package com.example.websitetopk

import org.junit.Assert.*
import org.junit.Test

class OsrFormGeometryTest {
    private fun b(l:Int,t:Int,r:Int,bt:Int)=OsrFormGeometry.Bounds(l,t,r,bt)
    private val screen=b(0,0,400,800)
    @Test fun hiddenKeyboardRespectsBarsAndCentersCard() {
        val plan=OsrFormGeometry.plan(screen,b(0,24,400,776),screen,OsrFormGeometry.Edges(top=24,bottom=24),1f)!!
        assertEquals(376,plan.width);assertEquals(676,plan.height)
        assertEquals(12,plan.left);assertEquals(62,plan.top)
        assertFalse(plan.hideHeader);assertFalse(plan.inlineFooter)
    }
    @Test fun dockedKeyboardBoundsDoNotDoubleSubtractAlreadyResizedRoot() {
        val frame=b(0,24,400,450)
        val ime=OsrFormGeometry.Edges(top=24,bottom=350)
        val full=OsrFormGeometry.plan(screen,frame,screen,ime,1f)!!
        val resized=OsrFormGeometry.plan(frame,frame,screen,ime,1f)!!
        assertEquals(full.height,resized.height)
        assertEquals(full.top,24+resized.top)
        assertTrue(full.top+full.height<=450)
        assertEquals(383,full.height)
    }
    @Test fun legacyVisibleFrameHandlesResizeAndKeyboardClose() {
        val keyboard=b(0,24,400,350)
        val opened=OsrFormGeometry.plan(keyboard,keyboard,null,OsrFormGeometry.Edges(),1f)!!
        val closed=OsrFormGeometry.plan(screen,b(0,24,400,776),null,OsrFormGeometry.Edges(),1f)!!
        assertTrue(opened.height<closed.height)
        assertTrue(opened.top+opened.height<=keyboard.height)
        assertEquals(closed,OsrFormGeometry.plan(screen,b(0,24,400,776),null,OsrFormGeometry.Edges(),1f))
    }
    @Test fun landscapeCutoutAndShortKeyboardKeepControlsScrollable() {
        val landscape=b(20,40,820,400)
        val plan=OsrFormGeometry.plan(landscape,b(44,64,808,180),landscape,OsrFormGeometry.Edges(left=24,top=24,right=12,bottom=220),1f)!!
        assertEquals(620,plan.width);assertEquals(108,plan.height)
        assertTrue(plan.hideHeader);assertTrue(plan.inlineFooter)
        assertTrue(landscape.top+plan.top+plan.height<=180)
        assertTrue(landscape.left+plan.left>=44)
    }
    @Test fun missingFrameAndInsetsFallBackWithoutInvalidDimensions() {
        assertNull(OsrFormGeometry.plan(b(0,0,0,0),null,null,OsrFormGeometry.Edges(),1f))
        val p=OsrFormGeometry.plan(b(10,20,410,820),b(0,0,0,0),null,OsrFormGeometry.Edges(),1f)!!
        assertEquals(720,p.height);assertEquals(40,p.top)
    }
    @Test fun simpleFieldAndTallMemoRevealCaretWithoutCumulativeMargin() {
        assertEquals(OsrFormGeometry.VerticalRange(-8,54),OsrFormGeometry.revealRange(46,180,10,24,8))
        val memo=OsrFormGeometry.revealRange(500,130,380,416,8)
        assertEquals(OsrFormGeometry.VerticalRange(372,424),memo)
        assertEquals(memo,OsrFormGeometry.revealRange(500,130,380,416,8))
        val huge=OsrFormGeometry.revealRange(500,110,20,480,8)
        assertTrue(huge.bottom-huge.top<=110)
    }
}
