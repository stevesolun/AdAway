package org.adaway.ui.domainchecker

import org.adaway.util.RegexUtils
import java.net.IDN
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Normalizes a bare host or HTTP(S) URL to a lowercase ASCII hostname without performing I/O. */
object DomainNormalizer {
    @JvmStatic
    fun normalize(input: String?): String? {
        val trimmed = input?.trim { it <= ' ' } ?: return null
        if (trimmed.isEmpty()) return null

        val address = if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            trimmed
        } else {
            // A bare host's path or query may itself contain a URL.
            val end = trimmed.indexOfAny(charArrayOf('/', '?', '#'))
            val authority = if (end < 0) trimmed else trimmed.substring(0, end).trimEnd { it <= ' ' }
            "https://$authority"
        }

        try {
            val uri = URI(address)
            val authority = uri.rawAuthority ?: return null
            if ('@' in authority || authority.endsWith(':')) return null
            // URL also supports Unicode authorities, unlike URI.getHost().
            val url = uri.toURL()
            if (url.userInfo != null || url.port !in -1..65535) return null
            val host = url.host?.removeSuffix(".") ?: return null
            if (host.isEmpty() || RegexUtils.isValidIP(host)) return null
            val ascii = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
            return ascii.takeIf(RegexUtils::isValidHostname)
        } catch (_: URISyntaxException) {
            return null
        } catch (_: MalformedURLException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    }
}
