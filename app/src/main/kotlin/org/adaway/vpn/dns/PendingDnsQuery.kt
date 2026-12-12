package org.adaway.vpn.dns

import android.system.StructPollfd

internal abstract class PendingDnsQuery : AutoCloseable {
    abstract val pollfd: StructPollfd
    abstract val isAnswered: Boolean

    abstract fun isOlderThan(timestamp: Long): Boolean
    abstract fun handleResponse(buffer: ByteArray)
    abstract override fun close()
}
