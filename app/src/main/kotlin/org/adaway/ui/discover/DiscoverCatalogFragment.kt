package org.adaway.ui.discover

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.adaway.R
import org.adaway.databinding.FilterCatalogItemBinding
import org.adaway.databinding.FragmentDiscoverCatalogBinding
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostsSourceDao
import org.adaway.model.source.FilterListCatalog
import org.adaway.model.source.FilterListCatalog.CatalogEntry
import org.adaway.model.source.SourceUpdateService
import org.adaway.ui.hosts.FilterSetStore
import org.adaway.ui.source.SourceEditActivity
import org.adaway.util.AppExecutors
import java.util.Locale

/** Legacy curated catalog ported from FilterCatalogActivity, not mounted by current navigation. */
open class DiscoverCatalogFragment : Fragment() {
    private var binding: FragmentDiscoverCatalogBinding? = null
    private lateinit var hostsSourceDao: HostsSourceDao
    private var adapter: CatalogAdapter? = null
    private val existingUrls = hashSetOf<String>()
    private var subscriptions = DirectorySubscriptions()
    private lateinit var removals: DirectoryRemovalViewModel
    private var removalDialog: AlertDialog? = null
    private var removalRunning = false
    private var pendingOpen: Any? = null
    private var refreshAfterEditor = false
    private val selectedEntries = hashSetOf<CatalogEntry>()
    private var updatingSelectAll = false
    private var allEntries: List<CatalogEntry>? = null
    private var filteredEntries = emptyList<CatalogEntry>()
    private var currentSearchQuery = ""
    private var selectedPresetProfile: String? = null
    private val selectedProfileUrls = hashSetOf<String>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val views = FragmentDiscoverCatalogBinding.inflate(inflater, container, false)
        binding = views
        return views.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val views = checkNotNull(binding)
        hostsSourceDao = AppDatabase.getInstance(requireContext()).hostsSourceDao()
        views.catalogRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        views.addSelectedButton.setOnClickListener { addSelectedSources() }
        views.catalogSelectAllSwitch.setOnCheckedChangeListener { _, checked ->
            if (binding !== views || updatingSelectAll || allEntries == null) {
                return@setOnCheckedChangeListener
            }
            markCustomSelection()
            selectedEntries.clear()
            if (checked) filteredEntries.filterTo(selectedEntries) { it.url !in existingUrls }
            notifyCatalogRowsChanged()
            updateAddButton()
        }
        views.searchEditText.doOnTextChanged { text, _, _, _ ->
            currentSearchQuery = text?.toString().orEmpty()
            filterEntries()
        }
        views.chipSafe.setOnClickListener { applyPreset(FilterSetStore.PROFILE_SAFE) }
        views.chipBalanced.setOnClickListener { applyPreset(FilterSetStore.PROFILE_BALANCED) }
        views.chipAggressive.setOnClickListener { applyPreset(FilterSetStore.PROFILE_AGGRESSIVE) }
        views.chipCustom.setOnClickListener { markCustomSelection() }

