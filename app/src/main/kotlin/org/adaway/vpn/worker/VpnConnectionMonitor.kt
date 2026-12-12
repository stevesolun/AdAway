package org.adaway.vpn.worker

import timber.log.Timber
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Monitors whether the VPN network interface is still up while the VPN is running.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
class VpnConnectionMonitor internal constructor(private val reconnect: Runnable?) {
    private val running = AtomicBoolean(true)

    private sealed interface State {
        class Watching(val isUp: () -> Boolean) : State
        object Reconnecting : State
    }

    private val state = AtomicReference<State?>()
    internal val reconnectPending: Boolean get() = state.get() === State.Reconnecting

    fun initialize() {
        Timber.d("Initializing connection monitor…")
        val current = findVpnNetworkInterface()
        watch { current.isUp }
        Timber.d("Connection monitor initialized to watch interface %s.", current.name)
    }

    internal fun watch(isUp: () -> Boolean) {
        check(state.compareAndSet(null, State.Watching(isUp))) { "VPN monitor already in use." }
    }

    internal fun checkConnection() {
        val current = state.get() as? State.Watching ?: return
        val up = try {
            current.isUp()
        } catch (e: SocketException) {
            Timber.w(e, "Failed to test VPN network interface.")
            false
        }
        // Claim recovery before posting. The worker can retry only if it retired this watch first.
        if (!up && state.compareAndSet(current, State.Reconnecting)) requestReconnect()
    }

    fun monitor() {
        try {
            while (running.get() && !Thread.currentThread().isInterrupted) {
                checkConnection()
                if (!running.get()) break
                Thread.sleep(CONNECTION_CHECK_DELAY_MS)
            }
        } catch (_: InterruptedException) {
            Timber.d("Stop monitoring.")
            Thread.currentThread().interrupt()
        }
    }

    /** Request recovery only once, through the owning service's lifecycle guard. */
    fun requestReconnect() {
        if (running.compareAndSet(true, false) && !Thread.currentThread().isInterrupted) {
            reconnect?.run()
        }
    }

    fun reset() {
        state.set(null)
        running.set(true)
    }

    fun clearNetworkInterface() {
        val current = state.get() as? State.Watching ?: return
        state.compareAndSet(current, null)
    }

    fun stop() {
        running.set(false)
        clearNetworkInterface()
    }

    private companion object {
        private const val CONNECTION_CHECK_DELAY_MS = 10_000L
        val TUNNEL_PATTERN = Regex("tun([0-9]+)")

        fun findVpnNetworkInterface(): NetworkInterface {
            try {
                var tunnel: NetworkInterface? = null
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    tunnel = pickLastVpnNetworkInterface(tunnel, interfaces.nextElement())
                }
                return checkNotNull(tunnel) { "Failed to find a network interface." }
            } catch (e: SocketException) {
                throw IllegalStateException("Failed to find VPN network interface.", e)
            }
        }

        fun pickLastVpnNetworkInterface(
            current: NetworkInterface?,
            other: NetworkInterface,
        ): NetworkInterface? {
            val candidate = TUNNEL_PATTERN.matchEntire(other.name) ?: return current
            if (current == null) return other

            val selected = TUNNEL_PATTERN.matchEntire(current.name)
            if (selected == null) {
                Timber.e("Current interface %s is no more a tunnel interface.", current.name)
                return other
            }
            return if (candidate.groupValues[1].toInt() > selected.groupValues[1].toInt()) other else current
        }
    }
}
