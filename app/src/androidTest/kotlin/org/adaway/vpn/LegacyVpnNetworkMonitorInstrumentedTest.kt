package org.adaway.vpn

import android.net.ConnectivityManager.NetworkCallback
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import org.adaway.vpn.VpnNetworkMonitorInstrumentedTest.Companion.available
import org.adaway.vpn.VpnNetworkMonitorInstrumentedTest.Companion.capabilities
import org.adaway.vpn.VpnNetworkMonitorInstrumentedTest.Companion.link
import org.adaway.vpn.VpnNetworkMonitorInstrumentedTest.Companion.network
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic identities prove selection/registration contracts, never real routing. */
@RunWith(AndroidJUnit4::class)
internal class LegacyVpnNetworkMonitorInstrumentedTest {
    @Test
    fun registrationUsesDirectDefaultRequestOrPassiveBestAtExactApiBoundaries() {
        val handler = Handler(Looper.getMainLooper())
        val expected = NetworkRequest.Builder()
            .addCapability(NET_CAPABILITY_INTERNET)
            .addCapability(NET_CAPABILITY_NOT_VPN)
            .build()
        for (api in intArrayOf(26, 27, 28, 29, 30, 31, 34)) {
            val monitor = monitor(api)
            val registration = RecordingRegistration()
            assertNull(monitor.getSelection())
            monitor.register(registration, handler)
            val operations = when {
                api < 28 -> listOf("observe", "default")
                api < 31 -> listOf("request")
                else -> listOf("observe", "default", "best")
            }
            assertEquals("API $api", operations, registration.operations)
            for (request in registration.requests) assertEquals(expected, request)
            for (actual in registration.handlers) assertSame(handler, actual)
            monitor.unregister(registration)
            assertEquals(registration.callbacks, registration.released)
        }
    }

    @Test
    fun repeatedRegistrationIsIdempotentAndStoppedGenerationCannotBeReused() {
        val monitor = monitor(30)
        val registration = RecordingRegistration()
        monitor.register(registration, null)
        monitor.register(registration, null)
        assertEquals(listOf("request"), registration.operations)
        monitor.unregister(registration)
        monitor.unregister(registration)
        assertEquals(1, registration.released.size)
        assertThrows(IllegalStateException::class.java) { monitor.register(registration, null) }
        assertEquals(1, registration.operations.size)
        val replacement = monitor(30)
        replacement.register(registration, null)
        assertEquals(2, registration.operations.size)
        replacement.unregister(registration)
    }

    @Test
    @Throws(Exception::class)
    fun partialRegistrationFailureReleasesAllAttemptsAndPreservesOriginalFailure() {
        val monitor = monitor(31)
        val registration = RecordingRegistration()
        registration.failAt = 3
        registration.failRelease = true
        val failure = assertThrows(SecurityException::class.java) { monitor.register(registration, null) }
        assertSame(registration.registrationFailure, failure)
        assertEquals(1, failure.suppressed.size)
        assertEquals(2, failure.suppressed.single().suppressed.size)
        assertEquals(registration.callbacks, registration.released)
        deliverEveryPassivePath(monitor)
        assertNull(monitor.getSelection())
    }

    @Test
    fun repeatedFailureInstanceCannotMaskRegistrationFailureOrInterruptCleanup() {
        val monitor = monitor(31)
        val recording = RecordingRegistration()
        recording.failAt = 3
        val registration = object : VpnNetworkMonitor.Registration by recording {
            override fun unregister(callback: NetworkCallback) {
                recording.unregister(callback)
                throw recording.registrationFailure
            }
        }

        val failure = assertThrows(SecurityException::class.java) { monitor.register(registration, null) }
        assertSame(recording.registrationFailure, failure)
        assertEquals(0, failure.suppressed.size)
        assertEquals(listOf(monitor, monitor.defaultCallback, monitor.bestCallback), recording.released)
        monitor.unregister(registration)
        assertEquals(3, recording.released.size)
    }

    @Test
    @Throws(Exception::class)
    fun failedActiveRegistrationRetiresItsCallbackWithoutHeuristicFallback() {
        val monitor = monitor(30)
        val registration = RecordingRegistration()
        registration.failAt = 1
        val failure = assertThrows(SecurityException::class.java) { monitor.register(registration, null) }
        assertSame(registration.registrationFailure, failure)
        assertEquals(listOf(monitor.requestCallback), registration.released)
        requested(monitor, network(100), "192.0.2.53")
        deliverEveryPassivePath(monitor)
        assertNull(monitor.getSelection())
    }

