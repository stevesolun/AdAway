package org.adaway.ui.prefs

import com.google.common.net.InetAddresses
import java.net.InetAddress

internal object RedirectionAddressValidator {
    @JvmStatic
    fun isValid(addressType: Class<out InetAddress>?, redirection: String?): Boolean {
        if (addressType == null || redirection == null) return false
        return try {
            addressType.isInstance(InetAddresses.forString(redirection))
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}
