package org.adaway.model.source

import android.content.Context
import org.adaway.R
import org.adaway.db.entity.HostsSource
import org.adaway.model.source.FilterListCategory.*
import org.adaway.ui.hosts.FilterSetStore

/**
 * Catalog entries and preset selection, with conservative public-feed defaults and opt-in extras.
 * See README.md for user guidance and docs/filter-rule-capabilities.md for supported rule semantics.
 *
 * @author AdAway Contributors
 */
open class FilterListCatalog {
    open class CatalogEntry(
        @JvmField val label: String,
        @JvmField val url: String,
        @JvmField val category: FilterListCategory,
        @JvmField val enabledByDefault: Boolean,
        @JvmField val isAllowList: Boolean,
        @JvmField val supportsRedirects: Boolean,
        @JvmField val description: String?,
    ) {
        constructor(label: String, url: String, category: FilterListCategory, enabledByDefault: Boolean) :
            this(label, url, category, enabledByDefault, false, false, null)

        internal fun accepts(source: HostsSource): Boolean =
            source.isAllowEnabled == isAllowList && source.isRedirectEnabled == supportsRedirects

        open fun toHostsSource(): HostsSource = HostsSource().apply {
            label = this@CatalogEntry.label
            url = this@CatalogEntry.url
            isEnabled = enabledByDefault
            isAllowEnabled = isAllowList
            isRedirectEnabled = supportsRedirects
        }
    }