    @Test
    @Throws(Exception::class)
    fun unregisterFailureStillAttemptsEveryCallbackAndRetiresTheirState() {
        val monitor = monitor(31)
        val registration = RecordingRegistration()
        monitor.register(registration, null)
        registration.failRelease = true
        val failure = assertThrows(IllegalStateException::class.java) { monitor.unregister(registration) }
        assertEquals(2, failure.suppressed.size)
        assertEquals(registration.callbacks, registration.released)
        deliverEveryPassivePath(monitor)
        assertNull(monitor.getSelection())
    }

    @Test
    @Throws(Exception::class)
    fun api26And27DirectDefaultSwitchesBetweenOverlappingSameTransportNetworks() {
        for (api in intArrayOf(26, 27)) {
            val monitor = monitor(api)
            val first = network(100)
            val second = network(101)
            monitor.defaultCallback.onAvailable(first)
            available(monitor, first, TRANSPORT_WIFI, "192.0.2.53")
            available(monitor, second, TRANSPORT_WIFI, "192.0.2.53")
            assertEquals(first, monitor.getSelection()?.network)
            monitor.defaultCallback.onAvailable(second)
            monitor.defaultCallback.onLost(first)
            assertEquals(second, monitor.getSelection()?.network)
        }
    }

    @Test
    @Throws(Exception::class)
    fun requestWinnerSwitchesSameTransportWithoutOldLossEvenWithIdenticalDns() {
        for (api in 28..30) {
            for (dns in listOf("192.0.2.53", "198.51.100.53")) {
                val monitor = monitor(api)
                val first = network(100)
                val second = network(101)
                requested(monitor, first, "192.0.2.53")
                requested(monitor, second, dns)
                monitor.requestCallback.onLost(first)
                assertEquals(second, monitor.getSelection()?.network)
                assertEquals(InetAddress.getByName(dns), monitor.getSelection()?.dnsServers?.get(0))
            }
        }
    }

    @Test
    fun replacementPublishesNoSelectionUntilItsOwnBlockedReportArrives() {
        for (api in 29..30) {
            val seen = mutableListOf<Network?>()
            lateinit var monitor: VpnNetworkMonitor
            monitor = VpnNetworkMonitor({ seen.add(monitor.getSelection()?.network) }, api)
            val first = network(100)
            val second = network(101)
            requested(monitor, first, "192.0.2.53")
            val request = monitor.requestCallback
            request.onAvailable(second)
            assertNull(monitor.getSelection())
            request.onLinkPropertiesChanged(second, link("192.0.2.53"))
            request.updateCapabilities(second, capabilities(TRANSPORT_WIFI))
            request.onBlockedStatusChanged(first, false)
            request.onLost(first)
            assertNull(monitor.getSelection())
            assertEquals(listOf(first, null), seen)

            request.onBlockedStatusChanged(network(101), false)
            assertEquals(listOf(first, null, second), seen)
            assertSame(second, monitor.getSelection()?.network)
        }
    }

    @Test
    @Throws(Exception::class)
    fun api29And30WaitForInitialBlockedStateAndRecoverWithoutGuessing() {
        for (api in 29..30) {
            val monitor = monitor(api)
            val winner = network(100)
            available(monitor, network(101), TRANSPORT_WIFI, "198.51.100.53")
            monitor.requestCallback.onAvailable(winner)
            monitor.requestCallback.updateCapabilities(winner, capabilities(TRANSPORT_WIFI))
            monitor.requestCallback.onLinkPropertiesChanged(winner, link("192.0.2.53"))
            assertNull(monitor.getSelection())
            monitor.requestCallback.onBlockedStatusChanged(winner, true)
            assertNull(monitor.getSelection())
            monitor.requestCallback.onBlockedStatusChanged(winner, false)
            assertEquals(winner, monitor.getSelection()?.network)
            monitor.requestCallback.onBlockedStatusChanged(winner, true)
            assertNull(monitor.getSelection())
        }
    }

    @Test
    @Throws(Exception::class)
    fun api28DoesNotWaitForAnUnavailableBlockedCallback() {
        val monitor = monitor(28)
        val winner = network(100)
        monitor.requestCallback.onAvailable(winner)
        monitor.requestCallback.onLinkPropertiesChanged(winner, link("192.0.2.53"))
        assertNull(monitor.getSelection())
        monitor.requestCallback.updateCapabilities(winner, capabilities(TRANSPORT_WIFI))
        assertEquals(winner, monitor.getSelection()?.network)
    }

