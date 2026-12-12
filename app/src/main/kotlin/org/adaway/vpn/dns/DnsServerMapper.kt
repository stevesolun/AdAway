package org.adaway.vpn.dns

import android.content.Context
import android.net.Network
import android.net.VpnService
import org.adaway.helper.PreferenceHelper
import timber.log.Timber
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Optional

/**
 * Maps each upstream DNS server to a fake DNS address registered on the VPN interface.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@JvmSuppressWildcards
open class DnsServerMapper(
    private val network: Network?,
    dnsServers: List<InetAddress>,
) {
    private val networkDnsServers = dnsServers.toList()
    private val mappedDnsServers = mutableListOf<InetAddress>()
    private val dnsAliases = HashMap<InetAddress, InetAddress>()

    constructor() : this(null, emptyList())

    /** Build aliases from the same upstream snapshot used to bind DNS sockets. */
    open fun configureVpn(context: Context, builder: VpnService.Builder) {
        configureVpn(builder, networkDnsServers, PreferenceHelper.getEnableIpv6(context))
    }

    @Throws(IOException::class)
    open fun bindSocket(socket: DatagramSocket) {
        val upstream = network ?: throw IOException("No upstream network selected for DNS.")
        upstream.bindSocket(socket)
    }

    open fun configureVpn(
        builder: VpnService.Builder,
        dnsServers: List<InetAddress>,
        isIpv6Enabled: Boolean,
    ) {
        val ipv4Subnet = addIpv4Address(builder)
        val ipv6Subnet = if (shouldUseIpv6(dnsServers, isIpv6Enabled) && dnsServers.any { it is Inet6Address }) {
            addIpv6Address(builder)
        } else {
            null
        }

        mappedDnsServers.clear()
        dnsAliases.clear()
        for (dnsServer in dnsServers) {
            val isIpv4 = dnsServer is Inet4Address
            val subnet = if (isIpv4) ipv4Subnet else ipv6Subnet ?: continue
            mappedDnsServers.add(dnsServer)
            val dnsAddressAlias = subnet.getAddress(mappedDnsServers.size)
            dnsAliases[dnsAddressAlias] = dnsServer
            Timber.i("Mapping DNS server %s as %s.", dnsServer, dnsAddressAlias)
            builder.addDnsServer(dnsAddressAlias)
            builder.addRoute(dnsAddressAlias, if (isIpv4) 32 else 128)
        }
        check(mappedDnsServers.isNotEmpty()) { "No usable upstream DNS servers found." }

        // Provider reachability is independent of the upstream DNS address family.
        addDohBlockRoutes(builder, true)
    }

    private fun addDohBlockRoutes(builder: VpnService.Builder, includeIpv6: Boolean) {
        for (route in commonDohBlockRoutes(includeIpv6)) {
            builder.addRoute(route.address, route.prefixLength)
            Timber.d("Added DoH block route for %s/%d.", route.address.hostAddress, route.prefixLength)
        }
    }

    open fun getDefaultDnsServerAddress(): InetAddress {
        mappedDnsServers.lastOrNull()?.let { return it }
        return try {
            InetAddress.getByName("1.1.1.1")
        } catch (e: UnknownHostException) {
            throw IllegalStateException("Failed to parse hardcoded DNS IP address.", e)
        }
    }

    open fun getDnsServerFromFakeAddress(fakeDnsAddress: InetAddress?): Optional<InetAddress> =
        Optional.ofNullable(dnsAliases[fakeDnsAddress])

    private fun addIpv4Address(builder: VpnService.Builder): Subnet {
        for (addressBlock in TEST_NET_ADDRESS_BLOCKS) {
            try {
                val subnet = Subnet.parse(addressBlock)
                val address = subnet.getAddress(0)
                builder.addAddress(address, subnet.prefixLength)
                Timber.d("Set %s as IPv4 network address to tunnel interface.", address)
                return subnet
            } catch (e: IllegalArgumentException) {
                Timber.w(e, "Failed to add %s network address to tunnel interface.", addressBlock)
            }
        }
        throw IllegalStateException("Failed to add any IPv4 address for TEST-NET to tunnel interface.")
    }

    private fun addIpv6Address(builder: VpnService.Builder): Subnet {
        val subnet = Subnet.parse(IPV6_ADDRESS_PREFIX_RESERVED_FOR_DOCUMENTATION)
        builder.addAddress(subnet.address, IPV6_PREFIX_LENGTH)
        Timber.d("Set %s as IPv6 network address to tunnel interface.", subnet.address)
        return subnet
    }

    class DohRoute private constructor(
        @JvmField val address: InetAddress,
        @JvmField val prefixLength: Int,
    ) {
        companion object {
            @JvmStatic
            fun from(address: String, prefixLength: Int): DohRoute = try {
                DohRoute(InetAddress.getByName(address), prefixLength)
            } catch (e: UnknownHostException) {
                throw IllegalStateException("Invalid hardcoded DoH route: $address", e)
            }
        }
    }

    companion object {
        // DnsPacketProxy handles only UDP/53. Routing provider TCP/443 into the tunnel
        // drops those connections; only clients that permit fallback can switch to system DNS.
        private val DOH_PROVIDER_IPV4 = listOf(
            "1.1.1.1", "1.0.0.1", // Cloudflare
            "8.8.8.8", "8.8.4.4", // Google
            "9.9.9.9", "149.112.112.112", // Quad9
            "208.67.222.222", "208.67.220.220", // OpenDNS
        )
        private val DOH_PROVIDER_IPV6 = listOf(
            "2606:4700:4700::1111", "2606:4700:4700::1001", // Cloudflare
            "2001:4860:4860::8888", "2001:4860:4860::8844", // Google
            "2620:fe::fe", "2620:fe::9", // Quad9
            "2620:119:35::35", "2620:119:53::53", // OpenDNS
        )

        // Documentation prefixes reserved by RFC 5737 and RFC 3849.
        private val TEST_NET_ADDRESS_BLOCKS = listOf("192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24")
        private const val IPV6_ADDRESS_PREFIX_RESERVED_FOR_DOCUMENTATION = "2001:db8::/32"
        private const val IPV6_PREFIX_LENGTH = 120

        @JvmStatic
        fun commonDohBlockRoutes(includeIpv6: Boolean): List<DohRoute> {
            val routes = mutableListOf<DohRoute>()
            addDohRoutes(routes, DOH_PROVIDER_IPV4, 32)
            if (includeIpv6) {
                addDohRoutes(routes, DOH_PROVIDER_IPV6, 128)
            }
            return routes
        }

        private fun addDohRoutes(routes: MutableList<DohRoute>, addresses: List<String>, prefixLength: Int) {
            addresses.mapTo(routes) { DohRoute.from(it, prefixLength) }
        }

        @JvmStatic
        fun shouldUseIpv6(dnsServers: Collection<InetAddress>, isIpv6Enabled: Boolean): Boolean =
            isIpv6Enabled || dnsServers.none { it is Inet4Address }
    }
}
