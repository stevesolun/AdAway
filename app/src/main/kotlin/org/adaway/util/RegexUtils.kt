/*
 * Copyright (C) 2011-2012 Dominik Schürmann <dominik@dominikschuermann.de>
 *
 * This file is part of AdAway.
 *
 * AdAway is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AdAway is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AdAway.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.adaway.util

import com.google.common.net.InetAddresses
import com.google.common.net.InternetDomainName
import java.util.regex.Pattern

object RegexUtils {
    const val MAX_HOSTNAME_LENGTH = 253
    private val WILDCARD_PATTERN = Pattern.compile("[*?]")

    /** Validate common ASCII names in one pass during bulk parsing, with Guava for edge cases. */
    @JvmStatic
    fun isValidHostname(hostname: String?): Boolean {
        if (hostname.isNullOrEmpty() || hostname.length > MAX_HOSTNAME_LENGTH) return false
        val first = hostname[0]
        val last = hostname[hostname.lastIndex]
        if (first == '-' || first == '.' || last == '-' || last == '.') return false

        var hasLetter = false
        var hasDot = false
        var labelLength = 0
        for (c in hostname) {
            when (c) {
                '.' -> {
                    if (labelLength == 0 || labelLength > 63) return false
                    labelLength = 0
                    hasDot = true
                }
                in 'a'..'z', in 'A'..'Z' -> {
                    hasLetter = true
                    labelLength++
                }
                in '0'..'9', '-' -> labelLength++
                else -> return InternetDomainName.isValid(hostname)
            }
        }
        return labelLength <= 63 && hasDot && hasLetter
    }

    /** Check the raw length before trying wildcards as empty strings or letters. */
    @JvmStatic
    fun isValidWildcardHostname(hostname: String?): Boolean {
        if (hostname.isNullOrEmpty() || hostname.length > MAX_HOSTNAME_LENGTH) return false
        val matcher = WILDCARD_PATTERN.matcher(hostname)
        return isValidHostname(matcher.replaceAll("")) || isValidHostname(matcher.replaceAll("a"))
    }

    @JvmStatic
    fun isValidIP(ip: String): Boolean = try {
        InetAddresses.forString(ip)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    /** Apply the same literal-address boundary to source downloads and DNS redirects. */
    @JvmStatic
    fun isPrivateOrReservedIp(ip: String): Boolean = try {
        !SourceHttpPolicy.isPublic(InetAddresses.forString(ip).address)
    } catch (_: IllegalArgumentException) {
        // Invalid IPs are rejected separately by isValidIP.
        false
    }

    @JvmStatic
    fun isValidRedirectIp(ip: String): Boolean = isValidIP(ip) && !isPrivateOrReservedIp(ip)

    /** Convert * and ? wildcards to an anchored regex (http://www.rgagnon.com/javadetails/java-0515.html). */
    @JvmStatic
    fun wildcardToRegex(wildcard: String): String = buildString(wildcard.length) {
        append('^')
        for (c in wildcard) {
            when (c) {
                '*' -> append(".*")
                '?' -> append('.')
                '(', ')', '[', ']', '$', '^', '.', '{', '}', '|', '\\' -> append('\\').append(c)
                else -> append(c)
            }
        }
        append('$')
    }
}
