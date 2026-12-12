package org.adaway.vpn

import android.net.ConnectivityManager
import android.net.ConnectivityManager.NetworkCallback
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import java.net.InetAddress
import java.util.Collections
import java.util.Objects

/** Tracks callback-owned network state on the service handler, never on a worker thread. */
internal class VpnNetworkMonitor(
    private val changed: Runnable,
    private val sdkVersion: Int,
) : NetworkCallback() {
    constructor(changed: Runnable) : this(changed, Build.VERSION.SDK_INT)

    private val requestMode = sdkVersion in Build.VERSION_CODES.P until Build.VERSION_CODES.S
    private val networks = linkedMapOf<Network, State>()
    private val registered = mutableListOf<NetworkCallback>()
    private var defaultNetwork: Network? = null
    private var defaultCapabilities: Capabilities? = null
    private var bestNetwork: Network? = null
    private var currentSelection: Selection? = null
    private var closed = false

    @JvmField
    val requestCallback = RequestCallback()

    @JvmField
    val defaultCallback: NetworkCallback = object : NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (closed) return
            defaultNetwork = network
            defaultCapabilities = null
            publishSelection()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            updateDefaultCapabilities(network, Capabilities.from(caps))
        }

        override fun onLost(network: Network) {
            if (!closed && network == defaultNetwork) {
                defaultNetwork = null
                defaultCapabilities = null
                publishSelection()
            }
        }
    }

    @JvmField
    val bestCallback: NetworkCallback = object : NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (closed) return
            bestNetwork = network
            publishSelection()
        }

        override fun onLost(network: Network) {
            if (!closed && network == bestNetwork) {
                bestNetwork = null
                publishSelection()
            }
        }
    }

    fun register(manager: ConnectivityManager, handler: Handler) {
        register(PlatformRegistration(manager), handler)
    }

    fun register(registration: Registration, handler: Handler?) {
        check(!closed) { "A retired network monitor cannot be registered." }
        if (registered.isNotEmpty()) return
        val request = NetworkRequest.Builder()
            .addCapability(NET_CAPABILITY_INTERNET)
            .addCapability(NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            // Track attempted registrations too, so a partial platform failure gets cleanup.
            if (requestMode) {
                registered.add(requestCallback)
                registration.request(request, requestCallback, handler)
            } else {
                registered.add(this)
                registration.observe(request, this, handler)
                registered.add(defaultCallback)
                registration.observeDefault(defaultCallback, handler)
                if (sdkVersion >= Build.VERSION_CODES.S) {
                    registered.add(bestCallback)
                    registration.observeBest(request, bestCallback, handler)
                }
            }
        } catch (exception: RuntimeException) {
            try {
                unregister(registration)
            } catch (cleanupFailure: RuntimeException) {
                if (cleanupFailure !== exception) exception.addSuppressed(cleanupFailure)
            }
            throw exception
        }
    }

    fun unregister(manager: ConnectivityManager) {
        unregister(PlatformRegistration(manager))
    }

    fun unregister(registration: Registration) {
        close()
        val callbacks = registered.toList()
        registered.clear()
        var failure: RuntimeException? = null
        for (callback in callbacks) {
            try {
                registration.unregister(callback)
            } catch (exception: RuntimeException) {
                if (failure == null) {
                    failure = exception
                } else if (failure !== exception) {
                    failure.addSuppressed(exception)
                }
            }
        }
        if (failure != null) throw failure
    }

    fun close() {
        closed = true
        networks.clear()
        currentSelection = null
        defaultNetwork = null
        defaultCapabilities = null
        bestNetwork = null
        requestCallback.clear()
    }

    override fun onAvailable(network: Network) {
        if (!closed) networks.getOrPut(network) { State(network) }
    }

    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        updateCapabilities(network, Capabilities.from(capabilities))
    }

    fun updateCapabilities(network: Network, capabilities: Capabilities) {
        if (closed) return
        val state = networks[network] ?: return
        state.capabilities = capabilities
        publishSelection()
    }

    fun updateDefaultCapabilities(network: Network, capabilities: Capabilities) {
        if (!closed && network == defaultNetwork) {
            defaultCapabilities = capabilities
            publishSelection()
        }
    }

    override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
        if (closed) return
        val state = networks[network] ?: return
        state.dns = properties.dnsServers.toList()
        publishSelection()
    }

    override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
        if (closed) return
        val state = networks[network] ?: return
        state.blocked = blocked
        publishSelection()
    }

    override fun onLost(network: Network) {
        if (!closed && networks.remove(network) != null) publishSelection()
    }

    fun getSelection(): Selection? = currentSelection

    private fun publishSelection() {
        if (closed) return
        val next = if (requestMode) requestCallback.selection() else selectPassiveNetwork()
        if (currentSelection != next) {
            currentSelection = next
            changed.run()
        }
    }

    private fun selectPassiveNetwork(): Selection? {
        var selected: State? = null
        var bestScore = Int.MIN_VALUE
        for (state in networks.values) {
            val caps = state.usableCapabilities() ?: continue
            val score = score(state.network, caps)
            if (score > bestScore || (score == bestScore && state.network == currentSelection?.network)) {
                selected = state
                bestScore = score
            }
        }
        return selected?.let { Selection(it.network, it.dns) }
    }

    private fun score(network: Network, caps: Capabilities): Int {
        if (network == bestNetwork) return 10000
        if (network == defaultNetwork) return 9000
        var score = if (caps.validated) 100 else 0
        // Passive paths only. API 28-30 use the request winner, never these hints.
        val hint = defaultCapabilities
        if (hint != null) {
            val transports = intArrayOf(
                TRANSPORT_ETHERNET, TRANSPORT_WIFI, TRANSPORT_CELLULAR, TRANSPORT_BLUETOOTH,
            )
            for (transport in transports) {
                if (caps.hasTransport(transport) && hint.hasTransport(transport)) {
                    score += 1000
                    break
                }
            }
        }
        return score + when {
            caps.hasTransport(TRANSPORT_ETHERNET) -> 3
            caps.hasTransport(TRANSPORT_WIFI) -> 2
            caps.hasTransport(TRANSPORT_CELLULAR) -> 1
            else -> 0
        }
    }

    /** One request's winner and payloads; no dependency on other callback ordering. */
    inner class RequestCallback : NetworkCallback() {
        private var winner: State? = null

        override fun onAvailable(network: Network) {
            if (closed || network == winner?.network) return
            // API 28 has no blocked callback. API 29-30 must wait for the first report.
            winner = State(network, blocked = if (sdkVersion < Build.VERSION_CODES.Q) false else null)
            publishSelection()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            updateCapabilities(network, Capabilities.from(capabilities))
        }

        fun updateCapabilities(network: Network, capabilities: Capabilities) {
            val state = winnerFor(network) ?: return
            state.capabilities = capabilities
            publishSelection()
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            val state = winnerFor(network) ?: return
            state.dns = properties.dnsServers.toList()
            publishSelection()
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            val state = winnerFor(network) ?: return
            state.blocked = blocked
            publishSelection()
        }

        override fun onLost(network: Network) {
            if (winnerFor(network) != null) onUnavailable()
        }

        override fun onUnavailable() {
            if (closed) return
            clear()
            publishSelection()
        }

        private fun winnerFor(network: Network): State? =
            winner?.takeIf { !closed && network == it.network }

        @JvmSynthetic
        internal fun clear() {
            winner = null
        }

        @JvmSynthetic
        internal fun selection(): Selection? {
            val state = winner ?: return null
            if (state.usableCapabilities() == null) return null
            return Selection(state.network, state.dns)
        }
    }

    /** Narrow registration boundary for deterministic API/lifetime tests. */
    interface Registration {
        fun observe(request: NetworkRequest, callback: NetworkCallback, handler: Handler?)
        fun observeDefault(callback: NetworkCallback, handler: Handler?)
        fun observeBest(request: NetworkRequest, callback: NetworkCallback, handler: Handler?)
        fun request(request: NetworkRequest, callback: NetworkCallback, handler: Handler?)
        fun unregister(callback: NetworkCallback)
    }

    private class PlatformRegistration(private val manager: ConnectivityManager) : Registration {
        override fun observe(request: NetworkRequest, callback: NetworkCallback, handler: Handler?) {
            manager.registerNetworkCallback(request, callback, requireNotNull(handler))
        }

        override fun observeDefault(callback: NetworkCallback, handler: Handler?) {
            manager.registerDefaultNetworkCallback(callback, requireNotNull(handler))
        }

        override fun observeBest(request: NetworkRequest, callback: NetworkCallback, handler: Handler?) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                throw IllegalStateException("Passive best matching requires API31.")
            }
            manager.registerBestMatchingNetworkCallback(request, callback, requireNotNull(handler))
        }

        override fun request(request: NetworkRequest, callback: NetworkCallback, handler: Handler?) {
            manager.requestNetwork(request, callback, requireNotNull(handler))
        }

        override fun unregister(callback: NetworkCallback) {
            manager.unregisterNetworkCallback(callback)
        }
    }

    private class State(val network: Network, var blocked: Boolean? = false) {
        var capabilities: Capabilities? = null
        var dns: List<InetAddress> = emptyList()

        fun usableCapabilities(): Capabilities? {
            if (blocked != false || dns.isEmpty()) return null
            return capabilities?.takeIf { it.internet && it.notVpn && !it.hasTransport(TRANSPORT_VPN) }
        }
    }

    /** Immutable selection inputs, separate from Android's read-only callback payload. */
    class Capabilities(
        @JvmField val internet: Boolean,
        @JvmField val notVpn: Boolean,
        @JvmField val validated: Boolean,
        private val transports: Int,
    ) {
        fun hasTransport(transport: Int): Boolean = (transports and (1 shl transport)) != 0

        companion object {
            @JvmStatic
            fun from(source: NetworkCapabilities): Capabilities {
                var transports = 0
                val knownTransports = intArrayOf(
                    TRANSPORT_ETHERNET, TRANSPORT_WIFI, TRANSPORT_CELLULAR, TRANSPORT_BLUETOOTH, TRANSPORT_VPN,
                )
                for (transport in knownTransports) {
                    if (source.hasTransport(transport)) transports = transports or (1 shl transport)
                }
                return Capabilities(
                    source.hasCapability(NET_CAPABILITY_INTERNET),
                    source.hasCapability(NET_CAPABILITY_NOT_VPN),
                    source.hasCapability(NET_CAPABILITY_VALIDATED),
                    transports,
                )
            }
        }
    }

    class Selection(@JvmField val network: Network, dnsServers: List<@JvmSuppressWildcards InetAddress>) {
        @JvmField
        val dnsServers: List<InetAddress> = Collections.unmodifiableList(ArrayList(dnsServers))

        override fun equals(other: Any?): Boolean =
            other is Selection && network == other.network && dnsServers == other.dnsServers

        override fun hashCode(): Int = Objects.hash(network, dnsServers)
    }
}
