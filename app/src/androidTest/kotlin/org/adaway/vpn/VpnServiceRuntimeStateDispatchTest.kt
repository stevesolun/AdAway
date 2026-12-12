package org.adaway.vpn

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.vpn.worker.VpnWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VpnServiceRuntimeStateDispatchTest {
    @Test
    fun currentWorkerReconnectChecksRequestAtDispatchOnServiceLooper() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val requested = VpnService::class.java.getDeclaredField("vpnRequested").apply { isAccessible = true }
        val worker = VpnService::class.java.getDeclaredField("vpnWorker").apply { isAccessible = true }
        lateinit var service: RecordingService
        lateinit var current: VpnWorker

        instrumentation.runOnMainSync {
            service = RecordingService()
            current = VpnWorker(service)
            worker.set(service, current)
            requested.setBoolean(service, true)
            service.requestReconnect(current)
            // Withdraw the request before dispatch, keeping the worker identity unchanged.
            requested.setBoolean(service, false)
        }
        // Each main-thread block runs after the previously queued reconnect.
        instrumentation.runOnMainSync { requested.setBoolean(service, true) }
        assertEquals(0, service.reconnects)

        service.requestReconnect(current)
        instrumentation.runOnMainSync { requested.setBoolean(service, false) }
        assertEquals(1, service.reconnects)
        assertSame(Looper.getMainLooper(), service.reconnectLooper)
    }

    private class RecordingService : VpnService() {
        var reconnects = 0
        var reconnectLooper: Looper? = null

        override fun reconnect() {
            reconnects++
            reconnectLooper = Looper.myLooper()
        }
    }
}
