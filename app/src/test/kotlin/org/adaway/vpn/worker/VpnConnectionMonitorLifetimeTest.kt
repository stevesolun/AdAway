package org.adaway.vpn.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketException

class VpnConnectionMonitorLifetimeTest {
    @Test
    fun retiredCheckCannotRequestRecoveryOrConsumeTheReplacementCheck() {
        for (throws in listOf(false, true)) {
            var requests = 0
            val monitor = VpnConnectionMonitor { requests++ }
            monitor.watch {
                // Complete a handoff between sampling the old interface and receiving its result.
                monitor.clearNetworkInterface()
                monitor.watch { false }
                if (throws) throw SocketException("Retired interface")
                false
            }
            monitor.checkConnection()
            assertEquals(0, requests)
            assertFalse(monitor.reconnectPending)
            monitor.checkConnection()
            monitor.checkConnection()
            assertEquals(1, requests)
        }
    }

    @Test
    fun serviceHandoffSurvivesTunnelCleanupUntilTheQueuedReconnectIsDelivered() {
        val queued = mutableListOf<() -> Unit>()
        var delivered = 0
        lateinit var monitor: VpnConnectionMonitor
        monitor = VpnConnectionMonitor {
            // Simulate the worker leaving runVpn before the monitor posts the message.
            monitor.clearNetworkInterface()
            assertTrue(monitor.reconnectPending)
            queued.add { delivered++ }
        }
        monitor.watch { false }
        monitor.checkConnection()
        monitor.clearNetworkInterface()
        monitor.checkConnection()
        assertTrue(monitor.reconnectPending)
        assertThrows(IllegalStateException::class.java) { monitor.watch { true } }
        assertEquals(0, delivered)
        queued.single().invoke()
        assertEquals(1, delivered)
    }

    @Test
    fun currentSocketFailureRequestsRecoveryUnlessStoppedDuringTheCheck() {
        for (stop in listOf(false, true)) {
            var requests = 0
            val monitor = VpnConnectionMonitor { requests++ }
            monitor.watch {
                if (stop) monitor.stop()
                throw SocketException("Interface lost")
            }
            monitor.checkConnection()
            assertEquals(if (stop) 0 else 1, requests)
            assertEquals(!stop, monitor.reconnectPending)
        }
    }
}
