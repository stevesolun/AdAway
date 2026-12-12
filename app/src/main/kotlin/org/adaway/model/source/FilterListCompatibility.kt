package org.adaway.model.source

import androidx.annotation.StringRes
import org.adaway.R
import org.adaway.util.SourceHttpPolicy
import java.util.Locale

/**
 * Bulk subscriptions require exact DNS semantics. Extracting a few useful domains from a
 * browser list does not imply support for the list's exceptions, cosmetics or options.
 */
object FilterListCompatibility {
    private const val SYNTAX_HOSTS = 1
    private const val SYNTAX_DOMAINS = 2
    private const val SYNTAX_NON_LOCALHOST_HOSTS = 14
    private val rejectedExtensions = listOf(".html", ".htm", ".pdf", ".zip", ".gz", ".7z", ".tar", ".apk")

    @JvmStatic
    fun isBulkSafe(syntaxIds: IntArray?): Boolean =
        syntaxIds != null && syntaxIds.isNotEmpty() && syntaxIds.all {
            it == SYNTAX_HOSTS || it == SYNTAX_DOMAINS || it == SYNTAX_NON_LOCALHOST_HOSTS
        }

    @JvmStatic
    fun isUsableDownloadUrl(url: String?): Boolean {
        val value = url?.trim { it <= ' ' } ?: return false
        if (value.any { it <= ' ' }) return false
        val parsed = SourceHttpPolicy.parseRemoteUrl(value) ?: return false
        // Inspect the decoded path only. Query parameters and fragments are not filenames.
        val path = parsed.pathSegments.joinToString("/", prefix = "/").lowercase(Locale.ROOT)
        val filename = path.trimEnd('/')
        return "/blob/" !in path && rejectedExtensions.none { filename.endsWith(it) }
    }

    @JvmStatic
    fun describe(syntaxIds: IntArray?): String = when {
        isBulkSafe(syntaxIds) -> "DNS-safe"
        syntaxIds == null || syntaxIds.isEmpty() -> "Unknown syntax"
        else -> "Domain extraction only"
    }

    @JvmStatic
    fun rowSummary(syntaxIds: IntArray?): String = when {
        isBulkSafe(syntaxIds) -> "DNS-safe: exact hosts and plain domains"
        syntaxIds == null || syntaxIds.isEmpty() -> "Limited support: unknown syntax"
        else -> "Limited support: browser semantics skipped"
    }

    // Keep the persisted English labels above stable. Screens must resolve the three
    // disclosure lengths in the current activity locale, including on recreation.
    enum class Disclosure(@StringRes val label: Int, @StringRes val status: Int, @StringRes val detail: Int) {
        DNS(R.string.source_status_dns_safe_short, R.string.source_status_dns_safe, R.string.filter_support_dns),
        UNKNOWN(R.string.source_status_unknown_syntax_short, R.string.source_status_unknown_syntax,
            R.string.filter_support_unknown),
        DOMAINS(R.string.source_status_domains_only, R.string.source_status_browser_rules,
            R.string.filter_support_domains),
    }

    @JvmStatic
    fun disclosure(syntaxIds: IntArray?): Disclosure = when {
        isBulkSafe(syntaxIds) -> Disclosure.DNS
        syntaxIds == null || syntaxIds.isEmpty() -> Disclosure.UNKNOWN
        else -> Disclosure.DOMAINS
    }

    @JvmStatic
    fun score(syntaxIds: IntArray?): Int = if (isBulkSafe(syntaxIds)) 100 else 0

    @JvmStatic
    fun decodeSyntaxIds(encoded: String?): IntArray? {
        // Java's String.split discarded trailing empty fields, but not internal gaps.
        val parts = encoded?.trimEnd(',')?.split(',') ?: return null
        return IntArray(parts.size) { i ->
            val id = parts[i].trim { it <= ' ' }.toIntOrNull() ?: return null
            if (id <= 0) return null
            id
        }
    }

    @JvmStatic
    fun encodeSyntaxIds(syntaxIds: IntArray?): String? =
        syntaxIds?.takeIf { it.isNotEmpty() }?.joinToString(",")
}
