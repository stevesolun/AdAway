package org.adaway.model.backup

import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_ID
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_URL
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.adaway.util.RegexUtils
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/**
 * Defines the backup file format for user lists and hosts sources.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal class BackupFormat {
    class InvalidRule(val list: ListType) : JSONException("Invalid custom rule in backup.")

    class ParsedBackup(
        @JvmField val sources: List<HostsSource>,
        @JvmField val hosts: List<HostListItem>,
    ) {
        fun getSources(): List<HostsSource> = sources
        fun getHosts(): List<HostListItem> = hosts
    }

    companion object {
        const val MAX_SOURCES = 200
        const val MAX_LIST_ITEMS = 50_000
        const val MAX_CHARACTERS = 16 * 1024 * 1024

        const val SOURCES_KEY = "sources"
        const val SOURCE_LABEL_ATTRIBUTE = "label"
        const val SOURCE_URL_ATTRIBUTE = "url"
        const val SOURCE_ENABLED_ATTRIBUTE = "enabled"
        const val SOURCE_ALLOW_ATTRIBUTE = "allow"
        const val SOURCE_REDIRECT_ATTRIBUTE = "redirect"

        const val BLOCKED_KEY = "blocked"
        const val ALLOWED_KEY = "allowed"
        const val REDIRECTED_KEY = "redirected"
        const val ENABLED_ATTRIBUTE = "enabled"
        const val HOST_ATTRIBUTE = "host"
        const val KIND_ATTRIBUTE = "kind"
        const val REDIRECT_ATTRIBUTE = "redirect"

        @JvmStatic
        @Throws(JSONException::class)
        fun parseBackup(backup: JSONObject): ParsedBackup {
            val sources = backup.getJSONArray(SOURCES_KEY)
            val blocked = backup.getJSONArray(BLOCKED_KEY)
            val allowed = backup.getJSONArray(ALLOWED_KEY)
            val redirected = backup.getJSONArray(REDIRECTED_KEY)
            val hostCount = blocked.length().toLong() + allowed.length() + redirected.length()
            checkCounts(sources.length(), hostCount)

            val importedSources = ArrayList<HostsSource>()
            for (index in 0 until sources.length()) {
                val source = sourceFromJson(sources.getJSONObject(index))
                // Restoring a source must never grant it permission to redirect.
                source.isRedirectEnabled = false
                importedSources.add(source)
            }
            val importedHosts = ArrayList<HostListItem>()
            parseList(importedHosts, ListType.BLOCKED, blocked)
            parseList(importedHosts, ListType.ALLOWED, allowed)
            parseList(importedHosts, ListType.REDIRECTED, redirected)
            return ParsedBackup(importedSources, importedHosts)
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun checkCounts(sources: Int, hosts: Long) {
            if (sources > MAX_SOURCES || hosts > MAX_LIST_ITEMS) {
                throw JSONException("Backup exceeds import limits.")
            }
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun serializeBackup(backup: JSONObject): String {
            // An export must satisfy the same row and count checks as its eventual import.
            parseBackup(backup)
            val serialized = backup.toString(4)
            if (serialized.length > MAX_CHARACTERS) {
                throw JSONException("Backup exceeds maximum size.")
            }
            return serialized
        }

        @Throws(JSONException::class)
        private fun parseList(target: MutableList<HostListItem>, type: ListType, hosts: JSONArray) {
            for (index in 0 until hosts.length()) {
                try {
                    target.add(hostFromJson(hosts.getJSONObject(index), type))
                } catch (_: JSONException) {
                    // Report a useful location without retaining the offending private rule.
                    throw InvalidRule(type)
                }
            }
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun sourceToJson(source: HostsSource): JSONObject = JSONObject()
            .put(SOURCE_LABEL_ATTRIBUTE, source.label)
            .put(SOURCE_URL_ATTRIBUTE, source.url)
            .put(SOURCE_ENABLED_ATTRIBUTE, source.isEnabled)
            .put(SOURCE_ALLOW_ATTRIBUTE, source.isAllowEnabled)
            .put(SOURCE_REDIRECT_ATTRIBUTE, source.isRedirectEnabled)

        @JvmStatic
        @Throws(JSONException::class)
        fun sourceFromJson(sourceObject: JSONObject): HostsSource {
            val source = HostsSource()
            source.label = sourceObject.getString(SOURCE_LABEL_ATTRIBUTE)
            val url = sourceObject.getString(SOURCE_URL_ATTRIBUTE)
            if (url == USER_SOURCE_URL || !HostsSource.isValidUrl(url)) {
                throw JSONException("Invalid source URL: $url")
            }
            source.url = url
            source.isEnabled = sourceObject.getBoolean(SOURCE_ENABLED_ATTRIBUTE)
            source.isAllowEnabled = sourceObject.getBoolean(SOURCE_ALLOW_ATTRIBUTE)
            source.isRedirectEnabled = sourceObject.getBoolean(SOURCE_REDIRECT_ATTRIBUTE)
            return source
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun hostToJson(host: HostListItem): JSONObject {
            val hostObject = JSONObject().put(HOST_ATTRIBUTE, host.host)
            val redirection = host.redirection
            if (!redirection.isNullOrEmpty()) {
                hostObject.put(REDIRECT_ATTRIBUTE, redirection)
            }
            hostObject.put(KIND_ATTRIBUTE, host.kind.name.lowercase(Locale.ROOT))
            hostObject.put(ENABLED_ATTRIBUTE, host.isEnabled)
            return hostObject
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun hostFromJson(hostObject: JSONObject, type: ListType): HostListItem {
            val host = HostListItem()
            host.host = hostObject.getString(HOST_ATTRIBUTE)
            host.type = type
            // Older backups omit the kind and retain HostListItem's EXACT default.
            if (hostObject.has(KIND_ATTRIBUTE)) {
                val kind = hostObject.getString(KIND_ATTRIBUTE)
                host.kind = try {
                    RuleKind.valueOf(kind.trim { it <= ' ' }.uppercase(Locale.ROOT))
                } catch (_: IllegalArgumentException) {
                    throw JSONException("Invalid rule kind in backup: $kind")
                }
            }
            if (hostObject.has(REDIRECT_ATTRIBUTE)) {
                val redirection = hostObject.getString(REDIRECT_ATTRIBUTE)
                // ATK-23: apply the same public redirect policy as SourceLoader.
                if (!RegexUtils.isValidRedirectIp(redirection)) {
                    throw JSONException("Invalid or private redirect IP in backup: $redirection")
                }
                host.redirection = redirection
            }
            val validHost = if (type == ListType.ALLOWED && host.kind == RuleKind.EXACT) {
                RegexUtils.isValidWildcardHostname(host.host)
            } else {
                RegexUtils.isValidHostname(host.host)
            }
            if (!validHost || host.host.length > 253) {
                throw JSONException("Invalid hostname in backup: ${host.host}")
            }
            if (type == ListType.REDIRECTED && host.redirection == null) {
                throw JSONException("Missing redirect IP in backup.")
            }
            host.isEnabled = hostObject.getBoolean(ENABLED_ATTRIBUTE)
            host.sourceId = USER_SOURCE_ID
            return host
        }
    }
}