        removals = ViewModelProvider(requireActivity())[DirectoryRemovalViewModel::class.java]
        removals.bind(this, views.root) { running, committed ->
            removalRunning = running
            for (target in committed) {
                if (subscriptions.byUrl[target.url] == target) existingUrls.remove(target.url)
            }
            if (committed.isNotEmpty()) subscriptions = subscriptions.without(committed)
            views.addSelectedButton.isEnabled = !running
            notifyCatalogRowsChanged()
            updateSelectAllSwitch()
        }
        refreshAfterEditor = false
        loadData(views)
    }

    override fun onResume() {
        super.onResume()
        if (refreshAfterEditor) {
            refreshAfterEditor = false
            binding?.let(::loadData)
        }
    }

    override fun onStop() {
        pendingOpen = null
        super.onStop()
    }

    override fun onDestroyView() {
        removalDialog?.dismiss()
        removalDialog = null
        pendingOpen = null
        subscriptions = DirectorySubscriptions()
        binding?.catalogRecyclerView?.adapter = null
        adapter = null
        super.onDestroyView()
        binding = null
    }

    private fun loadData(views: FragmentDiscoverCatalogBinding) {
        AppExecutors.getInstance().diskIO().execute {
            val rows = hostsSourceDao.getAll().map(::RemovalTarget)
            val fetchedUrls = rows.mapTo(hashSetOf()) { it.url }
            val owned = DirectorySubscriptions(rows)
            val entries = FilterListCatalog.getAll()
            runOnMainThreadIfAdded(views) {
                // Publish the snapshot together, honoring any search typed or restored during the load.
                existingUrls.clear()
                existingUrls.addAll(fetchedUrls)
                subscriptions = owned
                selectedEntries.removeAll { it.url in existingUrls }
                allEntries = entries
                filterEntries()
                adapter = CatalogAdapter()
                views.catalogRecyclerView.adapter = adapter
            }
        }
    }

    private fun filterEntries() {
        val entries = allEntries ?: return
        val query = currentSearchQuery.lowercase(Locale.ROOT).trim { it <= ' ' }
        val matches = entries.filter { entry ->
            query.isEmpty() || entry.label.lowercase(Locale.ROOT).contains(query) ||
                entry.url.lowercase(Locale.ROOT).contains(query) ||
                entry.category.name.lowercase(Locale.ROOT).contains(query)
        }
        updateFilteredEntries(matches)
        pruneHiddenSelection()
        updateSubtitle()
        updateAddButton()
    }

    private fun applyPreset(preset: String) {
        val views = binding ?: return
        val (entries, description) = when (preset) {
            FilterSetStore.PROFILE_SAFE ->
                FilterListCatalog.getDefaults() to R.string.filter_preset_safe_desc
            FilterSetStore.PROFILE_BALANCED ->
                FilterListCatalog.getBalancedPreset() to R.string.filter_preset_balanced_desc
            FilterSetStore.PROFILE_AGGRESSIVE ->
                FilterListCatalog.getAggressivePreset() to R.string.filter_preset_aggressive_desc
            else -> return
        }
        selectedEntries.clear()
        selectedPresetProfile = FilterSetStore.normalizePresetProfile(preset)
        selectedProfileUrls.clear()
        for (entry in entries) {
            selectedProfileUrls.add(entry.url)
            if (entry.url !in existingUrls) selectedEntries.add(entry)
        }
        pruneHiddenSelection()
        notifyCatalogRowsChanged()
        updateAddButton()
        Snackbar.make(views.catalogRecyclerView, description, Snackbar.LENGTH_SHORT).show()
    }

    private fun markCustomSelection() {
        selectedPresetProfile = null
        selectedProfileUrls.clear()
        binding?.chipCustom?.isChecked = true
    }

    private fun pruneHiddenSelection() {
        if (allEntries != null && selectedEntries.retainAll(filteredEntries.toSet())) {
            markCustomSelection()
        }
    }

    private fun updateSelectAllSwitch() {
        val views = binding ?: return
        val selectable = filteredEntries.filterNot { it.url in existingUrls }
        // Reflect selection without invoking the user's select/clear-all command.
        updatingSelectAll = true
        try {
            views.catalogSelectAllSwitch.isChecked =
                selectable.isNotEmpty() && selectedEntries.containsAll(selectable)
        } finally {
            updatingSelectAll = false
        }
    }

    private fun updateFilteredEntries(next: List<CatalogEntry>) {
        val previous = filteredEntries
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = previous.size
            override fun getNewListSize() = next.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                previous[oldItemPosition].url == next[newItemPosition].url

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = previous[oldItemPosition]
                val new = next[newItemPosition]
                return old.label == new.label && old.url == new.url && old.category == new.category
            }
        })
        filteredEntries = next
        adapter?.let { diff.dispatchUpdatesTo(it) }
    }

    private fun notifyCatalogRowsChanged() {
        val rows = adapter ?: return
        if (rows.itemCount > 0) rows.notifyItemRangeChanged(0, rows.itemCount)
    }

    private fun updateSubtitle() {
        val views = binding ?: return
        val total = allEntries.orEmpty().size
        views.catalogSubtitle.text = if (currentSearchQuery.isEmpty()) {
            resources.getQuantityString(R.plurals.filter_catalog_count, total, total)
        } else {
            getString(R.string.filter_catalog_showing_count, filteredEntries.size, total)
        }
    }

    private fun updateAddButton() {
        val views = binding ?: return
        updateSelectAllSwitch()
        val count = selectedEntries.size
        if (count > 0) {
            views.addSelectedButton.text = getString(R.string.filter_catalog_add_selected_count, count)
        }
        views.addSelectedButton.isVisible = count > 0
    }

    private fun addSelectedSources() {
        val views = binding ?: return
        if (selectedEntries.isEmpty()) return
        views.addSelectedButton.isVisible = false

        // Snapshot both sets on main; already-added entries still belong to the preset.
        val selectedUrls = selectedEntries.mapTo(hashSetOf()) { it.url }
        val existing = existingUrls.toSet()
        val profile = selectedPresetProfile
        val profileUrls = if (profile != null) selectedProfileUrls.toSet() else selectedUrls
        val appContext = requireContext().applicationContext
        AppExecutors.getInstance().diskIO().execute {
            val addedUrls = mutableListOf<String>()
            for (entry in FilterListCatalog.getAll()) {
                if (entry.url !in selectedUrls || entry.url in existing) continue
                hostsSourceDao.insert(entry.toHostsSource().apply { isEnabled = true })
                addedUrls.add(entry.url)
            }
            if (profileUrls.isNotEmpty()) {
                if (profile != null) {
                    FilterSetStore.savePresetProfile(appContext, profile, profileUrls)
                } else {
                    FilterSetStore.saveCustomProfile(appContext, profileUrls)
                }
            }
            if (addedUrls.isNotEmpty()) SourceUpdateService.enqueueUpdateNow(appContext)

            runOnMainThreadIfAdded(views) {
                existingUrls.addAll(addedUrls)
                selectedEntries.clear()
                selectedPresetProfile = null
                selectedProfileUrls.clear()
                notifyCatalogRowsChanged()
                updateAddButton()
                val added = addedUrls.size
                val message = if (added > 0) {
                    resources.getQuantityString(R.plurals.filter_added_success_count, added, added)
                } else {
                    getString(R.string.filter_preset_already_subscribed)
                }
                Snackbar.make(views.catalogRecyclerView, message, Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    private fun removeExistingSourceByUrl(url: String) {
        val views = binding ?: return
        val target = subscriptions.byUrl[url]
        if (target == null) {
            Snackbar.make(views.root, R.string.filterlists_selection_changed, Snackbar.LENGTH_LONG).show()
            return
        }
        removals.remove(setOf(target))
    }

    private fun openExistingSource(url: String) {
        val views = binding ?: return
        val request = Any()
        pendingOpen = request
        AppExecutors.getInstance().diskIO().execute {
            val source = hostsSourceDao.getByUrl(url).orElse(null) ?: return@execute
            runOnMainThreadIfAdded(views) {
                if (pendingOpen !== request) return@runOnMainThreadIfAdded
                pendingOpen = null
                refreshAfterEditor = true
                val intent = Intent(requireContext(), SourceEditActivity::class.java)
                intent.putExtra(SourceEditActivity.SOURCE_ID, source.id)
                startActivity(intent)
            }
        }
    }

    private fun runOnMainThreadIfAdded(views: FragmentDiscoverCatalogBinding, action: () -> Unit) {
        AppExecutors.getInstance().mainThread().execute {
            if (isAdded && binding === views) action()
        }
    }

    private class ViewHolder(val views: FilterCatalogItemBinding) : RecyclerView.ViewHolder(views.root) {
        val badgeColors = views.catalogItemBadge.textColors
        val badgeTint = views.catalogItemBadge.backgroundTintList
    }

    private inner class CatalogAdapter : RecyclerView.Adapter<ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return ViewHolder(FilterCatalogItemBinding.inflate(inflater, parent, false))
        }

        override fun getItemCount() = filteredEntries.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val entry = filteredEntries[position]
            val alreadyAdded = entry.url in existingUrls
            val selected = entry in selectedEntries
            val views = holder.views
            val card = views.root
            val toggle = views.catalogItemSwitch
            val badge = views.catalogItemBadge
            views.catalogItemName.text = entry.label
            badge.setText(entry.category.getLabelResId())
            if (entry.category.mayBreakServices()) {
                badge.backgroundTintList = ColorStateList.valueOf(badge.context.getColor(R.color.blocked))
                badge.setTextColor(badge.context.getColor(android.R.color.white))
            } else {
                badge.backgroundTintList = holder.badgeTint
                badge.setTextColor(holder.badgeColors)
            }
            views.catalogItemDescription.text =
                if (entry.url.length > 55) entry.url.take(52) + "..." else entry.url

            views.catalogItemAlreadyAdded.isVisible = alreadyAdded
            toggle.isVisible = !alreadyAdded
            toggle.contentDescription = getString(R.string.filter_catalog_toggle_description, entry.label)
            toggle.setOnCheckedChangeListener(null)
            toggle.isChecked = selected
            fun updateSelection(checked: Boolean) {
                markCustomSelection()
                if (checked) selectedEntries.add(entry) else selectedEntries.remove(entry)
                card.isChecked = checked
                card.contentDescription = rowDescription(entry, alreadyAdded, checked)
                updateAddButton()
            }
            toggle.setOnCheckedChangeListener { _, checked -> updateSelection(checked) }

            // Clear a recycled check before making an already-added card non-checkable.
            card.isCheckable = true
            card.isChecked = !alreadyAdded && selected
            card.isCheckable = !alreadyAdded
            card.contentDescription = rowDescription(entry, alreadyAdded, selected)
            if (alreadyAdded) {
                card.alpha = 0.7f
                card.setOnClickListener { openExistingSource(entry.url) }
                val target = subscriptions.byUrl[entry.url]
                card.setOnLongClickListener {
                    val current = binding ?: return@setOnLongClickListener true
                    if (removalRunning) return@setOnLongClickListener true
                    if (target == null) {
                        // Curated URLs also match manual sources. Manage those in the source editor.
                        openExistingSource(entry.url)
                        return@setOnLongClickListener true
                    }
                    pendingOpen = null
                    removalDialog?.dismiss()
                    removalDialog = MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.checkbox_list_context_delete)
                        .setMessage(entry.label)
                        .setPositiveButton(R.string.checkbox_list_context_delete) { _, _ ->
                            if (binding !== current) return@setPositiveButton
                            if (subscriptions.byUrl[entry.url] == target) {
                                removeExistingSourceByUrl(entry.url)
                            } else {
                                Snackbar.make(current.root, R.string.filterlists_selection_changed, Snackbar.LENGTH_LONG).show()
                            }
                        }
                        .setNegativeButton(R.string.button_cancel, null)
                        .show()
                    true
                }
            } else {
                card.alpha = 1f
                card.setOnLongClickListener(null)
                card.setOnClickListener {
                    // Select All can change the model before this holder is rebound.
                    val checked = entry !in selectedEntries
                    if (toggle.isChecked == checked) updateSelection(checked) else toggle.isChecked = checked
                    val index = holder.bindingAdapterPosition
                    if (index != RecyclerView.NO_POSITION) notifyItemChanged(index)
                }
            }
        }

        private fun rowDescription(entry: CatalogEntry, added: Boolean, selected: Boolean): String {
            val description = when {
                added -> R.string.filter_catalog_row_already_added
                selected -> R.string.filter_catalog_row_selected
                else -> R.string.filter_catalog_row_not_selected
            }
            return getString(description, entry.label)
        }
    }
}
