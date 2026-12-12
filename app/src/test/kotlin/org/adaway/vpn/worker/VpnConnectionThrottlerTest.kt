package org.adaway.vpn.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class VpnConnectionThrottlerTest {
    private var nowMs = 0L
    private var delayMs: Long? = null
    private var oversleepMs = 0L
    private val throttler = VpnConnectionThrottler({ nowMs }) {
        delayMs = it
        nowMs += it + oversleepMs
    }

    private fun delayAfter(elapsedMs: Long): Long? {
        nowMs += elapsedMs
        delayMs = null
        throttler.throttle()
        return delayMs
    }

    @Test
    fun firstAttemptAtBootIsFreeAndRapidRetriesWaitOnlyTheRemainingTime() {
        assertNull(delayAfter(0))
        assertEquals(1_750L, delayAfter(250))
        assertEquals(2_250L, delayAfter(1_750))
        assertEquals(5_750L, delayAfter(2_250))
    }

    @Test
    fun repeatedShortFailuresBackOffFromTheActualAttemptThroughTheCap() {
        assertNull(delayAfter(0))
        for (interval in listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 128_000L, 128_000L)) {
            val previousAttempt = nowMs
            assertEquals(interval - 100L, delayAfter(100))
            assertEquals(previousAttempt + interval, nowMs)
        }
    }

    @Test
    fun schedulerDelayDuringSleepDoesNotLookLikeAHealthyConnection() {
        assertNull(delayAfter(0))
        oversleepMs = 5_000
        assertEquals(1_900L, delayAfter(100))
        assertEquals(7_000L, nowMs)
        assertEquals(3_900L, delayAfter(100))
    }

    @Test
    fun reachingTimeoutAllowsImmediateRetryAndQuartersTheBackoff() {
        assertNull(delayAfter(0))
        assertEquals(1_500L, delayAfter(500))
        assertEquals(2_500L, delayAfter(1_500))
        assertEquals(5_500L, delayAfter(2_500))
        assertNull(delayAfter(8_000))
        // The timeout is now 2s, not the initial 1s.
        assertEquals(2_500L, delayAfter(1_500))
    }

    @Test
    fun rapidRetriesAreCappedAndLongIdleResetsTheBackoff() {
        assertNull(delayAfter(0))
        var elapsed = 500L
        repeat(7) {
            elapsed = requireNotNull(delayAfter(elapsed))
        }
        assertEquals(128_000L - elapsed, delayAfter(elapsed))
        assertNull(delayAfter(128_001))
        assertNull(delayAfter(1_000))
        assertEquals(1_500L, delayAfter(500))
    }

    @Test
    fun interruptedWaitReachesWorker() {
        val interrupted = VpnConnectionThrottler({ 0L }) { throw InterruptedException() }
        interrupted.throttle()
        assertThrows(InterruptedException::class.java) { interrupted.throttle() }
    }
}
