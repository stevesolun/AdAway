package org.adaway.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import org.adaway.util.SourceHttpPolicy
import java.time.ZonedDateTime

/**
 * A source for a hosts list.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Entity(
    tableName = "hosts_sources",
    indices = [Index(value = ["url"], unique = true)]
)
class HostsSource {
    @PrimaryKey(autoGenerate = true)
    var id: Int = 0

    lateinit var label: String
    lateinit var url: String
    private var enabled: Boolean = true
    private var allowEnabled: Boolean = false
    private var redirectEnabled: Boolean = false

    @ColumnInfo(name = "last_modified_local")
    var localModificationDate: ZonedDateTime? = null

    @ColumnInfo(name = "last_modified_online")
    var onlineModificationDate: ZonedDateTime? = null

    /** Strong HTTP ETag, when available. */
    var entityTag: String? = null

    /** Number of hosts list items, zero until synced. */
    var size: Int = 0

    /** Items skipped during parsing, zero until synced. */
    @ColumnInfo(name = "skipped_count")
    var skippedCount: Int = 0

    /** Enabled active rows for this source. */
    @ColumnInfo(name = "active_rule_count")
    var activeRuleCount: Int = 0

    @ColumnInfo(name = "blocked_count")
    var blockedCount: Int = 0

    @ColumnInfo(name = "blocked_exact_count")
    var blockedExactCount: Int = 0

    @ColumnInfo(name = "allowed_count")
    var allowedCount: Int = 0

    @ColumnInfo(name = "redirected_count")
    var redirectedCount: Int = 0

    /** Last download error message, or null if the last download succeeded. */
    @ColumnInfo(name = "last_download_error")
    var lastDownloadError: String? = null

    /** FilterLists.com list identifier for sources from the directory. */
    @ColumnInfo(name = "filter_list_id")
    var filterListId: Int? = null

    /** Comma-separated FilterLists syntax IDs captured at subscription time. */
    @ColumnInfo(name = "filter_list_syntax_ids")
    var filterListSyntaxIds: String? = null

    @ColumnInfo(name = "filter_list_compatibility")
    var filterListCompatibility: String? = null

    @ColumnInfo(name = "filter_list_compatibility_score")
    var filterListCompatibilityScore: Int = 0

    /** Exact selected URL from FilterLists viewUrls. */
    @ColumnInfo(name = "filter_list_selected_url")
    var filterListSelectedUrl: String? = null

    @ColumnInfo(name = "filter_list_name")
    var filterListName: String? = null

    @ColumnInfo(name = "filter_list_tag_ids")
    var filterListTagIds: String? = null

    @ColumnInfo(name = "filter_list_language_ids")
    var filterListLanguageIds: String? = null

    val type: SourceType
        get() = when {
            url.startsWith("https://", ignoreCase = true) -> SourceType.URL
            url.startsWith("content://") -> SourceType.FILE
            else -> SourceType.UNSUPPORTED
        }

    fun hasNewerOnlineCopy(): Boolean {
        val online = onlineModificationDate ?: return false
        val local = localModificationDate ?: return false
        return online.isAfter(local)
    }

    // Preserve v32 field paths without the "is" prefix and the original Kotlin property names.
    var isEnabled: Boolean
        get() = enabled
        set(value) { enabled = value }

    var isAllowEnabled: Boolean
        get() = allowEnabled
        set(value) { allowEnabled = value }

    var isRedirectEnabled: Boolean
        get() = redirectEnabled
        set(value) { redirectEnabled = value }

    // Kotlin still calls these methods explicitly. Only the property accessors belong to Java and Room.
    @Ignore @JvmSynthetic @JvmName("getIdCompat")
    fun getId() = id
    @Ignore @JvmSynthetic @JvmName("setIdCompat")
    fun setId(value: Int) { id = value }

    @Ignore @JvmSynthetic @JvmName("getLabelCompat")
    fun getLabel() = label
    @Ignore @JvmSynthetic @JvmName("setLabelCompat")
    fun setLabel(value: String) { label = value }

    @Ignore @JvmSynthetic @JvmName("getUrlCompat")
    fun getUrl() = url
    @Ignore @JvmSynthetic @JvmName("setUrlCompat")
    fun setUrl(value: String) { url = value }

    @Ignore @JvmSynthetic @JvmName("getTypeCompat")
    fun getType() = type

    @Ignore @JvmSynthetic @JvmName("isEnabledCompat")
    fun isEnabled() = isEnabled
    @Ignore @JvmSynthetic @JvmName("setEnabledCompat")
    fun setEnabled(value: Boolean) { isEnabled = value }

    @Ignore @JvmSynthetic @JvmName("isAllowEnabledCompat")
    fun isAllowEnabled() = isAllowEnabled
    @Ignore @JvmSynthetic @JvmName("setAllowEnabledCompat")
    fun setAllowEnabled(value: Boolean) { isAllowEnabled = value }

    @Ignore @JvmSynthetic @JvmName("isRedirectEnabledCompat")
    fun isRedirectEnabled() = isRedirectEnabled
    @Ignore @JvmSynthetic @JvmName("setRedirectEnabledCompat")
    fun setRedirectEnabled(value: Boolean) { isRedirectEnabled = value }

    @Ignore @JvmSynthetic @JvmName("getLocalModificationDateCompat")
    fun getLocalModificationDate() = localModificationDate
    @Ignore @JvmSynthetic @JvmName("setLocalModificationDateCompat")
    fun setLocalModificationDate(value: ZonedDateTime?) { localModificationDate = value }

    @Ignore @JvmSynthetic @JvmName("getOnlineModificationDateCompat")
    fun getOnlineModificationDate() = onlineModificationDate
    @Ignore @JvmSynthetic @JvmName("setOnlineModificationDateCompat")
    fun setOnlineModificationDate(value: ZonedDateTime?) { onlineModificationDate = value }

    @Ignore @JvmSynthetic @JvmName("getEntityTagCompat")
    fun getEntityTag() = entityTag
    @Ignore @JvmSynthetic @JvmName("setEntityTagCompat")
    fun setEntityTag(value: String?) { entityTag = value }

    @Ignore @JvmSynthetic @JvmName("getSizeCompat")
    fun getSize() = size
    @Ignore @JvmSynthetic @JvmName("setSizeCompat")
    fun setSize(value: Int) { size = value }

    @Ignore @JvmSynthetic @JvmName("getSkippedCountCompat")
    fun getSkippedCount() = skippedCount
    @Ignore @JvmSynthetic @JvmName("setSkippedCountCompat")
    fun setSkippedCount(value: Int) { skippedCount = value }

    @Ignore @JvmSynthetic @JvmName("getActiveRuleCountCompat")
    fun getActiveRuleCount() = activeRuleCount
    @Ignore @JvmSynthetic @JvmName("setActiveRuleCountCompat")
    fun setActiveRuleCount(value: Int) { activeRuleCount = value }

    @Ignore @JvmSynthetic @JvmName("getBlockedCountCompat")
    fun getBlockedCount() = blockedCount
    @Ignore @JvmSynthetic @JvmName("setBlockedCountCompat")
    fun setBlockedCount(value: Int) { blockedCount = value }

    @Ignore @JvmSynthetic @JvmName("getBlockedExactCountCompat")
    fun getBlockedExactCount() = blockedExactCount
    @Ignore @JvmSynthetic @JvmName("setBlockedExactCountCompat")
    fun setBlockedExactCount(value: Int) { blockedExactCount = value }

    @Ignore @JvmSynthetic @JvmName("getAllowedCountCompat")
    fun getAllowedCount() = allowedCount
    @Ignore @JvmSynthetic @JvmName("setAllowedCountCompat")
    fun setAllowedCount(value: Int) { allowedCount = value }

    @Ignore @JvmSynthetic @JvmName("getRedirectedCountCompat")
    fun getRedirectedCount() = redirectedCount
    @Ignore @JvmSynthetic @JvmName("setRedirectedCountCompat")
    fun setRedirectedCount(value: Int) { redirectedCount = value }

    @Ignore @JvmSynthetic @JvmName("getLastDownloadErrorCompat")
    fun getLastDownloadError() = lastDownloadError
    @Ignore @JvmSynthetic @JvmName("setLastDownloadErrorCompat")
    fun setLastDownloadError(value: String?) { lastDownloadError = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListIdCompat")
    fun getFilterListId() = filterListId
    @Ignore @JvmSynthetic @JvmName("setFilterListIdCompat")
    fun setFilterListId(value: Int?) { filterListId = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListSyntaxIdsCompat")
    fun getFilterListSyntaxIds() = filterListSyntaxIds
    @Ignore @JvmSynthetic @JvmName("setFilterListSyntaxIdsCompat")
    fun setFilterListSyntaxIds(value: String?) { filterListSyntaxIds = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListCompatibilityCompat")
    fun getFilterListCompatibility() = filterListCompatibility
    @Ignore @JvmSynthetic @JvmName("setFilterListCompatibilityCompat")
    fun setFilterListCompatibility(value: String?) { filterListCompatibility = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListCompatibilityScoreCompat")
    fun getFilterListCompatibilityScore() = filterListCompatibilityScore
    @Ignore @JvmSynthetic @JvmName("setFilterListCompatibilityScoreCompat")
    fun setFilterListCompatibilityScore(value: Int) { filterListCompatibilityScore = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListSelectedUrlCompat")
    fun getFilterListSelectedUrl() = filterListSelectedUrl
    @Ignore @JvmSynthetic @JvmName("setFilterListSelectedUrlCompat")
    fun setFilterListSelectedUrl(value: String?) { filterListSelectedUrl = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListNameCompat")
    fun getFilterListName() = filterListName
    @Ignore @JvmSynthetic @JvmName("setFilterListNameCompat")
    fun setFilterListName(value: String?) { filterListName = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListTagIdsCompat")
    fun getFilterListTagIds() = filterListTagIds
    @Ignore @JvmSynthetic @JvmName("setFilterListTagIdsCompat")
    fun setFilterListTagIds(value: String?) { filterListTagIds = value }

    @Ignore @JvmSynthetic @JvmName("getFilterListLanguageIdsCompat")
    fun getFilterListLanguageIds() = filterListLanguageIds
    @Ignore @JvmSynthetic @JvmName("setFilterListLanguageIdsCompat")
    fun setFilterListLanguageIds(value: String?) { filterListLanguageIds = value }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HostsSource) return false
        return id == other.id && enabled == other.enabled && url == other.url &&
            localModificationDate == other.localModificationDate &&
            onlineModificationDate == other.onlineModificationDate &&
            lastDownloadError == other.lastDownloadError
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + url.hashCode()
        result = 31 * result + if (enabled) 1 else 0
        result = 31 * result + localModificationDate.hashCode()
        result = 31 * result + onlineModificationDate.hashCode()
        result = 31 * result + lastDownloadError.hashCode()
        return result
    }

    companion object {
        const val USER_SOURCE_ID = 1
        const val USER_SOURCE_URL = "content://org.adaway/user/hosts"

        /** A source is a remote HTTPS URL or a local content-provider URI. */
        @JvmStatic
        fun isValidUrl(url: String?): Boolean =
            url?.startsWith("content://") == true || SourceHttpPolicy.isRemoteUrl(url)
    }
}