    @Test
    @Throws(Exception::class)
    fun passiveCallbacksCannotSupplyOrOverrideRequestOwnedPayloads() {
        val monitor = monitor(30)
        val winner = network(100)
        available(monitor, winner, TRANSPORT_WIFI, "192.0.2.53")
        monitor.defaultCallback.onAvailable(winner)
        monitor.bestCallback.onAvailable(winner)
        assertNull(monitor.getSelection())
        monitor.requestCallback.onAvailable(winner)
        monitor.requestCallback.onBlockedStatusChanged(winner, false)
        assertNull(monitor.getSelection())
        requested(monitor, winner, "198.51.100.53")
        val original = monitor.getSelection()
        monitor.onLost(winner)
        monitor.defaultCallback.onLost(winner)
        monitor.bestCallback.onLost(winner)
        available(monitor, network(101), TRANSPORT_WIFI, "203.0.113.53")
        assertSame(original, monitor.getSelection())
    }

    @Test
    fun separateRequestCallbackCannotChangeTheMonitoredWinner() {
        val monitor = monitor(30)
        val first = network(100)
        requested(monitor, first, "192.0.2.53")
        val original = checkNotNull(monitor.getSelection())
        val other = monitor.RequestCallback()
        other.onAvailable(first)
        other.onLinkPropertiesChanged(first, link("198.51.100.53"))
        other.onUnavailable()
        assertSame(original, monitor.getSelection())
    }

    @Test
    @Throws(Exception::class)
    fun duplicateAndStaleEventsPreserveWinnerAndReturningIdentityNeedsFreshPayloads() {
        val monitor = monitor(30)
        val first = network(100)
        val second = network(101)
        requested(monitor, first, "192.0.2.53")
        val firstSelection = monitor.getSelection()
        monitor.requestCallback.onAvailable(first)
        assertSame(firstSelection, monitor.getSelection())
        requested(monitor, second, "198.51.100.53")
        val secondSelection = monitor.getSelection()
        monitor.requestCallback.updateCapabilities(first, capabilities(TRANSPORT_VPN))
        monitor.requestCallback.onLinkPropertiesChanged(first, link("203.0.113.53"))
        monitor.requestCallback.onBlockedStatusChanged(first, true)
        monitor.requestCallback.onLost(first)
        assertSame(secondSelection, monitor.getSelection())
        monitor.requestCallback.onAvailable(first)
        assertNull(monitor.getSelection())
        requested(monitor, first, "203.0.113.53")
        assertEquals(first, monitor.getSelection()?.network)
        assertEquals(InetAddress.getByName("203.0.113.53"), monitor.getSelection()?.dnsServers?.get(0))
    }

