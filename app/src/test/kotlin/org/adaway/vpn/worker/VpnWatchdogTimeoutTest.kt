package org.adaway.vpn.worker

import android.system.StructPollfd
import org.adaway.vpn.dns.DnsQueryQueue
import org.adaway.vpn.dns.PendingDnsQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.LinkedList
import java.util.function.LongSupplier

class VpnWatchdogTimeoutTest {
    private val target = InetAddress.getLoopbackAddress()
    private var nowMs = 0L
    private val watchdog = object : VpnWatchdog(elapsedMs = LongSupplier { nowMs }) {
        var probes = 0
        var failure: IOException? = null
        var lastSocket: DatagramSocket? = null

        override fun newDatagramSocket(): DatagramSocket {
            return object : DatagramSocket(null as SocketAddress?) {
                override fun send(packet: DatagramPacket) {
                    assertEquals(target, packet.address)
                    assertEquals(53, packet.port)
                    assertEquals(0, packet.length)
                    failure?.let { throw it }
                    probes++
                }
            }.also { lastSocket = it }
        }
    }

    @Test
    fun disabledOrUntargetedWatchdogDoesNotOpenASocket() {
        watchdog.initialize(true)
        watchdog.sendPacket()
        watchdog.setTarget(target)
        watchdog.initialize(false)
        watchdog.sendPacket()
        watchdog.handleTimeout()
        assertEquals(-1, watchdog.getPollTimeout())
        assertNull(watchdog.lastSocket)
    }

