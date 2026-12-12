package org.adaway.vpn.dns

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

class DnsResponseBufferTest {
    @Test
    fun reusingBufferPreservesEarlierRepliesAndErasesReceivedBytes() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val buffer = ByteArray(65_535)
        DatagramSocket(0, loopback).use { receiver ->
            receiver.soTimeout = 2_000
            DatagramSocket(0, loopback).use { sender ->
                fun roundTrip(payload: ByteArray): ByteArray {
                    sender.send(DatagramPacket(payload, payload.size, loopback, receiver.localPort))
                    return DnsQuery.receiveResponse(receiver, buffer)
                }

                val large = ByteArray(4096) { 0x55 }
                val small = byteArrayOf(1, 2, 3)
                val first = roundTrip(large)
                assertArrayEquals(ByteArray(buffer.size), buffer)
                val second = roundTrip(small)
                assertArrayEquals(large, first)
                assertArrayEquals(small, second)
                assertArrayEquals(ByteArray(buffer.size), buffer)
            }
        }
    }

    @Test
    fun failedReceiveDoesNotLeavePartialDataInBuffer() {
        val buffer = ByteArray(256)
        object : DatagramSocket() {
            override fun receive(packet: DatagramPacket) {
                packet.data[0] = 42
                throw IOException("Interrupted receive")
            }
        }.use { socket ->
            assertThrows(IOException::class.java) { DnsQuery.receiveResponse(socket, buffer) }
            assertArrayEquals(ByteArray(buffer.size), buffer)
        }
    }
}
