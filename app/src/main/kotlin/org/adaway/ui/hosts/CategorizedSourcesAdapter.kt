package org.adaway.ui.hosts

import android.content.Context
import android.content.res.Resources
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.RotateAnimation
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.switchmaterial.SwitchMaterial
import org.adaway.R
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.SourceType
import org.adaway.model.source.FilterListCategory
import org.adaway.model.source.FilterListCompatibility
import org.adaway.model.source.SourceLoader
import org.adaway.ui.hosts.FilterListItem.CategoryHeader
import org.adaway.ui.hosts.FilterListItem.SourceItem
import java.time.Duration
import java.time.ZonedDateTime
import java.util.EnumMap
import java.util.EnumSet

/**
 * Filter sources organized into expandable categories, with per-source switches,
 * host counts and update status.
 *
 * @author AdAway Contributors
 */
@JvmSuppressWildcards
open class CategorizedSourcesAdapter(
    private val callback: HostsSourcesViewCallback,
    private val categoryState: SourceCategoryViewState,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val items: MutableList<FilterListItem> = ArrayList()
    private val tappedHeaders: MutableSet<FilterListCategory> = EnumSet.noneOf(FilterListCategory::class.java)
    private val tappedSources: MutableSet<Int> = HashSet()
    private var currentSources: List<HostsSource> = emptyList()

    init {
        stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
    }

    open fun updateSources(sources: List<HostsSource>?) {
        currentSources = ArrayList(sources.orEmpty())
        submitList(currentSources)
        tappedHeaders.clear()
        tappedSources.clear()
    }

    private fun rebuildFromCurrentSources() {
        submitList(currentSources)
    }

    open fun submitList(sources: List<HostsSource>?) {
        val grouped = EnumMap<FilterListCategory, MutableList<HostsSource>>(FilterListCategory::class.java)
        for (source in sources.orEmpty()) {
            grouped.getOrPut(FilterListItem.categoryFor(source)) { ArrayList() }.add(source)
        }

        val nextItems = ArrayList<FilterListItem>()
        for (category in DISPLAY_ORDER) {
            val categorySources = grouped[category].orEmpty()
            if (categorySources.isEmpty() && category != FilterListCategory.CUSTOM) continue

            var enabledCount = 0
            var totalHosts = 0L
            for (source in categorySources) {
                if (source.isEnabled()) {
                    enabledCount++
                    totalHosts += source.getSize()
                }
            }
            val expanded = categoryState.isExpanded(category)
            nextItems.add(CategoryHeader(category, enabledCount, categorySources.size, totalHosts, expanded))
            if (expanded) {
                for (source in categorySources) {
                    nextItems.add(SourceItem(source, source.hasNewerOnlineCopy()))
                }
            }
        }
        updateItems(nextItems)
    }

    private fun updateItems(nextItems: List<FilterListItem>) {
        val previousItems = ArrayList(items)
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = previousItems.size

            override fun getNewListSize(): Int = nextItems.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                isSameItem(previousItems[oldItemPosition], nextItems[newItemPosition])

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                // A physical switch changes immediately, even if two Room snapshots compare equal.
                val old = previousItems[oldItemPosition]
                if (old is CategoryHeader && old.getCategory() in tappedHeaders) return false
                if (old is SourceItem && old.getId() in tappedSources) return false
                return hasSameContent(old, nextItems[newItemPosition])
            }
        })
        items.clear()
        items.addAll(nextItems)
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemViewType(position: Int): Int =
        if (items[position].getItemType() == FilterListItem.TYPE_CATEGORY_HEADER) {
            VIEW_TYPE_CATEGORY
        } else {
            VIEW_TYPE_SOURCE
        }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_CATEGORY) {
            CategoryViewHolder(inflater.inflate(R.layout.filter_category_header, parent, false))
        } else {
            SourceViewHolder(inflater.inflate(R.layout.filter_source_item, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        when {
            holder is CategoryViewHolder && item is CategoryHeader -> bindCategory(holder, item)
            holder is SourceViewHolder && item is SourceItem -> bindSource(holder, item)
        }
    }

    private fun bindCategory(holder: CategoryViewHolder, header: CategoryHeader) {
        val context = holder.itemView.context
        val category = header.getCategory()
        val categoryLabel = context.getString(category.getLabelResId())
        val enabledCount = header.getEnabledCount()
        val totalCount = header.getTotalCount()
        holder.icon.setImageResource(header.getCategoryIcon())
        holder.title.text = categoryLabel
        holder.toggle.contentDescription =
            context.getString(R.string.filter_category_toggle_description, categoryLabel)
        holder.toggle.setOnCheckedChangeListener(null)

        if (category == FilterListCategory.CUSTOM && totalCount == 0) {
            holder.summary.setText(R.string.filter_catalog_subtitle)
            holder.card.setOnClickListener { callback.requestAddCustomSource() }
            holder.toggle.isChecked = false
            holder.toggle.isEnabled = false
            ViewCompat.setStateDescription(holder.toggle, context.getString(R.string.filter_category_state_empty))
            holder.expandIndicator.visibility = View.VISIBLE
            return
        }

        if (header.isAnyEnabled()) {
            holder.summary.text = context.resources.getQuantityString(
                R.plurals.filter_category_summary_enabled,
                header.getTotalHosts().coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                enabledCount, totalCount, formatHostCount(header.getTotalHosts()),
            )
        } else {
            holder.summary.setText(R.string.filter_category_summary_disabled)
        }
        holder.toggle.isEnabled = totalCount > 0
        holder.toggle.isChecked = totalCount > 0 && enabledCount >= totalCount
        ViewCompat.setStateDescription(holder.toggle, getCategoryStateDescription(context, enabledCount, totalCount))
        holder.toggle.setOnCheckedChangeListener { _, enabled ->
            tappedHeaders.add(category)
            setAllInCategory(category, enabled)
        }

        holder.expandIndicator.rotation = if (header.isExpanded()) 180f else 0f
        holder.card.setOnClickListener {
            val wasExpanded = header.isExpanded()
            categoryState.setExpanded(category, !wasExpanded)
            val animation = RotateAnimation(
                if (wasExpanded) 180f else 0f, if (wasExpanded) 0f else 180f,
                RotateAnimation.RELATIVE_TO_SELF, 0.5f, RotateAnimation.RELATIVE_TO_SELF, 0.5f,
            )
            animation.duration = 200
            animation.fillAfter = true
            holder.expandIndicator.startAnimation(animation)
            rebuildFromCurrentSources()
        }
        holder.expandIndicator.visibility = if (totalCount > 0) View.VISIBLE else View.INVISIBLE
    }

    private fun setAllInCategory(category: FilterListCategory, enabled: Boolean) {
        val ids = ArrayList<Int>()
        for (source in currentSources) {
            if (FilterListItem.categoryFor(source) == category) ids.add(source.getId())
        }
        callback.setGroupEnabled(ids, enabled)
    }

    private fun bindSource(holder: SourceViewHolder, item: SourceItem) {
        val context = holder.itemView.context
        val source = item.getSource()
        holder.label.text = item.getLabel()
        val statusText = getStatusText(context, item)
        val provenanceText = buildSourceProvenanceSummary(item, context.resources)
        holder.status.text = if (provenanceText.isEmpty()) statusText else "$statusText\n$provenanceText"

        val error = item.getLastDownloadError()
        if (error != null && notBlank(error)) {
            val message = downloadErrorResource(source.getType(), error, item.getSize() > 0)
            if (message != R.string.filter_source_download_error) {
                holder.error.maxLines = Int.MAX_VALUE
                holder.error.setText(message)
            } else {
                holder.error.maxLines = holder.defaultErrorMaxLines
                holder.error.text = context.getString(message, truncateError(error))
            }
            holder.error.visibility = View.VISIBLE
        } else {
            holder.error.visibility = View.GONE
        }

        holder.hostCountBadge.text = formatHostCount(item.getSize().toLong())
        holder.hostCountBadge.visibility =
            if (item.getSize() > 0 && item.isEnabled()) View.VISIBLE else View.GONE

        // Newly added, enabled sources need a first-download action even without update metadata.
        val showUpdateButton = item.canUpdate()
        holder.updateIndicator.visibility = if (showUpdateButton) View.VISIBLE else View.GONE
        holder.updateIndicator.contentDescription =
            context.getString(R.string.filter_source_update_action, item.getLabel())
        holder.updateIndicator.setOnClickListener(null)
        holder.updateIndicator.isClickable = showUpdateButton
        if (showUpdateButton) {
            holder.updateIndicator.setOnClickListener { callback.updateSource(source) }
        }

        holder.toggle.setOnCheckedChangeListener(null)
        holder.toggle.isChecked = item.isEnabled()
        holder.toggle.contentDescription =
            context.getString(R.string.filter_source_toggle_description, item.getLabel())
        holder.toggle.setOnCheckedChangeListener { _, checked ->
            tappedSources.add(source.getId())
            callback.setEnabled(source, checked)
        }
        holder.card.setOnClickListener { callback.edit(source) }
    }

    private fun getCategoryStateDescription(context: Context, enabledCount: Int, totalCount: Int): String =
        when {
            totalCount <= 0 -> context.getString(R.string.filter_category_state_empty)
            enabledCount >= totalCount -> context.getString(R.string.filter_category_state_all_enabled)
            enabledCount > 0 -> context.resources.getQuantityString(
                R.plurals.filter_category_state_some_enabled, enabledCount, enabledCount, totalCount,
            )
            else -> context.getString(R.string.filter_category_state_disabled)
        }

    private fun getStatusText(context: Context, source: SourceItem): String {
        if (!source.isEnabled()) return context.getString(R.string.filter_disabled)
        val lastUpdate = source.getLocalModificationDate() ?: return context.getString(
            if (source.getSize() > 0) R.string.filter_update_available else R.string.filter_never_updated
        )
        if (source.isUpdateAvailable()) return context.getString(R.string.filter_update_available)
        return context.getString(R.string.filter_last_updated, getApproximateDelay(context, lastUpdate))
    }

    private fun getApproximateDelay(context: Context, from: ZonedDateTime): String {
        val resources = context.resources
        val minutes = Duration.between(from, ZonedDateTime.now()).toMinutes()
        if (minutes < 60) return resources.getString(R.string.hosts_source_few_minutes)
        val hours = minutes / 60
        if (hours < 24) {
            return resources.getQuantityString(R.plurals.hosts_source_hours, hours.toInt(), hours.toInt())
        }
        val days = hours / 24
        if (days < 30) {
            return resources.getQuantityString(R.plurals.hosts_source_days, days.toInt(), days.toInt())
        }
        val months = days.toInt() / 30
        return resources.getQuantityString(R.plurals.hosts_source_months, months, months)
    }

    private fun formatHostCount(size: Long): String {
        if (size <= 0) return "0"
        val prefixIndex = ((size.toString().length - 1) / 3 - 1).coerceAtMost(QUANTITY_PREFIXES.lastIndex)
        if (prefixIndex < 0) return size.toString()
        val rounded = Math.round(size / Math.pow(10.0, (prefixIndex + 1) * 3.0))
        return rounded.toString() + QUANTITY_PREFIXES[prefixIndex]
    }

    open class CategoryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        @JvmField val card: MaterialCardView = itemView.findViewById(R.id.categoryCard)
        @JvmField val icon: ImageView = itemView.findViewById(R.id.categoryIcon)
        @JvmField val title: TextView = itemView.findViewById(R.id.categoryTitle)
        @JvmField val summary: TextView = itemView.findViewById(R.id.categorySummary)
        @JvmField val toggle: MaterialSwitch = itemView.findViewById(R.id.categorySwitch)
        @JvmField val expandIndicator: ImageView = itemView.findViewById(R.id.expandIndicator)
    }

    open class SourceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        @JvmField val card: MaterialCardView = itemView.findViewById(R.id.sourceCard)
        @JvmField val toggle: SwitchMaterial = itemView.findViewById(R.id.sourceSwitch)
        @JvmField val label: TextView = itemView.findViewById(R.id.sourceLabel)
        @JvmField val status: TextView = itemView.findViewById(R.id.sourceStatus)
        @JvmField val error: TextView = itemView.findViewById(R.id.sourceDownloadError)
        @JvmField val defaultErrorMaxLines: Int = error.maxLines
        @JvmField val hostCountBadge: TextView = itemView.findViewById(R.id.hostCountBadge)
        @JvmField val updateIndicator: ImageView = itemView.findViewById(R.id.updateIndicator)
    }

    companion object {
        private const val VIEW_TYPE_CATEGORY = 0
        private const val VIEW_TYPE_SOURCE = 1
        private val QUANTITY_PREFIXES = arrayOf("k", "M", "G")
        private const val SOURCE_DETAIL_SEPARATOR = " \u2022 "
        private val DISPLAY_ORDER = arrayOf(
            FilterListCategory.USER,
            FilterListCategory.ADS,
            FilterListCategory.YOUTUBE,
            FilterListCategory.MALWARE,
            FilterListCategory.PRIVACY,
            FilterListCategory.CRYPTO,
            FilterListCategory.ANNOYANCES,
            FilterListCategory.REGIONAL,
            FilterListCategory.SOCIAL,
            FilterListCategory.DEVICE,
            FilterListCategory.SERVICE,
            FilterListCategory.FILTERLISTS,
            FilterListCategory.CUSTOM,
        )

        @JvmStatic
        private fun isSameItem(oldItem: FilterListItem, newItem: FilterListItem): Boolean {
            if (oldItem.getItemType() != newItem.getItemType()) return false
            return when {
                oldItem is CategoryHeader && newItem is CategoryHeader ->
                    oldItem.getCategory() == newItem.getCategory()
                oldItem is SourceItem && newItem is SourceItem ->
                    oldItem.getId() == newItem.getId() && oldItem.getUrl() == newItem.getUrl()
                else -> false
            }
        }

        @JvmStatic
        private fun hasSameContent(oldItem: FilterListItem, newItem: FilterListItem): Boolean {
            if (!isSameItem(oldItem, newItem)) return false
            if (oldItem is CategoryHeader && newItem is CategoryHeader) {
                return oldItem.getEnabledCount() == newItem.getEnabledCount() &&
                    oldItem.getTotalCount() == newItem.getTotalCount() &&
                    oldItem.getTotalHosts() == newItem.getTotalHosts() &&
                    oldItem.isExpanded() == newItem.isExpanded()
            }
            oldItem as SourceItem
            newItem as SourceItem
            return oldItem.isEnabled() == newItem.isEnabled() &&
                oldItem.getSize() == newItem.getSize() &&
                oldItem.isUpdateAvailable() == newItem.isUpdateAvailable() &&
                oldItem.getLabel() == newItem.getLabel() &&
                oldItem.getUrl() == newItem.getUrl() &&
                oldItem.getLocalModificationDate() == newItem.getLocalModificationDate() &&
                oldItem.getOnlineModificationDate() == newItem.getOnlineModificationDate() &&
                oldItem.getLastDownloadError() == newItem.getLastDownloadError() &&
                oldItem.getSkippedCount() == newItem.getSkippedCount() &&
                oldItem.getFilterListId() == newItem.getFilterListId() &&
                oldItem.getFilterListSelectedUrl() == newItem.getFilterListSelectedUrl() &&
                oldItem.getFilterListName() == newItem.getFilterListName() &&
                oldItem.getFilterListSyntaxIds() == newItem.getFilterListSyntaxIds() &&
                oldItem.getFilterListCompatibility() == newItem.getFilterListCompatibility() &&
                oldItem.getFilterListCompatibilityScore() == newItem.getFilterListCompatibilityScore() &&
                oldItem.getFilterListTagIds() == newItem.getFilterListTagIds() &&
                oldItem.getFilterListLanguageIds() == newItem.getFilterListLanguageIds()
        }

        // The one-argument Java API is also used without Android resources by local callers.
        // UI rows always supply the resources of their own (possibly localized) context.
        @JvmStatic
        @JvmOverloads
        fun buildSourceProvenanceSummary(source: SourceItem, resources: Resources? = null): String {
            val parts = ArrayList<String>()
            val hasDirectoryMetadata = source.getFilterListId() != null ||
                notBlank(source.getFilterListName()) || notBlank(source.getFilterListSyntaxIds())
            val compatibility = source.getFilterListCompatibility()?.trim { it <= ' ' }.orEmpty()
            if (source.getCategory() == FilterListCategory.FILTERLISTS &&
                (hasDirectoryMetadata || compatibility.isNotEmpty())
            ) {
                parts.add(resources?.getString(R.string.filter_category_filterlists) ?: "FilterLists.com")
                if (hasDirectoryMetadata) {
                    val ids = FilterListCompatibility.decodeSyntaxIds(source.getFilterListSyntaxIds())
                    val summary = FilterListCompatibility.disclosure(ids).status
                    parts.add(resources?.getString(summary) ?: FilterListCompatibility.rowSummary(ids))
                } else {
                    // Legacy rows may contain only the persisted FilterListCompatibility.describe value.
                    val summary = when (compatibility) {
                        "DNS-safe" -> R.string.source_status_dns_safe_short
                        "Unknown syntax" -> R.string.source_status_unknown_syntax_short
                        "Domain extraction only" -> R.string.source_status_domains_only
                        else -> null
                    }
                    parts.add(if (resources != null && summary != null) resources.getString(summary) else compatibility)
                }
            }
            val skipped = source.getSkippedCount()
            if (skipped > 0) {
                parts.add(resources?.getQuantityString(R.plurals.source_status_skipped, skipped, skipped)
                    ?: "$skipped skipped")
            }
            return parts.joinToString(SOURCE_DETAIL_SEPARATOR)
        }

        @JvmStatic
        private fun notBlank(value: String?): Boolean = value != null && value.any { it > ' ' }

        @JvmStatic
        private fun truncateError(error: String): String =
            if (error.length > 160) error.substring(0, 157) + "..." else error

        @JvmStatic
        @JvmOverloads
        @StringRes
        fun downloadErrorResource(type: SourceType?, error: String, hasRules: Boolean = false): Int {
            if (error == SourceLoader.UNSUPPORTED_RULES_MESSAGE) {
                return if (hasRules) R.string.filter_source_previous_rules else R.string.filter_source_no_dns_rules
            }
            // Both import paths persist the framework message, not the exception type.
            if (type == SourceType.FILE && error.startsWith("Permission Denial: opening provider ") &&
                error.endsWith(" requires that you obtain access using ACTION_OPEN_DOCUMENT or related APIs")
            ) {
                return R.string.source_edit_file_grant_denied
            }
            return R.string.filter_source_download_error
        }
    }
}