    @Test
    fun aResponseBeforeTheProbeCannotClearTheNextWait() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        assertEquals(1_000, watchdog.getPollTimeout())
        watchdog.onDnsResponse()
        watchdog.handleTimeout()
        assertEquals(7_000, watchdog.getPollTimeout())
        assertThrows(VpnNetworkException::class.java) { watchdog.handleTimeout() }
        assertEquals(1, watchdog.probes)
    }

    @Test
    fun successfulProbesGrowThePollTimeoutUpToItsLimit() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        for (expected in listOf(4_000, 16_000, 64_000, 256_000, 1_024_000, 4_096_000, 4_096_000)) {
            watchdog.handleTimeout()
            assertEquals(7_000, watchdog.getPollTimeout())
            watchdog.onDnsResponse()
            assertEquals(expected, watchdog.getPollTimeout())
        }
    }

    @Test
    fun continuousClientQueriesCannotPostponeTheUpstreamDeadline() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        watchdog.onQuerySent()
        repeat(79) { index ->
            nowMs += 100
            watchdog.onPoll(false, index + 1)
            watchdog.onQuerySent()
        }
        assertEquals(1, watchdog.probes)
        nowMs += 100
        assertThrows(VpnNetworkException::class.java) { watchdog.onPoll(false, 80) }
    }

    @Test
    fun oneMatchedReplyCancelsTheProbeEvenWithAnotherQueryPending() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        watchdog.onQuerySent()
        watchdog.onQuerySent()
        nowMs = 1_000
        watchdog.onPoll(false, 2)
        assertEquals(1, watchdog.probes)
        nowMs = 1_500
        watchdog.onDnsResponse()
        watchdog.onPoll(false, 1)
        nowMs = 9_500
        watchdog.onPoll(false, 1)
        assertEquals(1, watchdog.probes)
        watchdog.onQuerySent()
        nowMs += 2_000
        watchdog.onPoll(false, 1)
        assertEquals(2, watchdog.probes)
    }

    @Test
    fun stalledDeviceWriteCannotLendItsProbeDeadlineToANewQuery() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        watchdog.onPoll(true, 0)
        nowMs = 1_000
        watchdog.onPoll(true, 0)
        assertEquals(1, watchdog.probes)
        nowMs = 7_900
        watchdog.onQuerySent()
        nowMs = 8_000
        watchdog.onPoll(false, 1)
        assertEquals(1, watchdog.probes)
        nowMs = 9_900
        watchdog.onPoll(false, 1)
        assertEquals(2, watchdog.probes)
    }

    @Test
    fun repeatedTimeoutsDelayTheNextAttemptUntilAValidReplyResetsThePenalty() {
        val throttler = VpnConnectionThrottler({ nowMs }) { nowMs += it }
        watchdog.initialize(true)
        throttler.throttle()
        repeat(27) { attempt ->
            watchdog.setTarget(target)
            watchdog.onQuerySent()
            nowMs += 1_000
            watchdog.onPoll(false, 1)
            nowMs += 7_000
            assertThrows(VpnNetworkException::class.java) { watchdog.onPoll(false, 1) }
            val failureTime = nowMs
            throttler.throttle(watchdog.retryDelayMs)
            assertEquals(minOf((attempt + 1) * 200L, 5_000L), nowMs - failureTime)
        }
        watchdog.setTarget(target)
        watchdog.onQuerySent()
        watchdog.onDnsResponse()
        assertEquals(0L, watchdog.retryDelayMs)
    }

    @Test
    fun isolatedDnsLossStillTriggersRecoveryBeforeExpiryAfterProbeBackoff() {
        assertIsolatedLoss(0L)
    }

    @Test
    fun earlyWakeupsCannotPushTheProbeOrReplyDeadlinePastQueueExpiry() {
        // The queue rounds creation down to whole seconds. Wake early in both phases.
        assertIsolatedLoss(900L, 1_900L, 3_400L)
    }

    private fun assertIsolatedLoss(startMs: Long, vararg wakeups: Long) {
        nowMs = startMs
        watchdog.initialize(true)
        watchdog.setTarget(target)
        repeat(2) {
            watchdog.handleTimeout()
            watchdog.onPoll(false, 0)
        }
        assertEquals(16_000, watchdog.getPollTimeout())

        var closed = false
        val silent = object : PendingDnsQuery() {
            override val pollfd: StructPollfd get() = error("No platform poll in this fixture")
            override val isAnswered = false
            override fun isOlderThan(timestamp: Long) = startMs / 1_000 < timestamp
            override fun handleResponse(buffer: ByteArray) {
                error("Unexpected reply")
            }
            override fun close() { closed = true }
        }
        DnsQueryQueue(LinkedList(), { nowMs / 1_000 }).use { queue ->
            queue.addQuery(silent)
            watchdog.onQuerySent()
            var probeAtMs = -1L
            val failure = assertThrows(VpnNetworkException::class.java) {
                repeat(12) {
                    val timeout = VpnWorker.boundedPollTimeout(watchdog.getPollTimeout(queue.size()))
                    val nextEvent = wakeups.firstOrNull { it > nowMs - startMs }
                    nowMs = minOf(nowMs + timeout, nextEvent?.plus(startMs) ?: Long.MAX_VALUE)
                    // Apply the real queue's expiry policy before each timeout decision.
                    queue.handleResponses()
                    watchdog.onPoll(false, queue.size())
                    if (watchdog.probes == 3 && probeAtMs < 0) probeAtMs = nowMs
                }
            }
            assertEquals("Watchdog timed out", failure.message)
            assertEquals(3, watchdog.probes)
            assertEquals(startMs + 2_000L, probeAtMs)
            assertEquals(startMs + 9_000L, nowMs)
            assertEquals(1, queue.size())
            assertFalse(closed)
        }
        assertTrue(closed)
    }

    @Test
    fun expiredQueueAfterOversleepCannotHideAnUnansweredProbe() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        watchdog.onQuerySent()
        nowMs = 1_000
        watchdog.onPoll(false, 1)
        nowMs = 12_000
        assertEquals(0, watchdog.getPollTimeout(0))
        assertThrows(VpnNetworkException::class.java) { watchdog.onPoll(false, 0) }
        watchdog.onDnsResponse()
        watchdog.onPoll(false, 0)
        assertEquals(0L, watchdog.retryDelayMs)
    }

    @Test
    fun dnsCompletionAndTunnelReplacementCannotInheritAnOutstandingProbe() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        watchdog.onQuerySent()
        nowMs += 1_000
        watchdog.onPoll(false, 1)
        assertEquals(1, watchdog.probes)
        watchdog.onPoll(false, 0)
        nowMs += 60_000
        watchdog.onPoll(false, 0)
        watchdog.onPoll(true, 0)
        nowMs += 2_000
        watchdog.onPoll(true, 0)
        assertEquals(1, watchdog.probes)
        watchdog.onPoll(false, 0)
        watchdog.onQuerySent()
        nowMs += 2_000
        watchdog.onPoll(false, 1)
        assertEquals(7_000, watchdog.getPollTimeout(1))

        watchdog.setTarget(target)
        assertEquals(1_000, watchdog.getPollTimeout(1))
        watchdog.onQuerySent()
        nowMs += 1_000
        watchdog.onPoll(false, 1)
        assertEquals(3, watchdog.probes)
    }

    @Test
    fun idleOrDisabledPollingNeverProbesEvenAfterALongWait() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        nowMs += 60_000
        watchdog.onPoll(false, 0)
        watchdog.initialize(false)
        watchdog.onQuerySent()
        nowMs += 60_000
        watchdog.onPoll(true, 1)
        assertNull(watchdog.lastSocket)
    }

    @Test
    fun sendFailureClosesTheSocketWithoutWaitingForAReply() {
        watchdog.initialize(true)
        watchdog.setTarget(target)
        watchdog.failure = IOException("Network disappeared")
        val error = assertThrows(VpnNetworkException::class.java) { watchdog.sendPacket() }
        assertSame(watchdog.failure, error.cause)
        assertTrue(watchdog.lastSocket?.isClosed == true)
        assertEquals(1_000, watchdog.getPollTimeout())
    }
}
