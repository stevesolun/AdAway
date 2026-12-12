package org.adaway.vpn

import java.util.concurrent.atomic.AtomicLong

/** Aggregate only. Workers keep their own session reference across network handoffs. */
class VpnSession internal constructor() {
    private val blocked = AtomicLong()

    val blockedRequests: Long
        get() = blocked.get()

    internal fun recordBlock() {
        blocked.incrementAndGet()
    }

    companion object {
        @Volatile
        internal var current: VpnSession? = null
            private set

        // Only the service looper owns session lifetime. A retiring worker can never
        // credit a late response to a subsequent session.
        internal fun start() {
            current = VpnSession()
        }

        internal fun stop() {
            current = null
        }
    }
}
