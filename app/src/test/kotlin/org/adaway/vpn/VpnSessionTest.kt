package org.adaway.vpn

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.concurrent.thread

class VpnSessionTest {
    @After
    fun stop() = VpnSession.stop()

    @Test
    fun aLateWorkerCannotIncrementANewSession() {
        VpnSession.start()
        val old = checkNotNull(VpnSession.current)
        old.recordBlock()
        VpnSession.stop()
        assertNull(VpnSession.current)
        VpnSession.start()
        old.recordBlock()
        assertEquals(2L, old.blockedRequests)
        assertEquals(0L, VpnSession.current?.blockedRequests)
    }

    @Test
    fun concurrentDeliveryDuringNetworkHandoffsDoesNotLoseCounts() {
        val session = VpnSession()
        List(4) { thread { repeat(25_000) { session.recordBlock() } } }.forEach { it.join() }
        assertEquals(100_000L, session.blockedRequests)
    }
}
