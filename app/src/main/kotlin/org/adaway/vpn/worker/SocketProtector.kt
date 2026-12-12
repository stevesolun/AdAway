package org.adaway.vpn.worker

import java.net.DatagramSocket

internal fun interface SocketProtector {
    fun protect(socket: DatagramSocket): Boolean
}
