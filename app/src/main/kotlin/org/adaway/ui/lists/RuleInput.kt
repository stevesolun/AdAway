package org.adaway.ui.lists

import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.adaway.util.Hostnames
import org.adaway.util.RegexUtils
import java.net.IDN

/** Normalize explicit user input, never existing rows during Room hydration. */
internal object RuleInput {
    fun hostname(input: String, wildcards: Boolean = false): String? {
        if (input.isEmpty() || input.length > RegexUtils.MAX_HOSTNAME_LENGTH) return null
        val ascii = if (input.all { it.code < 128 }) {
            input
        } else {
            try {
                // Keep ASCII wildcard labels intact. A wildcard inside a Unicode label
                // cannot be translated to a wildcard in its encoded representation.
                input.split('.', '\u3002', '\uff0e', '\uff61').joinToString(".") { label ->
                    if (label.all { it.code < 128 }) label else IDN.toASCII(label, IDN.USE_STD3_ASCII_RULES)
                }
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        val valid = if (wildcards) RegexUtils.isValidWildcardHostname(ascii) else RegexUtils.isValidHostname(ascii)
        return if (valid) Hostnames.normalize(ascii) else null
    }

    fun validTarget(type: ListType, redirect: String?): Boolean =
        if (type == ListType.REDIRECTED) redirect != null && RegexUtils.isValidRedirectIp(redirect)
        else redirect == null

    fun validatedHost(type: ListType, kind: RuleKind, host: String, redirect: String?): String? {
        if (!validTarget(type, redirect)) return null
        return hostname(host, wildcards = type == ListType.ALLOWED && kind == RuleKind.EXACT)
    }
}
