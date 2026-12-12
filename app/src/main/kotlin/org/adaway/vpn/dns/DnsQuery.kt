package org.adaway.vpn.dns

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants.POLLERR
import android.system.OsConstants.POLLHUP
import android.system.OsConstants.POLLIN
import android.system.OsConstants.POLLNVAL
import android.system.StructPollfd
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.util.function.Consumer
import timber.log.Timber

/**
 * A DNS query and the descriptors it owns until completion or cancellation.
 *
 * @author Bruce BUJON
 */
internal class DnsQuery @Throws(IOException::class) constructor(
    private val socket: DatagramSocket,
    private val callback: Consumer<ByteArray>,
    private val createdAtSeconds: Long,
) : PendingDnsQuery() {
    private val socketDescriptor: ParcelFileDescriptor
    private val legacySocketReference: ParcelFileDescriptor?
    override val pollfd = StructPollfd()

    init {
        val reference = ParcelFileDescriptor.fromDatagramSocket(socket)
            ?: throw IOException("DNS socket has no file descriptor.")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Pre-29 the wrapper aliases the socket. Keep it alive and poll a duplicate.
            legacySocketReference = reference
            socketDescriptor = try {
                reference.dup()
            } catch (e: IOException) {
                socket.close()
                reference.closeSafely()
                throw e
            }
        } else {
            legacySocketReference = null
            socketDescriptor = reference
        }
        pollfd.fd = socketDescriptor.fileDescriptor
        pollfd.events = POLLIN.toShort()
    }

    override fun isOlderThan(timestamp: Long) = createdAtSeconds < timestamp

    override val isAnswered: Boolean
        get() = hasEvent(POLLIN or POLLERR or POLLHUP or POLLNVAL)

    private fun hasEvent(mask: Int) = (pollfd.revents.toInt() and mask) != 0

    override fun handleResponse(buffer: ByteArray) {
        try {
            if (hasEvent(POLLIN)) callback.accept(receiveResponse(socket, buffer))
        } catch (e: IOException) {
            Timber.w("Could not handle DNS response: %s.", e.javaClass.simpleName)
        } finally {
            close()
        }
    }

    override fun close() {
        socket.close()
        socketDescriptor.closeSafely()
        // Close the alias only after the socket invalidates its shared descriptor. Never detach it.
        legacySocketReference?.closeSafely()
    }

    private fun ParcelFileDescriptor.closeSafely() {
        try {
            close()
        } catch (e: IOException) {
            Timber.w("Could not close DNS query descriptor: %s.", e.javaClass.simpleName)
        }
    }

    companion object {
        @JvmStatic
        @Throws(IOException::class)
        fun receiveResponse(socket: DatagramSocket, buffer: ByteArray): ByteArray {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
                return buffer.copyOf(packet.length)
            } finally {
                buffer.fill(0, 0, packet.length)
            }
        }
    }
}