    companion object {
        private const val HAGEZI_HOSTS = "https://raw.githubusercontent.com/hagezi/dns-blocklists-legacy/main/hosts/"
        internal const val RETIRED_COINBLOCKER = "https://zerodot1.gitlab.io/CoinBlockerLists/hosts_browser"

        // Saved profiles and per-source schedules use the original URL as their key.
        private val movedPresetUrls = listOf("light", "pro", "tif").associate { name ->
            "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/hosts/$name.txt" to
                "$HAGEZI_HOSTS$name.txt"
        }

        private val catalog = listOf(
            CatalogEntry(
                "AdAway Official",
                "https://adaway.org/hosts.txt",
                ADS, enabledByDefault = true,
            ),
            CatalogEntry(
                "StevenBlack Unified",
                "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
                ADS, enabledByDefault = true,
            ),
            CatalogEntry(
                "Peter Lowe's Ad Servers",
                "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext",
                ADS, enabledByDefault = true,
            ),
            CatalogEntry(
                "1Hosts Pro",
                "https://o0.pages.dev/Pro/hosts.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "OISD Full",
                "https://hosts.oisd.nl/",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "HaGeZi Multi PRO (Recommended)",
                "${HAGEZI_HOSTS}pro.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "HaGeZi Light",
                "${HAGEZI_HOSTS}light.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "HaGeZi Ultimate (Aggressive)",
                "${HAGEZI_HOSTS}ultimate.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "HaGeZi TIF (Threat Intelligence)",
                "${HAGEZI_HOSTS}tif.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "1Hosts Lite (Balanced)",
                "https://raw.githubusercontent.com/badmojr/1Hosts/master/Lite/hosts.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "GoodbyeAds",
                "https://raw.githubusercontent.com/jerryn70/GoodbyeAds/master/Hosts/GoodbyeAds.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "Anudeep Adservers",
                "https://raw.githubusercontent.com/anudeepND/blacklist/master/adservers.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "EasyList via Firebog",
                "https://v.firebog.net/hosts/Easylist.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "Prigent Ads via Firebog",
                "https://v.firebog.net/hosts/Prigent-Ads.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "Anti Pop-ups",
                "https://raw.githubusercontent.com/yhonay/antipopads/master/hosts",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "MVPS Hosts",
                "https://winhelp2002.mvps.org/hosts.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "Dan Pollock Hosts",
                "https://someonewhocares.org/hosts/hosts",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "Disconnect Ads",
                "https://s3.amazonaws.com/lists.disconnect.me/simple_ad.txt",
                ADS, enabledByDefault = false,
            ),
            CatalogEntry(
                "Android AdBlock (DataMaster)",
                "https://raw.githubusercontent.com/DataMaster-2501/DataMaster-Android-AdBlock-Hosts/master/hosts",
                ADS, enabledByDefault = false,
            ),

            // Video and ads can share the same domains. These lists are opt-in.
            CatalogEntry(
                "GoodbyeAds YouTube",
                "https://raw.githubusercontent.com/jerryn70/GoodbyeAds/master/Hosts/YouTube/hosts.txt",
                YOUTUBE, enabledByDefault = false,
            ),
            CatalogEntry(
                "YouTube Ads Blacklist (anudeepND)",
                "https://raw.githubusercontent.com/anudeepND/youtubeadsblacklist/master/hosts.txt",
                YOUTUBE, enabledByDefault = false,
            ),
            CatalogEntry(
                "YouTube Ads 4 AdAway (taichikuji)",
                "https://raw.githubusercontent.com/taichikuji/youTube-ads-4-adaway/master/hosts",
                YOUTUBE, enabledByDefault = false,
            ),
            CatalogEntry(
                "YouTube Ad-Block List for AdAway (unfunf22)",
                "https://raw.githubusercontent.com/unfunf22/youtube-ad-block-list-for-adaway/master/hosts.txt",
                YOUTUBE, enabledByDefault = false,
            ),
            CatalogEntry(
                "Perflyst YouTube",
                "https://raw.githubusercontent.com/Perflyst/PiHoleBlocklist/master/youtube.txt",
                YOUTUBE, enabledByDefault = false,
            ),
            CatalogEntry(
                "SmartTV Tracking",
                "https://raw.githubusercontent.com/Perflyst/PiHoleBlocklist/master/SmartTV.txt",
                YOUTUBE, enabledByDefault = false,
            ),

            CatalogEntry(
                "EasyPrivacy via Firebog",
                "https://v.firebog.net/hosts/Easyprivacy.txt",
                PRIVACY, enabledByDefault = false,
            ),
            CatalogEntry(
                "Disconnect Tracking",
                "https://s3.amazonaws.com/lists.disconnect.me/simple_tracking.txt",
                PRIVACY, enabledByDefault = false,
            ),
            CatalogEntry(
                "Frogeye First-Party Trackers",
                "https://hostfiles.frogeye.fr/firstparty-trackers-hosts.txt",
                PRIVACY, enabledByDefault = false,
            ),
            CatalogEntry(
                "DDG Tracker Radar",
                "https://blokada.org/blocklists/ddgtrackerradar/standard/hosts.txt",
                PRIVACY, enabledByDefault = false,
            ),
            CatalogEntry(
                "Exodus Privacy Trackers",
                "https://blokada.org/mirror/v5/exodusprivacy/standard/hosts.txt",
                PRIVACY, enabledByDefault = false,
            ),
            CatalogEntry(
                "FadeMind 2o7 Net Trackers",
                "https://raw.githubusercontent.com/FadeMind/hosts.extras/master/add.2o7Net/hosts",
                PRIVACY, enabledByDefault = false,
            ),
            CatalogEntry(
                "Windows Spy Blocker",
                "https://raw.githubusercontent.com/crazy-max/WindowsSpyBlocker/master/data/hosts/spy.txt",
                PRIVACY, enabledByDefault = false,
            ),

            // URLhaus retired its public hostfile. Authenticated feeds belong in custom sources.
            CatalogEntry(
                "Phishing Army Extended",
                "https://phishing.army/download/phishing_army_blocklist_extended.txt",
                MALWARE, enabledByDefault = false,
            ),
            CatalogEntry(
                "DandelionSprout Anti-Malware",
                "https://raw.githubusercontent.com/DandelionSprout/adfilt/master/Alternate%20versions%20Anti-Malware%20List/AntiMalwareHosts.txt",
                MALWARE, enabledByDefault = false,
            ),
            CatalogEntry(
                "Disconnect Malvertising",
                "https://s3.amazonaws.com/lists.disconnect.me/simple_malvertising.txt",
                MALWARE, enabledByDefault = false,
            ),
            CatalogEntry(
                "Quidsup NoTrack Malware",
                "https://gitlab.com/quidsup/notrack-blocklists/raw/master/notrack-malware.txt",
                MALWARE, enabledByDefault = false,
            ),
            CatalogEntry(
                "DigitalSide OSINT Threats",
                "https://osint.digitalside.it/Threat-Intel/lists/latestdomains.txt",
                MALWARE, enabledByDefault = false,
            ),
            CatalogEntry(
                "FadeMind Risk Domains",
                "https://raw.githubusercontent.com/FadeMind/hosts.extras/master/add.Risk/hosts",
                MALWARE, enabledByDefault = false,
            ),
            CatalogEntry(
                "Spam404 Blacklist",
                "https://raw.githubusercontent.com/Spam404/lists/master/main-blacklist.txt",
                MALWARE, enabledByDefault = false,
            ),

            CatalogEntry(
                "NoCoin Crypto Miners",
                "https://raw.githubusercontent.com/hoshsadiq/adblock-nocoin-list/master/hosts.txt",
                CRYPTO, enabledByDefault = false,
            ),
            CatalogEntry(
                "Prigent Crypto via Firebog",
                "https://v.firebog.net/hosts/Prigent-Crypto.txt",
                CRYPTO, enabledByDefault = false,
            ),

            // May interfere with login and messaging even with the built-in allowlist.
            CatalogEntry(
                "StevenBlack Social",
                "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/social/hosts",
                SOCIAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "Anudeep Facebook Blacklist",
                "https://raw.githubusercontent.com/anudeepND/blacklist/master/facebook.txt",
                SOCIAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "BlocklistProject Facebook",
                "https://blokada.org/mirror/v5/blocklist/facebook/hosts.txt",
                SOCIAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "DeveloperDan Facebook",
                "https://blokada.org/mirror/v5/developerdan/facebook/hosts.txt",
                SOCIAL, enabledByDefault = false,
            ),

            // OEM telemetry blocking can affect device services.
            CatalogEntry(
                "GoodbyeAds Samsung",
                "https://raw.githubusercontent.com/jerryn70/GoodbyeAds/master/Hosts/Samsung/hosts.txt",
                DEVICE, enabledByDefault = false,
            ),
            CatalogEntry(
                "GoodbyeAds Xiaomi",
                "https://raw.githubusercontent.com/jerryn70/GoodbyeAds/master/Hosts/Xiaomi/hosts.txt",
                DEVICE, enabledByDefault = false,
            ),
            CatalogEntry(
                "HaGeZi Samsung Native Trackers",
                "${HAGEZI_HOSTS}native.samsung.txt",
                DEVICE, enabledByDefault = false,
            ),

            CatalogEntry(
                "GoodbyeAds Spotify",
                "https://raw.githubusercontent.com/jerryn70/GoodbyeAds/master/Hosts/Spotify/hosts.txt",
                SERVICE, enabledByDefault = false,
            ),

            CatalogEntry(
                "FadeMind Spam Hosts",
                "https://raw.githubusercontent.com/FadeMind/hosts.extras/master/add.Spam/hosts",
                ANNOYANCES, enabledByDefault = false,
            ),
            CatalogEntry(
                "FadeMind UncheckyAds",
                "https://raw.githubusercontent.com/FadeMind/hosts.extras/master/UncheckyAds/hosts",
                ANNOYANCES, enabledByDefault = false,
            ),

            CatalogEntry(
                "Energized Regional",
                "https://blokada.org/mirror/v5/energized/regional/hosts.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "AdGuard Russian Filter",
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_1_Russian/filter.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "AdGuard German Filter",
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_6_German/filter.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "AdGuard French Filter",
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_16_French/filter.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "AdGuard Spanish Filter",
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_9_Spanish/filter.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "AdGuard Chinese Filter",
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_224_Chinese/filter.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "AdGuard Japanese Filter",
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_7_Japanese/filter.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "EasyList Hebrew (hosts)",
                "https://raw.githubusercontent.com/easylist/EasyListHebrew/master/hosts.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "Adblock Iran (Persian)",
                "https://raw.githubusercontent.com/farrokhi/adblock-iran/master/pihole.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "Liste AR (Arabic/MENA)",
                "https://easylist-downloads.adblockplus.org/Liste_AR.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "Turk AdList (Turkish)",
                "https://raw.githubusercontent.com/bkrucarci/turk-adlist/master/hosts",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "hostsVN (Vietnamese)",
                "https://raw.githubusercontent.com/bigdargon/hostsVN/master/hosts",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "YousList (Korean)",
                "https://raw.githubusercontent.com/yous/YousList/master/hosts.txt",
                REGIONAL, enabledByDefault = false,
            ),
            CatalogEntry(
                "Frellwit's Swedish Hosts",
                "https://raw.githubusercontent.com/lassekongo83/Frellwits-filter-lists/master/Frellwits-Swedish-Hosts-File.txt",
                REGIONAL, enabledByDefault = false,
            ),
        )

        /** Built-in first-run exceptions for essential services. */
        @JvmField
        val FACEBOOK_WHITELIST_DOMAINS = arrayOf(
            // Core Facebook
            "facebook.com",
            "www.facebook.com",
            "m.facebook.com",
            "web.facebook.com",
            "static.facebook.com",
            "fbcdn.net",
            "fbcdn.com",

            // Facebook Login & OAuth
            "connect.facebook.net",
            "graph.facebook.com",
            "api.facebook.com",
            "b-graph.facebook.com",
            "edge-mqtt.facebook.com",
            "star.c10r.facebook.com",

            // Facebook CDN
            "fbsbx.com",
            "akamaihd.net",
            "fbstatic-a.akamaihd.net",

            // Messenger
            "messenger.com",
            "www.messenger.com",

            // Instagram (owned by Facebook/Meta)
            "instagram.com",
            "www.instagram.com",
            "i.instagram.com",
            "cdninstagram.com",

            // WhatsApp (owned by Facebook/Meta)
            "whatsapp.com",
            "www.whatsapp.com",
            "web.whatsapp.com",
            "whatsapp.net",

            // Oculus/Meta Quest (owned by Facebook/Meta)
            "oculus.com",
            "oculuscdn.com",

            // LinkedIn - Professional networking (Issue #1 fix)
            "linkedin.com",
            "www.linkedin.com",
            "static.licdn.com",
            "media.licdn.com",
            "platform.linkedin.com",
            "api.linkedin.com",
            "dms.licdn.com",
            "cdn.licdn.com",
            "content.linkedin.com",

            // Amazon - E-commerce and AWS (Issue #1 fix)
            "amazon.com",
            "www.amazon.com",
            "images-amazon.com",
            "ssl-images-amazon.com",
            "media-amazon.com",
            "api.amazon.com",
            "fls-na.amazon.com",
            "completion.amazon.com",
            "unagi-na.amazon.com",
            "amazonaws.com",
            "cloudfront.net",
        )

        private val balancedExtras = setOf(
            "HaGeZi Light",
            "EasyPrivacy via Firebog",
            "Disconnect Tracking",
            "NoCoin Crypto Miners",
        )

        private val aggressiveExtras = balancedExtras + setOf(
            "HaGeZi Multi PRO (Recommended)",
            "HaGeZi TIF (Threat Intelligence)",
            "Phishing Army Extended",
            "DandelionSprout Anti-Malware",
            "Prigent Crypto via Firebog",
        )

        @JvmStatic
        fun getAll(): MutableList<CatalogEntry> = ArrayList(catalog)

        @JvmStatic
        fun getByCategory(category: FilterListCategory?): MutableList<CatalogEntry> =
            catalog.filterTo(ArrayList()) { it.category == category }

        @JvmStatic
        fun getDefaults(): MutableList<CatalogEntry> = catalog.filterTo(ArrayList()) { it.enabledByDefault }

        @JvmStatic
        fun getBalancedPreset(): MutableList<CatalogEntry> =
            catalog.filterTo(ArrayList()) { it.enabledByDefault || it.label in balancedExtras }

        @JvmStatic
        fun getAggressivePreset(): MutableList<CatalogEntry> =
            catalog.filterTo(ArrayList()) { it.enabledByDefault || it.label in aggressiveExtras }

        @JvmStatic
        fun createFacebookWhitelist(context: Context): HostsSource = HostsSource().apply {
            label = context.getString(R.string.filter_facebook_whitelist)
            url = HostsSource.USER_SOURCE_URL + "/facebook-whitelist"
            isEnabled = true
            isAllowEnabled = true
            isRedirectEnabled = false
        }

        @JvmStatic
        fun findByUrl(url: String?): CatalogEntry? {
            val current = movedPresetUrls[url] ?: url
            return catalog.firstOrNull { it.url == current }
        }

        internal fun hasMoved(url: String) = url in movedPresetUrls

        internal fun downloadUrl(context: Context?, source: HostsSource): String {
            val current = movedPresetUrls[source.url] ?: return source.url
            if (context == null || source.hasFilterListsMetadata() ||
                source.isAllowEnabled || source.isRedirectEnabled
            ) return source.url
            // A matching display name is not proof that a user chose this preset.
            val saved = source.url in FilterSetStore.getSetUrls(context, FilterSetStore.PROFILE_AGGRESSIVE) ||
                source.url in FilterSetStore.getSetUrls(context, FilterSetStore.PROFILE_BALANCED)
            return if (saved) current else source.url
        }

        internal fun presetSource(
            context: Context,
            entry: CatalogEntry,
            lookup: (String) -> HostsSource?,
        ): HostsSource? {
            // A saved alias must not mask a conflicting rule mode at the new URL.
            val current = lookup(entry.url)
            if (current != null && !entry.accepts(current)) return current
            val previous = movedPresetUrls.entries.firstOrNull { it.value == entry.url }
            if (previous != null) {
                lookup(previous.key)?.takeIf { downloadUrl(context, it) == entry.url }?.let { return it }
            }
            return current
        }

        @JvmStatic
        fun getCategoryForUrl(url: String?): FilterListCategory =
            if (url?.startsWith(HostsSource.USER_SOURCE_URL) == true) USER else findByUrl(url)?.category ?: CUSTOM

        /** User lists take precedence over directory metadata, which in turn beats a catalog URL. */
        @JvmStatic
        fun getCategoryForSource(source: HostsSource?): FilterListCategory {
            if (source == null) return CUSTOM
            val url = source.url
            return when {
                url.startsWith(HostsSource.USER_SOURCE_URL) -> USER
                source.hasFilterListsMetadata() -> FILTERLISTS
                else -> findByUrl(url)?.category ?: CUSTOM
            }
        }

        private fun HostsSource.hasFilterListsMetadata(): Boolean =
            filterListId != null || filterListName.hasText() || filterListSyntaxIds.hasText() ||
                filterListCompatibility.hasText() || filterListSelectedUrl.hasText() ||
                filterListTagIds.hasText() || filterListLanguageIds.hasText()

        private fun String?.hasText(): Boolean = this != null && any { it > ' ' }

        @JvmStatic
        fun getCatalogSize(): Int = catalog.size

        @JvmStatic
        fun getCountForCategory(category: FilterListCategory?): Int = catalog.count { it.category == category }
    }
}
