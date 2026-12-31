package com.example.websitetopk

import org.junit.Assert.*
import org.junit.Test

class OsrIdlePolicyTest {
    private val last=OsrIdlePolicy.Stamp(1_800_000_000_000L,1_000_000L,42)
    private fun now(delta:Long)=last.copy(wall=last.wall+delta,elapsed=last.elapsed+delta)
    @Test fun reopenBeforeDeadline(){assertEquals(1_000L,OsrIdlePolicy.remaining(last,now(899_000L)))}
    @Test fun exactBoundaryAndAfter(){assertEquals(0L,OsrIdlePolicy.remaining(last,now(900_000L)));assertEquals(0L,OsrIdlePolicy.remaining(last,now(1_800_000L)))}
    @Test fun noBackgroundReset(){assertEquals(300_000L,OsrIdlePolicy.remaining(last,now(600_000L)))}
    @Test fun activeInputRebasesDeadline(){val active=now(800_000L);assertEquals(800_000L,OsrIdlePolicy.remaining(active,now(900_000L)))}
    @Test fun wallClockRollbackFailsClosed(){assertEquals(0L,OsrIdlePolicy.remaining(last,now(100L).copy(wall=last.wall-1)))}
    @Test fun monotonicRollbackAndRebootFailClosed(){assertEquals(0L,OsrIdlePolicy.remaining(last,now(100).copy(elapsed=last.elapsed-1)));assertEquals(0L,OsrIdlePolicy.remaining(last,now(100).copy(boot=43)));assertEquals(0L,OsrIdlePolicy.remaining(last.copy(boot=-1),now(100).copy(boot=-1)))}
    @Test fun forwardClockCannotExtendSession(){assertEquals(0L,OsrIdlePolicy.remaining(last,now(100).copy(wall=last.wall+OsrIdlePolicy.LIMIT)))}
    @Test fun cacheMasksLongNumbers(){assertEquals("••••1111",OsrCachedDashboard.maskText("4111 1111 1111 1111"));assertEquals("Bank 1234",OsrCachedDashboard.maskText("Bank 1234"))}
}
