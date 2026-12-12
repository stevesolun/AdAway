package org.adaway.vpn.dns

import java.net.InetAddress
import java.net.UnknownHostException

/**
 * A documentation subnet used for the tunnel interface and its DNS aliases.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal class Subnet private constructor(
    @JvmField val address: InetAddress,
    @JvmField val prefixLength: Int,
) {
    /** Host index zero starts at the first address after the subnet base. */
    fun getAddress(index: Int): InetAddress {
        val bytes = address.address
        bytes[bytes.lastIndex] = (index + 1).toByte()
        return try {
            InetAddress.getByAddress(bytes)
        } catch (e: UnknownHostException) {
            throw IllegalStateException("Failed to create address $index in subnet $this")
        }
    }

    override fun toString(): String = "$address/$prefixLength"

    companion object {
        @JvmStatic
        fun parse(subnet: String): Subnet {
            val (host, prefix) = subnet.split('/', limit = 2)
            return try {
                Subnet(InetAddress.getByName(host), prefix.toInt())
            } catch (e: UnknownHostException) {
                throw IllegalStateException("Failed to parse hardcoded documentation subnet.", e)
            }
        }
    }
}
