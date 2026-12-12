/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.vpn.worker

import org.pcap4j.packet.IpPacket
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Queue

internal class VpnPacketProcessor(
    private val deviceWrites: Queue<ByteArray>,
    private val dnsHandler: DnsHandler,
    private val packetMonitor: PacketMonitor? = null,
) {
    fun hasDeviceWrites(): Boolean = deviceWrites.isNotEmpty()

    @Throws(IOException::class)
    fun writeToDevice(outputStream: OutputStream) {
        try {
            // Shutdown can clear the queue. Poll once instead of checking then removing.
            while (true) {
                val packet = deviceWrites.poll() ?: return
                outputStream.write(packet)
            }
        } catch (error: IOException) {
            throw IOException("Failed to write to tunnel output stream.", error)
        }
    }

    @Throws(IOException::class)
    fun readPacketFromDevice(inputStream: InputStream, packet: ByteArray): Int {
        val length = inputStream.read(packet)
        if (length > 0) {
            // The worker reuses the buffer on the next read.
            val data = packet.copyOf(length)
            packetMonitor?.handlePacket(data)
            dnsHandler.handleDnsRequest(data)
        }
        return length
    }

    fun queueDeviceWrite(packet: IpPacket) {
        packet.rawData?.let { deviceWrites.add(it) }
    }

    fun interface DnsHandler {
        @Throws(IOException::class)
        fun handleDnsRequest(packetData: ByteArray)
    }

    fun interface PacketMonitor {
        fun handlePacket(packetData: ByteArray)
    }
}
