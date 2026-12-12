package org.adaway.vpn.dns

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DnsQueryCallbackTest {
    @Test
    fun throwingCallbackLeavesNoPendingQueryOrOpenDescriptor() {
        val loopback = InetAddress.getByName("127.0.0.1")
        DatagramSocket(0, loopback).use { receiver ->
            receiver.soTimeout = 2_000
            DnsQueryQueue().use { queue ->
                val failure = IllegalStateException("Callback failed")
                queue.addQuery(receiver) {
                    assertEquals(0, queue.size())
                    throw failure
                }
                val fds = queue.getQueryFds()
                val descriptor = fds.single().fd
                DatagramSocket(0, loopback).use { sender ->
                    sender.send(DatagramPacket(byteArrayOf(42), 1, loopback, receiver.localPort))
                }
                assertEquals(1, Os.poll(fds, 2_000))

                val thrown = assertThrows(IllegalStateException::class.java) { queue.handleResponses() }

                assertSame(failure, thrown)
                assertTrue(receiver.isClosed)
                assertFalse(descriptor.valid())
            }
        }
    }
}
