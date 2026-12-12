/*
 * Derived from dns66:
 * Copyright (C) 2016-2019 Julian Andres Klode <jak@jak-linux.org>
 *
 * Derived from AdBuster:
 * Copyright (C) 2016 Daniel Brodie <dbrodie@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.vpn.worker

import android.net.Network
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.ENETUNREACH
import android.system.OsConstants.EPERM
import android.system.OsConstants.POLLERR
import android.system.OsConstants.POLLHUP
import android.system.OsConstants.POLLIN
import android.system.OsConstants.POLLNVAL
import android.system.OsConstants.POLLOUT
import android.system.StructPollfd
import org.adaway.helper.PreferenceHelper
import org.adaway.vpn.VpnService
import org.adaway.vpn.VpnSession
import org.adaway.vpn.VpnStatus.RECONNECTING_NETWORK_ERROR
import org.adaway.vpn.VpnStatus.RUNNING
import org.adaway.vpn.VpnStatus.STARTING
import org.adaway.vpn.VpnStatus.STOPPED
import org.adaway.vpn.VpnStatus.STOPPING
import org.adaway.vpn.dns.DnsPacketProxy
import org.adaway.vpn.dns.DnsQueryQueue
import org.adaway.vpn.dns.DnsServerMapper
import org.pcap4j.packet.IpPacket
import timber.log.Timber
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/** Runs the tunnel event loop and connection monitor for one upstream network snapshot. */
open class VpnWorker(
    private val vpnService: VpnService,
    network: Network?,
    dnsServers: List<@JvmSuppressWildcards InetAddress>,
) : DnsPacketProxy.EventLoop {
    private val deviceWrites = ConcurrentLinkedQueue<ByteArray>()
    private val dnsQueryQueue = DnsQueryQueue()
    private val dnsServerMapper = DnsServerMapper(network, dnsServers)
    private val upstreamNetwork: Network? = network
    private val connectionThrottler = VpnConnectionThrottler()
    private val connectionMonitor = VpnConnectionMonitor { vpnService.requestReconnect(this) }
    private val vpnWatchDog = VpnWatchdog(::protectWatchdogSocket)
    private val dnsPacketProxy = DnsPacketProxy(
        this, dnsServerMapper, VpnSession.current, ::isActive, vpnWatchDog::onDnsResponse,
    )
    private val packetProcessor = VpnPacketProcessor(deviceWrites, dnsPacketProxy::handleDnsRequest)

    private val executor = AtomicReference<ExecutorService?>()
    private val started = AtomicBoolean(false)
    private val vpnNetworkInterface = AtomicReference<ParcelFileDescriptor?>()
    private val sendingSocket = AtomicReference<DatagramSocket?>()

    constructor(vpnService: VpnService) : this(vpnService, null, emptyList())

    @Synchronized
    open fun start() {
        if (started.get()) {
            Timber.d("VPN worker already started; restarting.")
            stop()
        }
        started.set(true)
        Timber.d("Starting VPN thread…")
        val exec = Executors.newFixedThreadPool(2)
        setExecutor(exec)
        exec.submit { work() }
        exec.submit { connectionMonitor.monitor() }
        Timber.i("VPN thread started.")
    }

    @Synchronized
    open fun stop() {
        Timber.d("Stopping VPN thread.")
        started.set(false)
        connectionMonitor.stop()
        sendingSocket.getAndSet(null)?.close()
        forceCloseTunnel()
        setExecutor(null)
        Timber.i("VPN thread stopped.")
    }

    private fun setExecutor(next: ExecutorService?) {
        val previous = executor.getAndSet(next) ?: return
        Timber.d("Shutting down VPN executor…")
        previous.shutdownNow()
        try {
            if (!previous.awaitTermination(2, TimeUnit.SECONDS)) {
                Timber.d("VPN executor did not terminate quickly.")
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        Timber.d("VPN executor shut down.")
    }

    private fun forceCloseTunnel() {
        val tunnel = vpnNetworkInterface.getAndSet(null) ?: return
        try {
            tunnel.close()
        } catch (e: IOException) {
            Timber.w(e, "Failed to close VPN network interface.")
        }
    }

    private fun work() {
        try {
            workUntilStopped()
        } catch (e: RuntimeException) {
            Timber.e(e, "VPN worker stopped after an unexpected failure.")
        } finally {
            started.set(false)
            // The monitor may have claimed recovery but not yet posted to the service.
            val reconnectPending = connectionMonitor.reconnectPending
            if (!reconnectPending) connectionMonitor.stop()
            forceCloseTunnel()
            dnsQueryQueue.close()
            deviceWrites.clear()
            if (!reconnectPending) vpnService.notifyVpnStatus(this, STOPPED)
        }
    }

    private fun isActive() =
        !Thread.currentThread().isInterrupted && started.get() && !connectionMonitor.reconnectPending

    private fun workUntilStopped() {
        Timber.d("Starting work…")
        dnsPacketProxy.initialize(vpnService)
        vpnWatchDog.initialize(PreferenceHelper.getVpnWatchdogEnabled(vpnService))
        while (isActive()) {
            try {
                connectionThrottler.throttle(vpnWatchDog.retryDelayMs)
                if (!isActive()) break
                vpnService.notifyVpnStatus(this, STARTING)
                runVpn()
                if (connectionMonitor.reconnectPending) break
                Timber.i("Told to stop")
                vpnService.notifyVpnStatus(this, STOPPING)
                break
            } catch (e: InterruptedException) {
                Timber.d(e, "VPN connection attempt interrupted.")
                Thread.currentThread().interrupt()
                break
            } catch (e: SecurityException) {
                Timber.w(e, "VPN permission is no longer available.")
                break
            } catch (e: Exception) {
                if (e !is VpnNetworkException && e !is IOException && e !is IllegalStateException) throw e
                if (!isActive()) break
                Timber.w(e, "Network exception in vpn thread, reconnecting…")
                vpnService.notifyVpnStatus(this, RECONNECTING_NETWORK_ERROR)
            }
        }
        Timber.d("Exiting work.")
    }

    @Throws(IOException::class, VpnNetworkException::class, InterruptedException::class)
    private fun runVpn() {
        val packet = ByteArray(MAX_PACKET_SIZE)
        try {
            val tunnel = VpnBuilder.establish(vpnService, dnsServerMapper, upstreamNetwork) { isActive() }
            tunnel.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    FileOutputStream(pfd.fileDescriptor).use { output ->
                        // Publish before checking for a concurrent stop, which closes the tunnel.
                        vpnNetworkInterface.set(pfd)
                        if (!isActive()) return
                        connectionMonitor.initialize()
                        try {
                            if (!isActive()) return
                            vpnWatchDog.setTarget(dnsServerMapper.getDefaultDnsServerAddress())
                            vpnService.notifyVpnStatus(this, RUNNING)
                            while (isActive()) {
                                if (!doOne(input, output, packet)) break
                            }
                        } finally {
                            // Retire this check before closing the descriptor can make it fail.
                            connectionMonitor.clearNetworkInterface()
                        }
                    }
                }
            }
        } finally {
            vpnNetworkInterface.set(null)
            dnsQueryQueue.close()
            deviceWrites.clear()
        }
    }

    @Throws(IOException::class, VpnNetworkException::class)
    private fun doOne(input: FileInputStream, output: FileOutputStream, packet: ByteArray): Boolean {
        val deviceWaitingToWrite = packetProcessor.hasDeviceWrites()
        val deviceFd = StructPollfd().apply {
            fd = input.fd
            events = if (deviceWaitingToWrite) (POLLIN or POLLOUT).toShort() else POLLIN.toShort()
        }
        val queryFds = dnsQueryQueue.getQueryFds()
        val polls = arrayOfNulls<StructPollfd>(queryFds.size + 1)
        polls[0] = deviceFd
        queryFds.copyInto(polls, destinationOffset = 1)

        Timber.d("doOne: Polling %d file descriptors.", polls.size)
        val watchdogTimeout = vpnWatchDog.getPollTimeout(queryFds.size)
        try {
            // Bound idle waits so cancellation and query expiry do not depend on traffic.
            Os.poll(polls, boundedPollTimeout(watchdogTimeout))
        } catch (e: ErrnoException) {
            throw IOException("Failed to wait for event on file descriptors. Error number: ${e.errno}", e)
        }
        if (!isActive()) return false
        val ready = deviceFd.revents.toInt()
        if ((ready and (POLLERR or POLLHUP or POLLNVAL)) != 0) {
            throw IOException("VPN tunnel is no longer available.")
        }

        // A device read may enqueue a new query and evict sockets from this poll.
        dnsQueryQueue.handleResponses()
        if (!isActive()) return false
        vpnWatchDog.onPoll(deviceWaitingToWrite && (ready and POLLOUT) == 0, dnsQueryQueue.size())
        if ((ready and POLLOUT) != 0) packetProcessor.writeToDevice(output)
        if ((ready and POLLIN) != 0) return packetProcessor.readPacketFromDevice(input, packet) != -1
        return true
    }

    @Throws(IOException::class)
    override fun forwardPacket(packet: DatagramPacket) {
        if (!isActive()) return
        try {
            openDnsSocket(packet, vpnService::protect, dnsServerMapper::bindSocket).use { socket ->
                sendIfActive(socket, packet)
            }
        } catch (e: IOException) {
            throw IOException("Failed to forward packet.", e)
        }
    }

    @Throws(IOException::class)
    override fun forwardPacket(packet: DatagramPacket, callback: Consumer<ByteArray>) {
        if (!isActive()) return
        val socket = openDnsSocket(packet, vpnService::protect, dnsServerMapper::bindSocket)
        try {
            if (!sendIfActive(socket, packet)) {
                socket.close()
                return
            }
            // Only a successfully queued query owns the socket until response or expiry.
            dnsQueryQueue.addQuery(socket, callback)
            vpnWatchDog.onQuerySent()
        } catch (e: IOException) {
            socket.close()
            val errno = (e.cause as? ErrnoException)?.errno
            if (errno == ENETUNREACH || errno == EPERM) {
                throw IOException("Cannot send message:", e)
            }
            Timber.w(e, "handleDnsRequest: Could not send packet to upstream")
        } catch (e: RuntimeException) {
            socket.close()
            throw e
        }
    }

    // Publish before the last activity check: stop can close a racing send without
    // waiting for protection, network binding or the send itself under a service lock.
    private fun sendIfActive(socket: DatagramSocket, packet: DatagramPacket): Boolean {
        sendingSocket.set(socket)
        try {
            if (!isActive()) return false
            socket.send(packet)
            return isActive()
        } finally {
            sendingSocket.compareAndSet(socket, null)
        }
    }

    private fun protectWatchdogSocket(socket: DatagramSocket): Boolean {
        if (!isActive() || !vpnService.protect(socket)) return false
        return try {
            dnsServerMapper.bindSocket(socket)
            isActive()
        } catch (e: IOException) {
            Timber.w(e, "Failed to bind check-alive socket to upstream network.")
            false
        }
    }

    override fun queueDeviceWrite(packet: IpPacket) {
        packetProcessor.queueDeviceWrite(packet)
    }

    internal fun interface SocketBinder {
        @Throws(IOException::class)
        fun bind(socket: DatagramSocket)
    }

    companion object {
        // The MTU is a signed short.
        private const val MAX_PACKET_SIZE = Short.MAX_VALUE.toInt()
        internal const val MAX_POLL_MS = 1_000

        @JvmStatic
        fun isIdlePollTimeout(deviceWaitingToWrite: Boolean, pendingDnsQueries: Int): Boolean =
            !deviceWaitingToWrite && pendingDnsQueries == 0

        @JvmStatic
        fun boundedPollTimeout(watchdogTimeout: Int): Int =
            if (watchdogTimeout < 0) MAX_POLL_MS else minOf(MAX_POLL_MS, watchdogTimeout)

        @JvmStatic
        @JvmName("openDnsSocket")
        @JvmOverloads
        @Throws(IOException::class)
        internal fun openDnsSocket(
            packet: DatagramPacket,
            protector: SocketProtector,
            binder: SocketBinder = SocketBinder {},
        ): DatagramSocket {
            val socket = DatagramSocket()
            try {
                if (!protector.protect(socket)) {
                    throw IOException("Failed to protect DNS socket from the VPN.")
                }
                binder.bind(socket)
                // Accept replies only from the intended resolver and port.
                socket.connect(packet.address, packet.port)
                return socket
            } catch (e: Exception) {
                socket.close()
                throw e
            }
        }
    }
}
