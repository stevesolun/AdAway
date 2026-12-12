package org.adaway.ui.hosts

import androidx.annotation.DrawableRes
import org.adaway.db.entity.HostsSource
import org.adaway.model.source.FilterListCatalog
import org.adaway.model.source.FilterListCategory
import org.adaway.ui.discover.DirectoryRemoval
import java.time.ZonedDateTime

/** A category header or source in the filter list RecyclerView. */
abstract class FilterListItem {
    abstract fun getItemType(): Int

    open class CategoryHeader(
        private val category: FilterListCategory,
        private val enabledCount: Int,
        private val totalCount: Int,
        private val totalHosts: Long,
        private var expanded: Boolean,
    ) : FilterListItem() {
        override fun getItemType(): Int = TYPE_CATEGORY_HEADER

        open fun getCategory(): FilterListCategory = category

        open fun getEnabledCount(): Int = enabledCount

        open fun getTotalCount(): Int = totalCount

        open fun getTotalHosts(): Long = totalHosts

        open fun isExpanded(): Boolean = expanded

        open fun setExpanded(expanded: Boolean) {
            this.expanded = expanded
        }

        open fun hasAnySources(): Boolean = totalCount > 0

        open fun isAllEnabled(): Boolean = enabledCount == totalCount && totalCount > 0

        open fun isAnyEnabled(): Boolean = enabledCount > 0

        @DrawableRes
        open fun getCategoryIcon(): Int = category.getIconResId()

        /** Indicates whether the UI should warn about breaking common services. */
        open fun mayBreakServices(): Boolean = category.mayBreakServices()
    }

    /** Keep the source for actions, but snapshot its display fields for RecyclerView diffs. */
    open class SourceItem(
        private val source: HostsSource,
        private val updateAvailable: Boolean,
    ) : FilterListItem() {
        private val category = categoryFor(source)
        private val id = source.getId()
        private val label = source.getLabel()
        private val url = source.getUrl()
        private val enabled = source.isEnabled()
        private val size = source.getSize()
        private val localModificationDate = source.getLocalModificationDate()
        private val onlineModificationDate = source.getOnlineModificationDate()
        private val lastDownloadError = source.getLastDownloadError()
        private val skippedCount = source.getSkippedCount()
        private val filterListId = source.getFilterListId()
        private val filterListSelectedUrl = source.filterListSelectedUrl
        private val filterListName = source.getFilterListName()
        private val filterListSyntaxIds = source.getFilterListSyntaxIds()
        private val filterListCompatibility = source.getFilterListCompatibility()
        private val filterListCompatibilityScore = source.getFilterListCompatibilityScore()
        private val filterListTagIds = source.getFilterListTagIds()
        private val filterListLanguageIds = source.getFilterListLanguageIds()

        override fun getItemType(): Int = TYPE_SOURCE_ITEM

        open fun getSource(): HostsSource = source

        open fun getCategory(): FilterListCategory = category

        open fun isUpdateAvailable(): Boolean = updateAvailable

        internal fun canUpdate(): Boolean = enabled && (updateAvailable || localModificationDate == null)

        open fun getId(): Int = id

        open fun getLabel(): String = label

        open fun getUrl(): String = url

        open fun isEnabled(): Boolean = enabled

        open fun getSize(): Int = size

        open fun getLocalModificationDate(): ZonedDateTime? = localModificationDate

        open fun getOnlineModificationDate(): ZonedDateTime? = onlineModificationDate

        open fun getLastDownloadError(): String? = lastDownloadError

        open fun getSkippedCount(): Int = skippedCount

        open fun getFilterListId(): Int? = filterListId

        fun getFilterListSelectedUrl(): String? = filterListSelectedUrl

        open fun getFilterListName(): String? = filterListName

        open fun getFilterListSyntaxIds(): String? = filterListSyntaxIds

        open fun getFilterListCompatibility(): String? = filterListCompatibility

        open fun getFilterListCompatibilityScore(): Int = filterListCompatibilityScore

        open fun getFilterListTagIds(): String? = filterListTagIds

        open fun getFilterListLanguageIds(): String? = filterListLanguageIds
    }

    companion object {
        internal fun categoryFor(source: HostsSource): FilterListCategory =
            if (DirectoryRemoval.hasConsistentProvenance(source)) FilterListCatalog.getCategoryForSource(source)
            else FilterListCatalog.getCategoryForUrl(source.url)

        const val TYPE_CATEGORY_HEADER = 0
        const val TYPE_SOURCE_ITEM = 1
    }
}
