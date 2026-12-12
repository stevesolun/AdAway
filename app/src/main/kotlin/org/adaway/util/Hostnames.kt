package org.adaway.util

import java.util.Locale

/** Hostname key helpers shared by Room entities and direct SQL import paths. */
object Hostnames {
    @JvmStatic
    fun normalize(host: String): String {
        // Keep the common case allocation-free. Only ASCII capitals trigger case conversion.
        for (c in host) {
            if (c in 'A'..'Z') return host.lowercase(Locale.ROOT)
        }
        return host
    }

    @JvmStatic
    fun reverseLabels(host: String): String {
        val normalized = normalize(host)
        val builder = StringBuilder(normalized.length)
        var labelEnd = normalized.length
        while (labelEnd > 0) {
            val dot = normalized.lastIndexOf('.', labelEnd - 1)
            val labelStart = dot + 1
            if (labelStart < labelEnd) {
                if (builder.isNotEmpty()) builder.append('.')
                builder.append(normalized, labelStart, labelEnd)
            }
            labelEnd = dot
        }
        return builder.toString()
    }
}
