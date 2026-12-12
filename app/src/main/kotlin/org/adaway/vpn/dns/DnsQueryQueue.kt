package org.adaway.vpn.dns

import android.system.StructPollfd
import java.io.IOException
import java.net.DatagramSocket
import java.util.LinkedList
import java.util.Queue
import java.util.function.Consumer
import java.util.function.LongSupplier
import timber.log.Timber

/**
 * Pending DNS queries in arrival order, bounded by age and count.
 *
 * @author Bruce BUJON
 */
class DnsQueryQueue internal constructor(
    private val queries: Queue<PendingDnsQuery>,
    private val currentTimeSeconds: LongSupplier,
) : AutoCloseable {
    // One worker drains the queue serially. Only independent copies reach callbacks.
    private val responseBuffer = ByteArray(65_535)

    constructor() : this(LinkedList(), { System.nanoTime() / 1_000_000_000L })

    @Throws(IOException::class)
    fun addQuery(socket: DatagramSocket, callback: Consumer<ByteArray>) {
        addQuery(DnsQuery(socket, callback, currentTimeSeconds.asLong))
    }

    @JvmName("addQuery")
    internal fun addQuery(query: PendingDnsQuery) {
        clearTimedOutQueries()
        while (queries.size >= DNS_MAXIMUM_WAITING) {
            Timber.d("Dropping oldest DNS query at capacity.")
            queries.remove().close()
        }
        queries.add(query)
    }

    private fun clearTimedOutQueries() {
        val oldestAllowedTime = currentTimeSeconds.asLong - DNS_TIMEOUT_SEC
        while (queries.peek()?.isOlderThan(oldestAllowedTime) == true) {
            Timber.d("DNS query timed out.")
            queries.remove().close()
        }
    }

    fun size() = queries.size

    fun getQueryFds(): Array<StructPollfd> {
        clearTimedOutQueries()
        val iterator = queries.iterator()
        return Array(queries.size) { iterator.next().pollfd }
    }

    fun handleResponses() {
        clearTimedOutQueries()
        val iterator = queries.iterator()
        for (query in iterator) {
            if (query.isAnswered) {
                iterator.remove()
                query.handleResponse(responseBuffer)
            }
        }
    }

    override fun close() {
        while (true) {
            val query = queries.poll() ?: return
            query.close()
        }
    }

    companion object {
        private const val DNS_MAXIMUM_WAITING = 1024
        internal const val DNS_TIMEOUT_SEC = 10L
    }
}
