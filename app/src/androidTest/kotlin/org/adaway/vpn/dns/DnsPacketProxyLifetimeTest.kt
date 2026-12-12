package org.adaway.vpn.dns

import android.content.Context
import android.database.sqlite.SQLiteDatabaseLockedException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.AdAwayApplication
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.entity.HostEntry
import org.adaway.db.entity.ListType
import org.adaway.model.vpn.VpnModel
import org.adaway.vpn.VpnSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pcap4j.packet.IpPacket
import org.pcap4j.packet.UdpPacket
import org.xbill.DNS.Flags
import org.xbill.DNS.Message
import org.xbill.DNS.Rcode
import org.xbill.DNS.Section
import java.lang.reflect.Proxy
import java.net.DatagramPacket
import java.net.InetAddress
import java.util.Optional
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

@RunWith(AndroidJUnit4::class)
class DnsPacketProxyLifetimeTest : DnsPacketProxy.EventLoop {
    private val active = AtomicBoolean(true)
    private val session = VpnSession()
    private val writes = mutableListOf<Message>()
    private val upstream = mutableListOf<Pair<Message, Consumer<ByteArray>>>()
    private var matched = 0

    @Test
    fun lockedDatabaseFailsLocallyThenRetriesTheSameHostWithoutCachingFailure() {
        var reads = 0
        val proxy = proxy {
            if (++reads == 1) throw SQLiteDatabaseLockedException("Busy")
            HostEntry().apply { host = it; type = ListType.BLOCKED }
        }
        val request = DnsPacketTestFixtures.buildIpv4DnsQueryPacket("blocked.invalid")
        proxy.handleDnsRequest(request)
        assertEquals(Rcode.SERVFAIL, writes.single().rcode)
        assertEquals(0L, session.blockedRequests)
        proxy.handleDnsRequest(request)
        assertEquals(2, reads)
        assertEquals(2, writes.size)
        assertEquals(Rcode.NOERROR, writes.last().rcode)
        assertEquals(1, writes.last().header.getCount(Section.AUTHORITY))
        assertEquals(1L, session.blockedRequests)
        assertTrue(upstream.isEmpty())
    }

    @Test
    fun retiringDuringALookupDiscardsTheLateAllowDecision() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val proxy = proxy {
            entered.countDown()
            check(release.await(5, SECONDS))
            HostEntryDao.createAllowedEntry(it)
        }
        val request = DnsPacketTestFixtures.buildIpv4DnsQueryPacket("late.invalid")
        val executor = Executors.newSingleThreadExecutor()
        try {
            val lookup = executor.submit { proxy.handleDnsRequest(request) }
            assertTrue(entered.await(5, SECONDS))
            active.set(false)
            release.countDown()
            lookup.get(5, SECONDS)
            assertTrue(upstream.isEmpty())
            assertTrue(writes.isEmpty())
        } finally {
            release.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(5, SECONDS))
        }
    }

    @Test
    fun onlyAMatchingReplyFromTheActiveTunnelSignalsProgress() {
        val proxy = proxy { HostEntryDao.createAllowedEntry(it) }
        for (host in listOf("wrong.invalid", "valid.invalid", "late.invalid")) {
            proxy.handleDnsRequest(DnsPacketTestFixtures.buildIpv4DnsQueryPacket(host))
        }
        assertEquals(3, upstream.size)
        assertEquals(0, matched)
        fun deliver(index: Int, mismatch: Boolean = false) {
            val (request, callback) = upstream[index]
            val reply = Message(request.header.id xor (if (mismatch) 1 else 0))
            reply.header.setFlag(Flags.QR.toInt())
            reply.addRecord(request.question, Section.QUESTION)
            callback.accept(reply.toWire())
        }
        deliver(0, mismatch = true)
        assertEquals(0, matched)
        assertTrue(writes.isEmpty())
        deliver(1)
        assertEquals(1, matched)
        active.set(false)
        deliver(2)
        assertEquals(1, matched)
        assertEquals(upstream[1].first.question, writes.single().question)
    }

    private fun proxy(resolve: (String) -> HostEntry): DnsPacketProxy {
        val dao = Proxy.newProxyInstance(
            HostEntryDao::class.java.classLoader, arrayOf(HostEntryDao::class.java),
        ) { _, method, args ->
            check(method.name == "resolveEntry")
            resolve(args[0] as String)
        } as HostEntryDao
        val model = VpnModel(ApplicationProvider.getApplicationContext(), dao)
        val app = object : AdAwayApplication() {
            override fun getApplicationContext(): Context = this
            override fun getAdBlockModel(): VpnModel = model
        }
        val mapper = object : DnsServerMapper() {
            override fun getDnsServerFromFakeAddress(fakeDnsAddress: InetAddress?): Optional<InetAddress> =
                Optional.of(InetAddress.getLoopbackAddress())
        }
        return DnsPacketProxy(this, mapper, session, active::get) { matched++ }.also { it.initialize(app) }
    }

    override fun forwardPacket(packet: DatagramPacket) {
        error("Unexpected empty datagram")
    }

    override fun forwardPacket(packet: DatagramPacket, callback: Consumer<ByteArray>) {
        upstream.add(Message(packet.data) to callback)
    }

    override fun queueDeviceWrite(packet: IpPacket) {
        val payload = requireNotNull((packet.payload as UdpPacket).payload)
        writes.add(Message(payload.rawData))
    }
}
