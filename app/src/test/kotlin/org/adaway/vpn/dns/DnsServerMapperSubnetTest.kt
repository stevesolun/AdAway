package org.adaway.vpn.dns

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class DnsServerMapperSubnetTest {
    @Test
    fun ipv4InterfaceAndFirstAliasUseConsecutiveHosts() {
        val subnet = Subnet.parse("192.0.2.0/24")

        assertEquals(InetAddress.getByName("192.0.2.1"), subnet.getAddress(0))
        assertEquals(InetAddress.getByName("192.0.2.2"), subnet.getAddress(1))
        assertEquals(InetAddress.getByName("192.0.2.0"), subnet.address)
        assertEquals(24, subnet.prefixLength)
    }

    @Test
    fun ipv6AliasOnlyReplacesTheLastByteAndLeavesTheInterfaceAddressIntact() {
        val subnet = Subnet.parse("2001:db8::/32")

        assertEquals(InetAddress.getByName("2001:db8::2"), subnet.getAddress(1))
        assertEquals(InetAddress.getByName("2001:db8::80"), subnet.getAddress(127))
        assertEquals(InetAddress.getByName("2001:db8::"), subnet.address)
        assertEquals(32, subnet.prefixLength)
    }
}
