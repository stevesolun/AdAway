package org.adaway.vpn.worker

import android.os.SystemClock
import timber.log.Timber
import java.util.function.LongSupplier

/**
 * Limits how often the VPN worker attempts to establish a connection.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal class VpnConnectionThrottler(
    private val elapsedRealtime: LongSupplier,
    private val sleeper: Sleeper,
) {
    private var timeoutMs = INITIAL_TIMEOUT_MS
    private var lastAttemptMs: Long? = null

    constructor() : this(SystemClock::elapsedRealtime, Thread::sleep)

    @JvmOverloads
    @Throws(InterruptedException::class)
    fun throttle(minimumDelayMs: Long = 0L) {
        val now = elapsedRealtime.asLong
        val previous = lastAttemptMs
        if (previous == null) {
            lastAttemptMs = now
            return
        }

        val elapsedMs = now - previous
        val rapidRetry = elapsedMs < timeoutMs
        val nextTimeoutMs = when {
            rapidRetry -> minOf(timeoutMs * 2, MAXIMUM_TIMEOUT_MS)
            elapsedMs > MAXIMUM_TIMEOUT_MS -> INITIAL_TIMEOUT_MS
            else -> maxOf(timeoutMs / 4, INITIAL_TIMEOUT_MS)
        }
        // A watchdog timeout already spent seconds waiting for a reply. Apply its penalty
        // from the failure, without stacking sleeps on top of the normal attempt backoff.
        val delayMs = maxOf(minimumDelayMs, if (rapidRetry) nextTimeoutMs - elapsedMs else 0L)
        if (delayMs > 0) {
            Timber.d("Delaying VPN connection by %dms.", delayMs)
            sleeper.sleep(delayMs)
        }
        lastAttemptMs = if (delayMs > 0) elapsedRealtime.asLong else now
        timeoutMs = nextTimeoutMs
    }

    fun interface Sleeper {
        @Throws(InterruptedException::class)
        fun sleep(millis: Long)
    }

    private companion object {
        private const val INITIAL_TIMEOUT_MS = 1_000L
        private const val MAXIMUM_TIMEOUT_MS = 128_000L
    }
}