    @Test
    @Throws(Exception::class)
    fun requestDnsSnapshotsAreDefensiveAndEquivalentEventsDoNotRebuild() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 30)
        val winner = network(100)
        requested(monitor, winner, "192.0.2.53")
        val original = checkNotNull(monitor.getSelection())
        requested(monitor, winner, "192.0.2.53")
        assertEquals(1, changes.get())
        val properties = link("198.51.100.53")
        monitor.requestCallback.onLinkPropertiesChanged(winner, properties)
        properties.setDnsServers(emptyList())
        assertEquals(2, changes.get())
        assertEquals(InetAddress.getByName("192.0.2.53"), original.dnsServers[0])
        assertEquals(InetAddress.getByName("198.51.100.53"), monitor.getSelection()?.dnsServers?.get(0))
    }

    @Test
    @Throws(Exception::class)
    fun emptyDnsVpnLossAndUnavailableNeverUseAnotherObservedNetwork() {
        val monitor = monitor(30)
        val winner = network(100)
        available(monitor, network(101), TRANSPORT_WIFI, "198.51.100.53")
        requested(monitor, winner, "192.0.2.53")
        monitor.requestCallback.onLinkPropertiesChanged(winner, LinkProperties())
        assertNull(monitor.getSelection())
        requested(monitor, winner, "192.0.2.53")
        monitor.requestCallback.updateCapabilities(winner, capabilities(TRANSPORT_VPN))
        assertNull(monitor.getSelection())
        requested(monitor, winner, "192.0.2.53")
        monitor.requestCallback.onLost(winner)
        monitor.requestCallback.onLinkPropertiesChanged(winner, link("203.0.113.53"))
        assertNull(monitor.getSelection())
        requested(monitor, winner, "192.0.2.53")
        monitor.requestCallback.onUnavailable()
        assertNull(monitor.getSelection())
    }

    @Test
    @Throws(Exception::class)
    fun stoppedRequestCannotPublishIntoReplacementGeneration() {
        val changes = AtomicInteger()
        val old = VpnNetworkMonitor(changes::incrementAndGet, 30)
        val registration = RecordingRegistration()
        old.register(registration, null)
        requested(old, network(100), "192.0.2.53")
        old.unregister(registration)
        val replacement = VpnNetworkMonitor(changes::incrementAndGet, 30)
        replacement.register(registration, null)
        requested(replacement, network(101), "198.51.100.53")
        requested(old, network(102), "203.0.113.53")
        old.requestCallback.onCapabilitiesChanged(network(102), NetworkCapabilities())
        old.requestCallback.onLost(network(102))
        old.requestCallback.onUnavailable()
        assertEquals(2, changes.get())
        assertNull(old.getSelection())
        assertEquals(network(101), replacement.getSelection()?.network)
        replacement.unregister(registration)
    }

    @Test
    @Throws(Exception::class)
    fun realEmptyFrameworkCapabilitiesCannotMakeRequestWinnerUsable() {
        val monitor = monitor(30)
        val winner = network(100)
        monitor.requestCallback.onAvailable(winner)
        monitor.requestCallback.onCapabilitiesChanged(winner, NetworkCapabilities())
        monitor.requestCallback.onLinkPropertiesChanged(winner, link("192.0.2.53"))
        monitor.requestCallback.onBlockedStatusChanged(winner, false)
        assertNull(monitor.getSelection())
    }

    private fun monitor(api: Int) = VpnNetworkMonitor({}, api)

    private fun deliverEveryPassivePath(monitor: VpnNetworkMonitor) {
        val network = network(100)
        available(monitor, network, TRANSPORT_WIFI, "192.0.2.53")
        monitor.defaultCallback.onAvailable(network)
        monitor.updateDefaultCapabilities(network, capabilities(TRANSPORT_WIFI))
        monitor.bestCallback.onAvailable(network)
        monitor.onBlockedStatusChanged(network, false)
        monitor.onLost(network)
        monitor.defaultCallback.onLost(network)
        monitor.bestCallback.onLost(network)
    }

    class RecordingRegistration : VpnNetworkMonitor.Registration {
        @JvmField val operations = mutableListOf<String>()
        @JvmField val requests = mutableListOf<NetworkRequest>()
        @JvmField val handlers = mutableListOf<Handler?>()
        @JvmField val callbacks = mutableListOf<NetworkCallback>()
        @JvmField val released = mutableListOf<NetworkCallback>()
        @JvmField val registrationFailure = SecurityException("Request denied")
        @JvmField var failAt = 0
        @JvmField var failRelease = false

        private fun record(
            operation: String,
            request: NetworkRequest?,
            callback: NetworkCallback,
            handler: Handler?,
        ) {
            operations.add(operation)
            if (request != null) requests.add(request)
            handlers.add(handler)
            callbacks.add(callback)
            if (operations.size == failAt) throw registrationFailure
        }

        override fun observe(request: NetworkRequest, callback: NetworkCallback, handler: Handler?) {
            record("observe", request, callback, handler)
        }

        override fun observeDefault(callback: NetworkCallback, handler: Handler?) {
            record("default", null, callback, handler)
        }

        override fun observeBest(request: NetworkRequest, callback: NetworkCallback, handler: Handler?) {
            record("best", request, callback, handler)
        }

        override fun request(request: NetworkRequest, callback: NetworkCallback, handler: Handler?) {
            record("request", request, callback, handler)
        }

        override fun unregister(callback: NetworkCallback) {
            assertNotNull(callback)
            released.add(callback)
            if (failRelease) throw IllegalStateException("Release failed")
        }
    }

    companion object {
        @JvmStatic
        @Throws(Exception::class)
        fun requested(monitor: VpnNetworkMonitor, network: Network, dns: String) {
            monitor.requestCallback.onAvailable(network)
            monitor.requestCallback.updateCapabilities(network, capabilities(TRANSPORT_WIFI))
            monitor.requestCallback.onLinkPropertiesChanged(network, link(dns))
            monitor.requestCallback.onBlockedStatusChanged(network, false)
        }
    }
}
