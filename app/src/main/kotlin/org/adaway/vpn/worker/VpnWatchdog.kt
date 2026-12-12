/*
 * Derived from dns66:
 * Copyright (C) 2016-2019 Julian Andres Klode <jak@jak-linux.org>
 *
 * Parsing code derived from AdBuster:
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

import org.adaway.vpn.dns.DnsQueryQueue
import timber.log.Timber
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.util.function.LongSupplier

/** Tracks unanswered upstream work on the poll thread, independently of client traffic. */
internal open class VpnWatchdog @JvmOverloads constructor(
    private val socketProtector: SocketProtector = SocketProtector { true },
    private val elapsedMs: LongSupplier = LongSupplier { System.nanoTime() / 1_000_000L },
) {
    var retryDelayMs = 0L
        private set
    private var pendingSinceMs: Long? = null
    private var waitingOnWrite = false
    private var pollTimeout = POLL_TIMEOUT_START
    private var enabled = false
    private var checkAlivePacket: DatagramPacket? = null
    private var waitingForPacket = false

    @JvmOverloads
    fun getPollTimeout(pendingDnsQueries: Int = 0): Int {
        if (!enabled) return -1
        val interval = when {
            waitingForPacket -> POLL_TIMEOUT_WAITING
            pendingDnsQueries > 0 -> minOf(pollTimeout, DNS_PROBE_LIMIT_MS)
            else -> pollTimeout
        }
        // An unrelated event can wake either phase partway through its last poll.
        val since = pendingSinceMs ?: return interval
        return (interval - (elapsedMs.asLong - since)).coerceAtLeast(0L).toInt()
    }

    fun setTarget(target: InetAddress) {
        // A new tunnel has no outstanding probe or evidence of previous liveness.
        pollTimeout = POLL_TIMEOUT_START
        clearWait()
        checkAlivePacket = DatagramPacket(ByteArray(0), 0, target, 53)
    }

    fun initialize(enabled: Boolean) {
        pollTimeout = POLL_TIMEOUT_START
        retryDelayMs = 0L
        clearWait()
        this.enabled = enabled
        Timber.d("VPN watchdog initialized: enabled=%s", this.enabled)
    }

    fun onQuerySent() {
        if (enabled) startWait(forWrite = false)
    }

    private fun startWait(forWrite: Boolean) {
        if (pendingSinceMs != null && waitingOnWrite == forWrite) return
        waitingOnWrite = forWrite
        waitingForPacket = false
        pendingSinceMs = elapsedMs.asLong
    }

    /** Check on every poll: a steady stream of client requests need never time out in poll(). */
    @Throws(VpnNetworkException::class)
    fun onPoll(deviceWaitingToWrite: Boolean, pendingDnsQueries: Int) {
        if (!enabled) return
        // A matched response already cleared the wait. Expiry on a late wakeup did not.
        if (pendingDnsQueries == 0 && waitingForPacket && !waitingOnWrite && getPollTimeout() == 0) {
            handleTimeout()
        }
        if (VpnWorker.isIdlePollTimeout(deviceWaitingToWrite, pendingDnsQueries)) {
            clearWait()
            return
        }
        if (pendingDnsQueries == 0) startWait(forWrite = true)
        if (getPollTimeout(pendingDnsQueries) == 0) handleTimeout()
    }

    @Throws(VpnNetworkException::class)
    fun handleTimeout() {
        if (!enabled) return
        if (waitingForPacket) {
            retryDelayMs = minOf(retryDelayMs + RETRY_INCREMENT_MS, MAX_RETRY_MS)
            throw VpnNetworkException("Watchdog timed out")
        }

        pollTimeout = minOf(pollTimeout * POLL_TIMEOUT_GROW, POLL_TIMEOUT_END)
        sendPacket()
    }

    fun onDnsResponse() {
        // Older outstanding queries can expire individually. Re-arm on the next new query.
        retryDelayMs = 0L
        clearWait()
    }

    private fun clearWait() {
        pendingSinceMs = null
        waitingForPacket = false
    }

    @Throws(VpnNetworkException::class)
    fun sendPacket() {
        if (!enabled) return
        val packet = checkAlivePacket ?: return
        Timber.d("sendPacket: Sending packet, poll timeout is %d.", pollTimeout)

        try {
            newDatagramSocket().use { socket ->
                if (!socketProtector.protect(socket)) {
                    throw VpnNetworkException("Failed to protect check-alive socket.")
                }
                socket.send(packet)
                pendingSinceMs = elapsedMs.asLong
                waitingForPacket = true
            }
        } catch (e: IOException) {
            throw VpnNetworkException("Failed to send check-alive packet.", e)
        }
    }

    @Throws(SocketException::class)
    open fun newDatagramSocket(): DatagramSocket = DatagramSocket()

    private companion object {
        private const val POLL_TIMEOUT_START = 1_000
        private const val POLL_TIMEOUT_END = 4_096_000
        private const val POLL_TIMEOUT_WAITING = 7_000
        // Leave the full response window and one bounded poll before the queue expires.
        private const val DNS_PROBE_LIMIT_MS =
            DnsQueryQueue.DNS_TIMEOUT_SEC.toInt() * 1_000 - POLL_TIMEOUT_WAITING - VpnWorker.MAX_POLL_MS
        private const val POLL_TIMEOUT_GROW = 4
        private const val MAX_RETRY_MS = 5_000L
        private const val RETRY_INCREMENT_MS = 200L
    }
}
