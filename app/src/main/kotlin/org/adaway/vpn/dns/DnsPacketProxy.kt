/*
 * Derived from dns66:
 * Copyright (C) 2016-2019 Julian Andres Klode <jak@jak-linux.org>
 *
 * Derived from AdBuster:
 * Copyright (C) 2016 Daniel Brodie <dbrodie@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.vpn.dns

import android.content.Context
import android.database.sqlite.SQLiteException
import com.google.common.net.InetAddresses
import org.adaway.AdAwayApplication
import org.adaway.db.entity.ListType
import org.adaway.util.SourceHttpPolicy
import org.adaway.model.vpn.VpnModel
import org.adaway.vpn.VpnSession
import org.pcap4j.packet.IpPacket
import org.pcap4j.packet.IpSelector
import org.pcap4j.packet.IpV4Packet
import org.pcap4j.packet.IpV6Packet
import org.pcap4j.packet.UdpPacket
import org.pcap4j.packet.UnknownPacket
import org.pcap4j.packet.namednumber.IpNumber
import org.xbill.DNS.AAAARecord
import org.xbill.DNS.ARecord
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Opcode
import org.xbill.DNS.Rcode
import org.xbill.DNS.SOARecord
import org.xbill.DNS.Section
import org.xbill.DNS.Type
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet6Address
import java.util.function.Consumer

/** Handles UDP DNS packets on the VPN worker's event loop. */
class DnsPacketProxy @JvmOverloads constructor(
    private val eventLoop: EventLoop,
    private val dnsServerMapper: DnsServerMapper,
    private val session: VpnSession? = null,
    private val isActive: () -> Boolean = { true },
    private val onUpstreamResponse: () -> Unit = {},
) {
    private var vpnModel: VpnModel? = null

    fun initialize(context: Context) {
        vpnModel = (context.applicationContext as AdAwayApplication).getAdBlockModel() as VpnModel
    }

    @Throws(IOException::class)
    fun handleDnsRequest(packetData: ByteArray) {
        if (!isActive()) return
        // A missing rules model is not an allow decision.
        val model = vpnModel ?: return
        val ip = try {
            IpSelector.newPacket(packetData, 0, packetData.size) as? IpPacket ?: return
        } catch (_: Exception) {
            // Malformed input is not an I/O failure. Never log packet contents.
            return
        }
        if (ip.header.protocol != IpNumber.UDP) return
        val udp = ip.payload as? UdpPacket ?: return
        val port = udp.header.dstPort.valueAsInt()
        if (port != 53) return
        val server = dnsServerMapper.getDnsServerFromFakeAddress(ip.header.dstAddr).orElse(null)
            ?: return
        val payload = udp.payload
        if (payload == null) {
            // Firefox uses an empty UDP datagram to warm up the path to the DNS server.
            eventLoop.forwardPacket(DatagramPacket(ByteArray(0), 0, server, port))
            return
        }

        val bytes = payload.rawData
        val query = parseMessage(bytes) ?: return
        if (!isStandardQuery(query)) return
        val host = query.question.name.toString(true).lowercase()
        val entry = try {
            model.getEntry(host)
        } catch (_: SQLiteException) {
            // Fail only this request. A subsequent query can retry without stalling the poll thread.
            null
        }
        // A database read can outlive the tunnel, even after its thread was interrupted.
        if (!isActive()) return
        if (entry == null) {
            val failure = createResponse(query).apply { header.rcode = Rcode.SERVFAIL }
            handleDnsResponse(ip, failure.toWire())
            return
        }
        when (entry.type) {
            ListType.BLOCKED -> {
                handleDnsResponse(ip, createBlockedResponse(query).toWire())
                session?.recordBlock()
            }
            ListType.REDIRECTED -> handleDnsResponse(
                ip, createRedirectResponse(query, entry.redirection).toWire()
            )
            ListType.ALLOWED -> {
                eventLoop.forwardPacket(DatagramPacket(bytes, bytes.size, server, port)) { data ->
                    if (isActive() && isMatchingResponse(query, data)) {
                        onUpstreamResponse()
                        handleDnsResponse(ip, data)
                    }
                }
            }
        }
    }

    fun handleDnsResponse(request: IpPacket, response: ByteArray) {
        val udp = request.payload as UdpPacket
        val payload = UdpPacket.Builder(udp)
            .srcPort(udp.header.dstPort)
            .dstPort(udp.header.srcPort)
            .srcAddr(request.header.dstAddr)
            .dstAddr(request.header.srcAddr)
            .correctChecksumAtBuild(true)
            .correctLengthAtBuild(true)
            .payloadBuilder(UnknownPacket.Builder().rawData(response))

        val reply = when (request) {
            is IpV4Packet -> IpV4Packet.Builder(request)
                .srcAddr(request.header.dstAddr)
                .dstAddr(request.header.srcAddr)
                .correctChecksumAtBuild(true)
                .correctLengthAtBuild(true)
                .payloadBuilder(payload)
                .build()
            is IpV6Packet -> IpV6Packet.Builder(request)
                .srcAddr(request.header.dstAddr)
                .dstAddr(request.header.srcAddr)
                .correctLengthAtBuild(true)
                .payloadBuilder(payload)
                .build()
            else -> return
        }
        eventLoop.queueDeviceWrite(reply)
    }

    interface EventLoop {
        @Throws(IOException::class)
        fun forwardPacket(packet: DatagramPacket)

        @Throws(IOException::class)
        fun forwardPacket(packet: DatagramPacket, callback: Consumer<ByteArray>)

        fun queueDeviceWrite(packet: IpPacket)
    }

    companion object {
        // Keep negative caching short so that unblocking a site takes effect quickly.
        private const val TTL_SECONDS = 5L
        private val negativeCacheSoa = Name("adaway.vpn.invalid.").let { name ->
            SOARecord(name, DClass.IN, TTL_SECONDS, name, name, 0, 0, 0, 0, TTL_SECONDS)
        }

        private fun parseMessage(bytes: ByteArray): Message? = try {
            Message(bytes)
        } catch (_: IOException) {
            null
        }

        @JvmStatic
        fun isStandardQuery(query: Message): Boolean =
            !query.header.getFlag(Flags.QR.toInt()) &&
                query.header.opcode == Opcode.QUERY &&
                // dnsjava can retain the advertised count after a truncated question.
                query.header.getCount(Section.QUESTION) == 1 && query.question != null

        @JvmStatic
        fun isMatchingResponse(query: Message, data: ByteArray): Boolean {
            val question = query.question ?: return false
            val response = parseMessage(data) ?: return false
            return response.header.getFlag(Flags.QR.toInt()) &&
                response.header.id == query.header.id &&
                response.header.opcode == query.header.opcode &&
                response.header.getCount(Section.QUESTION) == 1 &&
                response.question == question
        }

        // Copy only the question and request flags, never client answers or authentication.
        private fun createResponse(query: Message) = Message(query.header.id).apply {
            header.setFlag(Flags.QR.toInt())
            header.setFlag(Flags.RA.toInt())
            if (query.header.getFlag(Flags.RD.toInt())) header.setFlag(Flags.RD.toInt())
            if (query.header.getFlag(Flags.CD.toInt())) header.setFlag(Flags.CD.toInt())
            addRecord(query.question, Section.QUESTION)
        }

        @JvmStatic
        fun createBlockedResponse(query: Message): Message = createResponse(query).apply {
            addRecord(negativeCacheSoa, Section.AUTHORITY)
        }

        @JvmStatic
        fun createRedirectResponse(query: Message, redirection: String?): Message {
            val response = createResponse(query)
            val address = try {
                // Only parse IP literals. Never resolve a redirect via the system resolver.
                InetAddresses.forString(requireNotNull(redirection))
            } catch (_: IllegalArgumentException) {
                null
            }
            // A database created by an earlier version may already contain a private target.
            if (address == null || !SourceHttpPolicy.isPublic(address.address)) {
                response.header.rcode = Rcode.SERVFAIL
                return response
            }
            val question = query.question
            val type = if (address is Inet6Address) Type.AAAA else Type.A
            if (question.dClass != DClass.IN || (question.type != type && question.type != Type.ANY)) {
                response.addRecord(negativeCacheSoa, Section.AUTHORITY)
                return response
            }
            val answer = if (type == Type.AAAA) {
                AAAARecord(question.name, DClass.IN, TTL_SECONDS, address)
            } else {
                ARecord(question.name, DClass.IN, TTL_SECONDS, address)
            }
            response.addRecord(answer, Section.ANSWER)
            return response
        }
    }
}
