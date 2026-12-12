package org.adaway.vpn.worker

open class VpnNetworkException : Exception {
    constructor(message: String?) : super(message)

    constructor(message: String?, cause: Throwable?) : super(message, cause)
}
