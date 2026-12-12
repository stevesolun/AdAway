package org.adaway.vpn

import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.util.Objects
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
internal class VpnNetworkMonitorInstrumentedTest {
    @Test
    @Throws(Exception::class)
    fun sameTransportOverlapLosesOnlyTheDepartingNetwork() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val first = network(100)
        val second = network(101)
        available(monitor, first, TRANSPORT_WIFI, "192.0.2.53")
        available(monitor, second, TRANSPORT_WIFI, "192.0.2.54")
        assertEquals(1, changes.get())

        monitor.onLost(first)
        assertEquals(second, monitor.getSelection()?.network)
        assertEquals(2, changes.get())
        monitor.onLost(second)
        assertNull(monitor.getSelection())
        assertEquals(3, changes.get())
    }

    @Test
    @Throws(Exception::class)
    fun duplicateAvailabilityAndUnknownLossDoNotRebuild() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val selected = network(100)
        available(monitor, selected, TRANSPORT_WIFI, "192.0.2.53")
        val original = monitor.getSelection()
        available(monitor, selected, TRANSPORT_WIFI, "192.0.2.53")
        monitor.onLost(network(999))
        assertSame(original, monitor.getSelection())
        assertEquals(1, changes.get())
        monitor.onLost(selected)
        monitor.onLost(selected)
        assertEquals(2, changes.get())
    }

    @Test
    @Throws(Exception::class)
    fun lossOfUnselectedNetworkDoesNotRebuild() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val first = network(100)
        val second = network(101)
        available(monitor, first, TRANSPORT_WIFI, "192.0.2.53")
        available(monitor, second, TRANSPORT_WIFI, "192.0.2.54")
        monitor.onLost(second)
        assertEquals(first, monitor.getSelection()?.network)
        assertEquals(1, changes.get())
    }

    @Test
    @Throws(Exception::class)
    fun sameNetworkDnsChangePublishesNewImmutableSnapshot() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val selected = network(100)
        available(monitor, selected, TRANSPORT_WIFI, "192.0.2.53")
        val original = checkNotNull(monitor.getSelection())
        val replacement = link("198.51.100.53")
        monitor.onLinkPropertiesChanged(selected, replacement)
        replacement.setDnsServers(emptyList())
        assertEquals(InetAddress.getByName("192.0.2.53"), original.dnsServers[0])
        assertEquals(InetAddress.getByName("198.51.100.53"), monitor.getSelection()?.dnsServers?.get(0))
        assertEquals(selected, monitor.getSelection()?.network)
        assertEquals(2, changes.get())
    }

    @Test
    fun selectionCopiesDnsAndExposesAnUnmodifiableJavaList() {
        val selected = network(100)
        val dns = mutableListOf(InetAddress.getByName("192.0.2.53"), InetAddress.getByName("192.0.2.54"))
        val snapshot = VpnNetworkMonitor.Selection(selected, dns)
        val expected = dns.toList()
        dns.clear()

        assertEquals(expected, snapshot.dnsServers)
        assertEquals(VpnNetworkMonitor.Selection(network(100), expected), snapshot)
        assertEquals(Objects.hash(selected, expected), snapshot.hashCode())
        assertThrows(UnsupportedOperationException::class.java) {
            (snapshot.dnsServers as MutableList<InetAddress>).clear()
        }
    }

    @Test
    @Throws(Exception::class)
    fun equivalentCapabilitiesAndUnrelatedLinkChangesDoNotRebuild() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val selected = network(100)
        available(monitor, selected, TRANSPORT_WIFI, "192.0.2.53")
        val properties = link("192.0.2.53")
        properties.domains = "example.test"
        monitor.onLinkPropertiesChanged(selected, properties)
        monitor.updateCapabilities(selected, capabilities(TRANSPORT_WIFI))
        assertEquals(1, changes.get())
    }

    @Test
    @Throws(Exception::class)
    fun defaultHandoffChangesNetworkEvenWithIdenticalResolverAddress() {
        val monitor = VpnNetworkMonitor({}, 26)
        val cell = network(100)
        val wifi = network(101)
        monitor.defaultCallback.onAvailable(cell)
        available(monitor, cell, TRANSPORT_CELLULAR, "192.0.2.53")
        available(monitor, wifi, TRANSPORT_WIFI, "192.0.2.53")
        assertEquals(cell, monitor.getSelection()?.network)
        monitor.defaultCallback.onAvailable(wifi)
        monitor.defaultCallback.onLost(cell)
        assertEquals(wifi, monitor.getSelection()?.network)
    }

    @Test
    @Throws(Exception::class)
    fun passiveVpnTransportHintChangesFallbackSelection() {
        val monitor = VpnNetworkMonitor({}, 31)
        val vpn = network(200)
        val cell = network(100)
        val wifi = network(101)
        monitor.defaultCallback.onAvailable(vpn)
        monitor.updateDefaultCapabilities(vpn, capabilities(TRANSPORT_CELLULAR, TRANSPORT_VPN))
        available(monitor, cell, TRANSPORT_CELLULAR, "192.0.2.53")
        available(monitor, wifi, TRANSPORT_WIFI, "198.51.100.53")
        assertEquals(cell, monitor.getSelection()?.network)
        monitor.updateDefaultCapabilities(vpn, capabilities(TRANSPORT_WIFI, TRANSPORT_VPN))
        assertEquals(wifi, monitor.getSelection()?.network)
    }

    @Test
    @Throws(Exception::class)
    fun platformBestNetworkOverridesVpnTransportHints() {
        val monitor = VpnNetworkMonitor({}, 31)
        val vpn = network(200)
        val cell = network(100)
        val wifi = network(101)
        monitor.defaultCallback.onAvailable(vpn)
        monitor.updateDefaultCapabilities(vpn, capabilities(TRANSPORT_CELLULAR, TRANSPORT_VPN))
        available(monitor, cell, TRANSPORT_CELLULAR, "192.0.2.53")
        available(monitor, wifi, TRANSPORT_WIFI, "198.51.100.53")
        monitor.bestCallback.onAvailable(wifi)
        monitor.bestCallback.onLost(cell)
        assertEquals(wifi, monitor.getSelection()?.network)
    }

    @Test
    fun losingBestHintKeepsTheCurrentNetworkWhenScoresTie() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val first = network(100)
        val second = network(101)
        available(monitor, first, TRANSPORT_WIFI, "192.0.2.53")
        available(monitor, second, TRANSPORT_WIFI, "192.0.2.53")
        monitor.bestCallback.onAvailable(second)
        val original = checkNotNull(monitor.getSelection())
        assertEquals(second, original.network)

        monitor.bestCallback.onLost(network(101))
        assertSame(original, monitor.getSelection())
        assertEquals(2, changes.get())
    }

    @Test
    @Throws(Exception::class)
    fun passiveTransportHintAloneCannotIdentifySameTransportWinner() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val vpn = network(200)
        val first = network(100)
        val second = network(101)
        monitor.defaultCallback.onAvailable(vpn)
        monitor.updateDefaultCapabilities(vpn, capabilities(TRANSPORT_WIFI, TRANSPORT_VPN))
        available(monitor, first, TRANSPORT_WIFI, "192.0.2.53")
        available(monitor, second, TRANSPORT_WIFI, "198.51.100.53")
        val original = monitor.getSelection()

        // An information-limit fixture, not the API 28-30 production request path.
        // With no best event, the unchanged transport hint cannot identify a winner.
        monitor.updateDefaultCapabilities(vpn, capabilities(TRANSPORT_WIFI, TRANSPORT_VPN))

        assertSame(original, monitor.getSelection())
        assertEquals(first, monitor.getSelection()?.network)
        assertEquals(1, changes.get())
    }

    @Test
    @Throws(Exception::class)
    fun lostNetworkCannotBeResurrectedByLatePropertyCallbacks() {
        val monitor = VpnNetworkMonitor({}, 31)
        val lost = network(100)
        available(monitor, lost, TRANSPORT_WIFI, "192.0.2.53")
        monitor.onLost(lost)
        monitor.updateCapabilities(lost, capabilities(TRANSPORT_WIFI))
        monitor.onLinkPropertiesChanged(lost, link("198.51.100.53"))
        monitor.bestCallback.onAvailable(lost)
        assertNull(monitor.getSelection())
    }

    @Test
    @Throws(Exception::class)
    fun closedMonitorIgnoresEveryCallbackPath() {
        val changes = AtomicInteger()
        val monitor = VpnNetworkMonitor(changes::incrementAndGet, 31)
        val network = network(100)
        available(monitor, network, TRANSPORT_WIFI, "192.0.2.53")
        monitor.close()
        available(monitor, network, TRANSPORT_WIFI, "198.51.100.53")
        monitor.defaultCallback.onAvailable(network)
        monitor.updateDefaultCapabilities(network, capabilities(TRANSPORT_WIFI))
        monitor.bestCallback.onAvailable(network)
        monitor.onBlockedStatusChanged(network, false)
        monitor.onLost(network)
        monitor.defaultCallback.onLost(network)
        monitor.bestCallback.onLost(network)
        assertNull(monitor.getSelection())
        assertEquals(1, changes.get())
    }

    @Test
    @Throws(Exception::class)
    fun capabilitiesAndDnsAreBothRequiredAndVpnIsNeverEligible() {
        val monitor = VpnNetworkMonitor({}, 31)
        val network = network(100)
        monitor.onAvailable(network)
        monitor.onLinkPropertiesChanged(network, link("192.0.2.53"))
        assertNull(monitor.getSelection())
        monitor.updateCapabilities(network, capabilities(TRANSPORT_WIFI, TRANSPORT_VPN))
        assertNull(monitor.getSelection())
        monitor.updateCapabilities(network, capabilities(TRANSPORT_ETHERNET))
        assertNotNull(monitor.getSelection())
        monitor.onLinkPropertiesChanged(network, LinkProperties())
        assertNull(monitor.getSelection())
    }

    @Test
    @Throws(Exception::class)
    fun blockedNetworkFallsBackAndRecoversWithoutLosingIdentity() {
        val monitor = VpnNetworkMonitor({}, 31)
        val wifi = network(100)
        val cell = network(101)
        available(monitor, wifi, TRANSPORT_WIFI, "192.0.2.53")
        available(monitor, cell, TRANSPORT_CELLULAR, "198.51.100.53")
        monitor.onBlockedStatusChanged(wifi, true)
        assertEquals(cell, monitor.getSelection()?.network)
        monitor.onBlockedStatusChanged(wifi, false)
        assertEquals(wifi, monitor.getSelection()?.network)
    }

    @Test
    @Throws(Exception::class)
    fun frameworkCapabilityPayloadUsesTheSameEligibilityRules() {
        val payload = NetworkCapabilities()
        val snapshot = VpnNetworkMonitor.Capabilities.from(payload)
        assertEquals(payload.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET), snapshot.internet)
        assertEquals(payload.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN), snapshot.notVpn)
        assertEquals(payload.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), snapshot.validated)
        val transports = intArrayOf(
            TRANSPORT_CELLULAR, TRANSPORT_WIFI, TRANSPORT_ETHERNET, TRANSPORT_VPN, TRANSPORT_BLUETOOTH,
        )
        for (transport in transports) {
            assertEquals(payload.hasTransport(transport), snapshot.hasTransport(transport))
        }
        val monitor = VpnNetworkMonitor({}, 31)
        val candidate = network(100)
        monitor.onAvailable(candidate)
        monitor.onLinkPropertiesChanged(candidate, link("192.0.2.53"))
        monitor.onCapabilitiesChanged(candidate, payload)
        monitor.defaultCallback.onAvailable(candidate)
        monitor.defaultCallback.onCapabilitiesChanged(candidate, payload)
        assertNull("An empty real payload has no Internet capability", monitor.getSelection())
    }

    companion object {
        @JvmStatic
        fun network(id: Long): Network {
            // Synthetic Android handles: no socket is ever bound to these test-only networks.
            return Network.fromNetworkHandle((id shl 32) or 0xcafed00dL)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun available(monitor: VpnNetworkMonitor, network: Network, transport: Int, dns: String) {
            monitor.onAvailable(network)
            monitor.updateCapabilities(network, capabilities(transport))
            monitor.onLinkPropertiesChanged(network, link(dns))
        }

        @JvmStatic
        fun capabilities(vararg transports: Int): VpnNetworkMonitor.Capabilities {
            var mask = 0
            for (transport in transports) mask = mask or (1 shl transport)
            return VpnNetworkMonitor.Capabilities(true, TRANSPORT_VPN !in transports, true, mask)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun link(dns: String): LinkProperties = LinkProperties().apply {
            setDnsServers(listOf(InetAddress.getByName(dns)))
        }
    }
}
