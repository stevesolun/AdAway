package org.adaway.ui.discover

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.databinding.FragmentDiscoverFilterlistsBinding
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostsSourceDao
import org.adaway.db.entity.HostsSource
import org.adaway.model.source.FilterListCompatibility
import org.adaway.model.source.FilterListsDirectoryApi
import org.adaway.model.source.FilterListsDirectoryApi.Language
import org.adaway.model.source.FilterListsDirectoryApi.ListSummary
import org.adaway.model.source.FilterListsDirectoryApi.Tag
import org.adaway.model.source.FilterListsSourceMetadata
import org.adaway.model.source.SourceUpdateService
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker
import org.adaway.ui.source.SourceEditActivity
import org.adaway.util.AppExecutors
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Callable
import kotlin.math.floor

/** Browse, filter and subscribe to the FilterLists.com directory. */
open class DiscoverFilterListsFragment : Fragment() {
    private var binding: FragmentDiscoverFilterlistsBinding? = null
    private lateinit var hostsSourceDao: HostsSourceDao
    private var adapter: Adapter? = null
    private var all = emptyList<ListSummary>()
    private val filtered = mutableListOf<ListSummary>()
    private var syntaxNames = emptyMap<Int, String>()
    private val resolvedUrlCache = hashMapOf<Int, String>()
    private var subscriptions = DirectorySubscriptions()
    private lateinit var removals: DirectoryRemovalViewModel
    private var removalDialog: AlertDialog? = null
    private var removalRunning = false
    private lateinit var tab: TabSelection
    private lateinit var selectedListIds: MutableSet<Int>

    private var filters = DirectoryFilters()
    private var directorySnapshotLoaded = false
    private var subscriptionsLoaded = false
    private var viewStateRestored = false

    private var currentWorkingId: Int? = null
    private var monotonicLastDone = -1
    private var monotonicLastTotal = -1
    private var directoryLoading = false
    private var directoryLoadFailed = false
    private var bulkOperationRunning = false
    private var latestWork: WorkInfo? = null
    // WorkManager can deliver CANCELLED before the worker saves the final recovery IDs.
    // The worker publishes this marker atomically with the winning run's ledger.
    private val recoveryListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == FilterListsSubscribeAllWorker.KEY_LAST_RUN_FINISHED_AT && !bulkOperationRunning) {
            refreshLastRunReviewAction(true)
        }
    }
    private var pendingRowOpen: Any? = null
    private var activeSnackbar: Snackbar? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastAdapterRefreshMs = 0L
    private val sourcesUiRefresh = Runnable {
        lastAdapterRefreshMs = SystemClock.elapsedRealtime()
        notifyFilterListRowsChanged()
    }

    internal class DirectoryFilters {
        var tagId = 0
        var languageId = 0
        var query = ""
        var compatibleOnly = false
        var subscribedOnly = false
    }

    /** Bottom navigation replaces Discover. Keep the checks and their filters together for this activity. */
    class TabSelection : ViewModel() {
        internal val filters = DirectoryFilters()
        internal val checkedIds = hashSetOf<Int>()
        internal val additions = mutableMapOf<Int, PendingAddition>()
        internal val additionResult = MutableLiveData<AdditionResult?>()
        @Volatile internal var preparing: Any? = null
        internal val bulkResult = MutableLiveData<BulkResult?>()
    }

    internal class BulkResult(val started: Boolean, val retryCount: Int = 0)

    internal class AdditionResult(val id: Int, val message: Int, val committed: RemovalTarget?)

    /** The final ownership check and an Off tap compete here, never under a UI-held database lock. */
    internal class PendingAddition {
        @Volatile var cancelled = false
            private set
        @Volatile var saved: RemovalTarget? = null
            private set

        @Synchronized
        fun cancel(): Boolean {
            if (saved != null) return false
            cancelled = true
            return true
        }

        @Synchronized
        fun publish(target: RemovalTarget) {
            if (cancelled) throw Cancelled()
            saved = target
        }

        class Cancelled : RuntimeException()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tab = ViewModelProvider(requireActivity())[TabSelection::class.java]
        selectedListIds = if (parentFragment is DiscoverFragment) {
            filters = tab.filters
            tab.checkedIds
        } else {
            hashSetOf()
        }
        if (savedInstanceState == null) return
        savedInstanceState.getIntegerArrayList(STATE_SELECTED_IDS)?.let { ids ->
            selectedListIds.clear()
            selectedListIds.addAll(ids)
        }
        filters.tagId = savedInstanceState.getInt(STATE_TAG_ID)
        filters.languageId = savedInstanceState.getInt(STATE_LANGUAGE_ID)
        filters.query = savedInstanceState.getString(STATE_QUERY).orEmpty()
        filters.compatibleOnly = savedInstanceState.getBoolean(STATE_COMPATIBLE_ONLY)
        filters.subscribedOnly = savedInstanceState.getBoolean(STATE_SUBSCRIBED_ONLY)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putIntegerArrayList(STATE_SELECTED_IDS, ArrayList(selectedListIds))
        outState.putInt(STATE_TAG_ID, filters.tagId)
        outState.putInt(STATE_LANGUAGE_ID, filters.languageId)
        outState.putString(STATE_QUERY, filters.query)
        outState.putBoolean(STATE_COMPATIBLE_ONLY, filters.compatibleOnly)
        outState.putBoolean(STATE_SUBSCRIBED_ONLY, filters.subscribedOnly)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val views = FragmentDiscoverFilterlistsBinding.inflate(inflater, container, false)
        binding = views
        directorySnapshotLoaded = false
        subscriptionsLoaded = false
        viewStateRestored = false
        return views.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val views = checkNotNull(binding)
        hostsSourceDao = AppDatabase.getInstance(requireContext()).hostsSourceDao()
        views.filterlistsRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        adapter = Adapter()
        views.filterlistsRecyclerView.adapter = adapter

        views.filterlistsSearchEditText.setText(filters.query)
        views.filterlistsCompatibleOnlySwitch.isChecked = filters.compatibleOnly
        views.filterlistsShowSubscribedSwitch.isChecked = filters.subscribedOnly
        // Restore the semantic language ID, never a position in an older metadata adapter.
        views.languageSpinner.isSaveEnabled = false
        views.filterlistsSearchEditText.doOnTextChanged { text, _, _, _ ->
            filters.query = text?.toString().orEmpty()
            filter()
        }
        views.filterlistsCompatibleOnlySwitch.setOnCheckedChangeListener { _, checked ->
            filters.compatibleOnly = checked
            filter()
        }
        views.filterlistsShowSubscribedSwitch.setOnCheckedChangeListener { _, checked ->
            filters.subscribedOnly = checked
            filter()
        }

        views.filterlistsClearSelection.setOnClickListener {
            selectedListIds.clear()
            refreshBulkActionsState()
            notifyFilterListRowsChanged()
        }
        views.filterlistsSubscribeVisibleButton.setOnClickListener { confirmSubscribeAll(false) }
        views.filterlistsRemoveVisibleButton.setOnClickListener { confirmUnsubscribeAll(false) }
        views.filterlistsSubscribeAllButton.setOnClickListener { confirmSubscribeAll(true) }
        views.filterlistsRemoveAllButton.setOnClickListener { confirmUnsubscribeAll(true) }
        views.filterlistsCancelBulkButton.setOnClickListener { cancelSubscribeAll() }
        views.filterlistsStateRetryButton.setOnClickListener { load() }
        views.filterlistsReviewLastRunButton.setOnClickListener { showLastRunReviewDialog() }
        views.filterlistsRetryLastRunButton.setOnClickListener { retryLastRunNoUrlLists() }
        views.filterlistsReviewUnsupportedButton.setOnClickListener { reviewLastRunUnsupportedLists() }
        preferences().registerOnSharedPreferenceChangeListener(recoveryListener)
        refreshLastRunReviewAction(true)

        removals = ViewModelProvider(requireActivity())[DirectoryRemovalViewModel::class.java]
        removals.bind(this, views.root) { running, committed ->
            removalRunning = running
            if (running) activeSnackbar?.dismiss()
            if (committed.isNotEmpty()) subscriptions = subscriptions.without(committed)
            if (filters.subscribedOnly && committed.isNotEmpty()) filter() else refreshBulkActionsState()
            notifyFilterListRowsChanged()
        }
        observeSubscriptions(views)
        tab.additionResult.observe(viewLifecycleOwner) { result ->
            if (result == null) return@observe
            tab.additionResult.value = null
            // Room's projection can still be queued. Keep this exact row reversible in the meantime.
            result.committed?.let { subscriptions = subscriptions.withAdded(it) }
            refreshProgress()
            if (filters.subscribedOnly && result.committed != null) filter() else {
                refreshBulkActionsState()
                notifyFilterListRowChanged(result.id)
            }
            showSnackbar(getString(result.message))
        }
        tab.bulkResult.observe(viewLifecycleOwner) { result ->
            if (result == null) return@observe
            tab.bulkResult.value = null
            if (!result.started) updateBulkProgress(latestWork)
            val message = when {
                !result.started -> getString(R.string.filterlists_update_subscription_failed)
                result.retryCount > 0 -> getString(R.string.filterlists_retry_last_run_started, result.retryCount)
                else -> getString(R.string.filterlists_running_in_background)
            }
            showSnackbar(message)
        }
        if (tab.preparing != null) showPreparing(views)
        WorkManager.getInstance(requireContext())
            .getWorkInfosForUniqueWorkLiveData(FilterListsSubscribeAllWorker.UNIQUE_WORK_NAME)
            .observe(viewLifecycleOwner) { infos -> updateBulkProgress(pickBestWorkInfo(infos)) }
        load()
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        viewStateRestored = true
        filter()
    }

    override fun onStop() {
        super.onStop()
        pendingRowOpen?.let(::finishRowOpen)
    }

    override fun onDestroyView() {
        preferences().unregisterOnSharedPreferenceChangeListener(recoveryListener)
        mainHandler.removeCallbacks(sourcesUiRefresh)
        pendingRowOpen = null
        activeSnackbar?.dismiss()
        activeSnackbar = null
        removalDialog?.dismiss()
        removalDialog = null
        subscriptions = DirectorySubscriptions()
        removalRunning = false
        binding?.filterlistsRecyclerView?.adapter = null
        adapter = null
        super.onDestroyView()
        binding = null
    }

    private fun observeSubscriptions(views: FragmentDiscoverFilterlistsBinding) {
        val sourceRows = hostsSourceDao.loadAll()
        sourceRows.observe(viewLifecycleOwner) { sources ->
            val snapshot = sources.orEmpty().toList()
            AppExecutors.getInstance().diskIO().execute {
                val projected = DirectorySubscriptions(snapshot.map(::RemovalTarget))
                runOnMainThreadIfAdded(views) {
                    // A later Room emission supersedes a delayed background projection.
                    if (sourceRows.value !== sources) return@runOnMainThreadIfAdded
                    subscriptionsLoaded = true
                    subscriptions = projected
                    if (filters.subscribedOnly) {
                        filter()
                    } else {
                        refreshBulkActionsState()
                        requestAdapterRefreshThrottled(1000)
                    }
                }
            }
        }
    }

    private fun requestAdapterRefreshThrottled(minIntervalMs: Long) {
        val wait = (lastAdapterRefreshMs + minIntervalMs - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        mainHandler.removeCallbacks(sourcesUiRefresh)
        mainHandler.postDelayed(sourcesUiRefresh, wait)
    }

    private fun updateBulkProgress(info: WorkInfo?) {
        val views = binding ?: return
        latestWork = info
        if (tab.preparing != null) {
            showPreparing(views)
            return
        }
        val running = info?.state == WorkInfo.State.RUNNING || info?.state == WorkInfo.State.ENQUEUED
        val stopping = running && isSubscribeAllStopping()
        bulkOperationRunning = running
        val status = views.filterlistsSubscribeAllStatus
        if (running) {
            refreshLastRunReviewAction(false)
            val progress = info.progress
            val done = progress.getInt(FilterListsSubscribeAllWorker.PROGRESS_DONE, 0)
            val total = progress.getInt(FilterListsSubscribeAllWorker.PROGRESS_TOTAL, 0)
            if (total != monotonicLastTotal) {
                monotonicLastTotal = total
                monotonicLastDone = -1
            }
            if (done < monotonicLastDone) return
            monotonicLastDone = done
            currentWorkingId = progress.getInt(FilterListsSubscribeAllWorker.PROGRESS_CURRENT_ID, -1)
                .takeIf { it >= 0 }
            val name = progress.getString(FilterListsSubscribeAllWorker.PROGRESS_CURRENT_NAME)
            val line = when {
                stopping -> getString(R.string.filterlists_subscribe_all_stopping)
                total <= 0 -> getString(R.string.filterlists_status_preparing)
                else -> getString(
                    R.string.filterlists_progress_count_percent, done, total, floor(done * 100.0 / total).toInt(),
                )
            }
            status.isVisible = true
            status.text = if (name.isNullOrEmpty()) line else {
                getString(R.string.filterlists_progress_with_source, line, name)
            }
        } else {
            setSubscribeAllStopping(false)
            monotonicLastDone = -1
            monotonicLastTotal = -1
            currentWorkingId = null
            val summary = formatSubscribeAllResult(info)
            status.isVisible = summary != null
            if (summary != null) status.text = getString(R.string.filterlists_last_subscription, summary)
            refreshLastRunReviewAction(true)
        }
        views.filterlistsCancelBulkButton.isVisible = running
        views.filterlistsCancelBulkButton.isEnabled = !stopping
        refreshBulkActionsState()
        requestAdapterRefreshThrottled(if (running) 1000 else 0)
    }

    private class DirectorySnapshot(
        val lists: List<ListSummary>,
        val syntaxNames: Map<Int, String>,
        val tags: List<Tag>,
        val languages: List<Language>,
    )

    private fun load() {
        val views = binding ?: return
        directoryLoading = true
        directoryLoadFailed = false
        views.filterlistsProgress.isVisible = true
        refreshBulkActionsState()
        updateFilterListsState()

        val appContext = requireContext().applicationContext
        AppExecutors.getInstance().networkIO().execute {
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val cachedLists = prefs.getString(KEY_LISTS_JSON, null)
            val cachedSyntaxes = prefs.getString(KEY_SYNTAXES_JSON, null)
            val cachedTags = prefs.getString(KEY_TAGS_JSON, null)
            val cachedLanguages = prefs.getString(KEY_LANGUAGES_JSON, null)

            // Only a fully parsed, fresh cache can replace the network fetch.
            if (cachedLists != null && cachedSyntaxes != null) {
                val cached = try {
                    parseDirectory(cachedLists, cachedSyntaxes, cachedTags, cachedLanguages)
                } catch (_: IOException) {
                    null
                }
                if (cached != null) {
                    val fresh = cachedTags != null && cachedLanguages != null &&
                        now - prefs.getLong(KEY_CACHED_AT, 0) < CACHE_TTL_MS &&
                        now - prefs.getLong(KEY_TAGS_CACHED_AT, 0) < CACHE_TTL_MS
                    runOnMainThreadIfAdded(views) { showDirectory(cached, refreshing = !fresh) }
                    if (fresh) return@execute
                }
            }

            try {
                val api = directoryApi(appContext)
                val lists = api.getListsJson()
                val syntaxes = api.getSyntaxesJson()
                val tags = api.getTagsJson()
                val languages = api.getLanguagesJson()
                val snapshot = parseDirectory(lists, syntaxes, tags, languages)
                prefs.edit()
                    .putString(KEY_LISTS_JSON, lists)
                    .putString(KEY_SYNTAXES_JSON, syntaxes)
                    .putLong(KEY_CACHED_AT, now)
                    .putString(KEY_TAGS_JSON, tags)
                    .putString(KEY_LANGUAGES_JSON, languages)
                    .putLong(KEY_TAGS_CACHED_AT, now)
                    .apply()
                runOnMainThreadIfAdded(views) { showDirectory(snapshot, refreshing = false) }
            } catch (_: IOException) {
                runOnMainThreadIfAdded(views) {
                    directoryLoading = false
                    directoryLoadFailed = true
                    refreshProgress()
                    refreshBulkActionsState()
                    updateFilterListsState()
                    showSnackbar(getString(R.string.filterlists_load_failed))
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun parseDirectory(lists: String, syntaxes: String, tags: String?, languages: String?) =
        DirectorySnapshot(
            FilterListsDirectoryApi.parseListsJson(lists),
            FilterListsDirectoryApi.parseSyntaxNamesJson(syntaxes),
            tags?.let { FilterListsDirectoryApi.parseTagsJson(it) }.orEmpty(),
            languages?.let { FilterListsDirectoryApi.parseLanguagesJson(it) }.orEmpty(),
        )

    private fun showDirectory(snapshot: DirectorySnapshot, refreshing: Boolean) {
        val views = binding ?: return
        val labelsChanged = syntaxNames != snapshot.syntaxNames
        syntaxNames = snapshot.syntaxNames
        all = snapshot.lists
        populateTagChips(snapshot.tags)
        populateLanguageSpinner(snapshot.languages)
        directorySnapshotLoaded = true
        directoryLoading = refreshing
        directoryLoadFailed = false
        refreshProgress()
        filter(labelsChanged)
    }

    private fun populateTagChips(tags: List<Tag>) {
        val views = binding ?: return
        val group = views.tagChipGroup
        group.removeAllViews()
        // A removed tag must not leave a filter active with no matching chip.
        if (tags.none { it.id == filters.tagId }) filters.tagId = 0

        fun addChip(id: Int, label: String) {
            val chip = Chip(group.context)
            chip.text = label
            chip.isCheckable = true
            chip.isSaveEnabled = false
            chip.isChecked = filters.tagId == id
            chip.tag = id
            chip.setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    filters.tagId = id
                    filter()
                }
            }
            group.addView(chip)
            if (chip.isChecked) {
                // The directory arrives after the empty row's first layout, including in RTL.
                views.tagScrollView.doOnNextLayout { row ->
                    if (chip.parent !== group || !chip.isChecked) return@doOnNextLayout
                    val left = group.left + chip.left
                    if (left < row.scrollX || left + chip.width > row.scrollX + row.width) {
                        row.scrollTo(left - (row.width - chip.width) / 2, 0)
                    }
                }
            }
        }
        addChip(0, getString(R.string.filterlists_tag_all))
        for (tag in tags) addChip(tag.id, tag.name)
    }

    private fun populateLanguageSpinner(languages: List<Language>) {
        val spinner = binding?.languageSpinner ?: return
        val items = mutableListOf(getString(R.string.filterlists_language_all))
        var selectedPosition = 0
        for (language in languages) {
            items.add(language.name)
            if (language.id == filters.languageId) selectedPosition = items.lastIndex
        }
        if (selectedPosition == 0) filters.languageId = 0

        spinner.onItemSelectedListener = null
        spinner.adapter = ArrayAdapter(spinner.context, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinner.setSelection(selectedPosition, false)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                val languageId = languages.getOrNull(position - 1)?.id ?: 0
                if (filters.languageId != languageId) {
                    filters.languageId = languageId
                    filter()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>) {
                // Adapter replacement can temporarily clear the view selection.
            }
        }
    }

    private fun filter(labelsChanged: Boolean = false) {
        if (binding == null) return
        val query = getCurrentSearchQuery()
        val next = ArrayList<ListSummary>()
        for (summary in all) {
            if (query.isNotEmpty() &&
                !summary.name.orEmpty().lowercase(Locale.ROOT).contains(query) &&
                !summary.description.orEmpty().lowercase(Locale.ROOT).contains(query)
            ) continue
            if (filters.tagId != 0 && summary.tagIds?.contains(filters.tagId) != true) continue
            if (filters.languageId != 0 && summary.languageIds?.contains(filters.languageId) != true) continue
            if (filters.compatibleOnly && !isAdAwayCompatible(summary.syntaxIds)) continue
            if (filters.subscribedOnly && !isSummarySubscribed(summary)) continue
            next.add(summary)
        }

        // Initial empty adapters/DAO delivery are not evidence that restored IDs disappeared.
        if (selectedListIds.isNotEmpty() && directorySnapshotLoaded && viewStateRestored &&
            (!filters.subscribedOnly || subscriptionsLoaded)
        ) {
            selectedListIds.retainAll(next.mapTo(hashSetOf()) { it.id })
        }
        updateFilteredRows(next, labelsChanged)
        refreshBulkActionsState()
        updateFilterListsState()
    }

    private fun getCurrentSearchQuery() = filters.query.lowercase(Locale.ROOT).trim { it <= ' ' }

    private fun updateFilteredRows(next: List<ListSummary>, labelsChanged: Boolean) {
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = filtered.size
            override fun getNewListSize() = next.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                filtered[oldItemPosition].id == next[newItemPosition].id

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val old = filtered[oldItemPosition]
                val new = next[newItemPosition]
                return !labelsChanged && old.name == new.name && old.description == new.description &&
                    old.syntaxIds.contentEquals(new.syntaxIds) && old.tagIds.contentEquals(new.tagIds) &&
                    old.languageIds.contentEquals(new.languageIds)
            }
        })
        filtered.clear()
        filtered.addAll(next)
        adapter?.let { diff.dispatchUpdatesTo(it) }
    }

    private fun setFilterListSelected(summary: ListSummary, selected: Boolean) {
        if (selected) selectedListIds.add(summary.id) else selectedListIds.remove(summary.id)
        refreshBulkActionsState()
        notifyFilterListRowChanged(summary.id)
    }

    private fun notifyFilterListRowsChanged() {
        val rows = adapter ?: return
        if (rows.itemCount > 0) rows.notifyItemRangeChanged(0, rows.itemCount)
    }

    private fun notifyFilterListRowChanged(listId: Int) {
        val position = filtered.indexOfFirst { it.id == listId }
        if (position >= 0) adapter?.notifyItemChanged(position)
    }

    private fun updateFilterListsState() {
        val views = binding ?: return
        val hasActiveFilters = filters.query.trim { it <= ' ' }.isNotEmpty() || filters.tagId != 0 ||
            filters.languageId != 0 || filters.compatibleOnly || filters.subscribedOnly
        val state = FilterListsUiState.resolve(
            directoryLoading, directoryLoadFailed, all.size, filtered.size, hasActiveFilters,
        )
        views.filterlistsStateContainer.isVisible = state != FilterListsUiState.EMPTY_HIDDEN
        views.filterlistsRecyclerView.isVisible = state == FilterListsUiState.EMPTY_HIDDEN
        views.filterlistsStateRetryButton.isVisible = state == FilterListsUiState.LOAD_FAILED

        val (title, message) = when (state) {
            FilterListsUiState.LOADING ->
                R.string.filterlists_state_loading_title to R.string.filterlists_state_loading_message
            FilterListsUiState.LOAD_FAILED ->
                R.string.filterlists_state_load_failed_title to R.string.filterlists_state_load_failed_message
            FilterListsUiState.NO_LISTS ->
                R.string.filterlists_state_no_lists_title to R.string.filterlists_state_no_lists_message
            FilterListsUiState.NO_MATCHES ->
                R.string.filterlists_state_no_matches_title to R.string.filterlists_state_no_matches_message
            else -> return
        }
        views.filterlistsStateTitle.setText(title)
        views.filterlistsStateMessage.setText(message)
    }

    private fun countCompatible(summaries: List<ListSummary>) =
        summaries.count { isAdAwayCompatible(it.syntaxIds) }

    private fun isSummarySubscribed(summary: ListSummary): Boolean = savedSource(summary) != null

    private fun getCachedUrlForId(context: Context, id: Int): String? {
        synchronized(resolvedUrlCache) {
            resolvedUrlCache[id]?.let { return normalizeCachedUrl(it) }
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val url = normalizeCachedUrl(prefs.getString(KEY_URL_PREFIX + id, null)) ?: return null
        synchronized(resolvedUrlCache) { resolvedUrlCache[id] = url }
        return url
    }

    private fun getSourceUrlForFilterListId(id: Int): String? = subscriptions[id]?.url

    private fun cacheResolvedUrl(context: Context, id: Int, url: String) {
        synchronized(resolvedUrlCache) { resolvedUrlCache[id] = url }
        FilterListsSubscribeAllWorker.cacheResolvedUrl(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), id, url,
        )
    }

    private fun directoryApi(context: Context): FilterListsDirectoryApi {
        val app = context as AdAwayApplication
        return FilterListsDirectoryApi(app.getSourceModel().getHttpClientForUi())
    }

    // Editor and review navigation share one owner, even when their lookups use different pools.
    private fun beginRowOpen(): Any {
        binding?.filterlistsProgress?.isVisible = true
        return Any().also { pendingRowOpen = it }
    }

    private fun finishRowOpen(request: Any): Boolean {
        if (request !== pendingRowOpen) return false
        pendingRowOpen = null
        refreshProgress()
        return binding != null
    }

    private fun refreshProgress() {
        binding?.filterlistsProgress?.isVisible = pendingRowOpen != null || tab.additions.isNotEmpty() ||
            (directoryLoading && !directorySnapshotLoaded)
    }

    private fun onPick(summary: ListSummary) {
        if (!isAdAwayCompatible(summary.syntaxIds)) {
            showUnsupportedReviewDialog(summary)
            return
        }
        resolveRowDetails(summary) { label, url ->
            if (url == null) {
                showSnackbar(getString(R.string.filterlists_no_direct_hosts_url))
            } else {
                openSourceEditForFilterList(summary, label, url)
            }
        }
    }

    private fun resolveRowDetails(summary: ListSummary, onResolved: (String?, String?) -> Unit) {
        val views = binding ?: return
        val request = beginRowOpen()
        val appContext = requireContext().applicationContext
        AppExecutors.getInstance().networkIO().execute {
            try {
                val api = directoryApi(appContext)
                val details = api.getListDetails(summary.id)
                val url = details.pickBestDownloadUrl()
                if (url != null) cacheResolvedUrl(appContext, summary.id, url)
                runOnMainThreadIfAdded(views) {
                    if (finishRowOpen(request)) onResolved(details.name, url)
                }
            } catch (_: IOException) {
                runOnMainThreadIfAdded(views) {
                    if (finishRowOpen(request)) {
                        showSnackbar(getString(R.string.filterlists_resolve_url_failed))
                    }
                }
            }
        }
    }

    private fun openExistingSource(summary: ListSummary, url: String) {
        val views = binding ?: return
        val target = savedSource(summary)?.takeIf { it.url == url } ?: return
        val request = beginRowOpen()
        AppExecutors.getInstance().diskIO().execute {
            val existing = hostsSourceDao.getByUrl(url).orElse(null)?.let(::RemovalTarget)
            runOnMainThreadIfAdded(views) {
                if (!finishRowOpen(request)) return@runOnMainThreadIfAdded
                if (existing != target || savedSource(summary) != target) {
                    if (existing != target) subscriptions = subscriptions.without(setOf(target))
                    if (filters.subscribedOnly) filter() else refreshBulkActionsState()
                    notifyFilterListRowChanged(summary.id)
                    showSnackbar(getString(R.string.filterlists_not_subscribed))
                    return@runOnMainThreadIfAdded
                }
                val intent = Intent(requireContext(), SourceEditActivity::class.java)
                intent.putExtra(SourceEditActivity.SOURCE_ID, target.sourceId)
                startActivity(intent)
            }
        }
    }

    private fun openSourceEditForFilterList(summary: ListSummary, label: String?, url: String) {
        val intent = Intent(requireContext(), SourceEditActivity::class.java)
        val initialLabel = label?.takeUnless { it.trim { c -> c <= ' ' }.isEmpty() } ?: summary.name
        intent.putExtra(SourceEditActivity.EXTRA_INITIAL_LABEL, initialLabel)
        intent.putExtra(SourceEditActivity.EXTRA_INITIAL_URL, url)
        intent.putExtra(SourceEditActivity.EXTRA_INITIAL_ALLOW, false)
        intent.putExtra(SourceEditActivity.EXTRA_INITIAL_REDIRECT, false)
        intent.putExtra(SourceEditActivity.EXTRA_FILTER_LIST_ID, summary.id)
        intent.putExtra(SourceEditActivity.EXTRA_FILTER_LIST_NAME, summary.name)
        intent.putExtra(SourceEditActivity.EXTRA_FILTER_LIST_SYNTAX_IDS, summary.syntaxIds)
        intent.putExtra(SourceEditActivity.EXTRA_FILTER_LIST_TAG_IDS, summary.tagIds)
        intent.putExtra(SourceEditActivity.EXTRA_FILTER_LIST_LANGUAGE_IDS, summary.languageIds)
        intent.putExtra(SourceEditActivity.EXTRA_FILTER_LIST_SELECTED_URL, url)
        startActivity(intent)
    }

    private fun setSubscribed(summary: ListSummary, subscribed: Boolean) {
        if (subscribed) {
            updateSubscription(summary, true)
            return
        }
        val views = binding ?: return
        // Restore the switch immediately: dismissal by Back or outside tap is not confirmation.
        notifyFilterListRowChanged(summary.id)
        val addition = tab.additions[summary.id]
        if (addition != null && addition.cancel()) {
            tab.additions.remove(summary.id)
            refreshProgress()
            return
        }
        val target = savedSource(summary) ?: addition?.saved ?: return
        pendingRowOpen?.let(::finishRowOpen)
        val name = summary.name ?: getString(R.string.filter_sources_title)
        removalDialog?.dismiss()
        removalDialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.filterlists_confirm_unsubscribe_title)
            .setMessage(getString(R.string.filterlists_confirm_unsubscribe_message, name))
            .setNegativeButton(R.string.button_cancel, null)
            .setPositiveButton(R.string.filterlists_confirm_unsubscribe_action) { _, _ ->
                if (binding !== views) return@setPositiveButton
                if (target != (savedSource(summary) ?: addition?.saved)) {
                    showSnackbar(getString(R.string.filterlists_selection_changed))
                } else {
                    removeSubscriptions(setOf(target))
                }
            }
            .show()
    }

    private fun updateSubscription(summary: ListSummary, subscribed: Boolean) {
        if (binding == null) return
        if (!subscribed) {
            removeSubscriptions(setOfNotNull(savedSource(summary)))
            return
        }
        val state = tab
        if (summary.id in state.additions) return
        val addition = PendingAddition()
        state.additions[summary.id] = addition
        refreshProgress()
        val appContext = requireContext().applicationContext
        val executors = AppExecutors.getInstance()
        var committed: RemovalTarget? = null
        fun finish(message: Int) {
            executors.mainThread().execute {
                if (state.additions[summary.id] !== addition) return@execute
                state.additions.remove(summary.id)
                // Never overlay a historical insert on a later visit to the directory.
                val visibleCommit = committed.takeIf { state.additionResult.hasActiveObservers() }
                state.additionResult.value = AdditionResult(summary.id, message, visibleCommit)
            }
        }
        executors.networkIO().execute {
            try {
                // Explicit single-list switches accept direct URLs even for limited-support syntax.
                val url = getCachedUrlForId(appContext, summary.id) ?: run {
                    val api = directoryApi(appContext)
                    val details = api.getListDetails(summary.id)
                    details.pickBestDownloadUrl()
                }
                if (addition.cancelled) return@execute
                if (url == null) {
                    finish(R.string.filterlists_no_direct_download_url)
                    return@execute
                }
                val source = HostsSource()
                source.label = summary.name ?: url
                source.url = url
                source.isEnabled = true
                source.isAllowEnabled = false
                source.isRedirectEnabled = false
                FilterListsSourceMetadata.apply(
                    source, summary.id, summary.name, summary.syntaxIds, summary.tagIds, summary.languageIds, url,
                )
                val database = AppDatabase.getInstance(appContext)
                val inserted = database.runInTransaction(Callable {
                    if (addition.cancelled) throw PendingAddition.Cancelled()
                    // A concurrent bulk run may have inserted this ID at a different URL.
                    val matches = RemovalTarget.matching(database, listOf(summary.id to url))
                    if (matches.any { it.url == url || it.fromDirectory && it.listId == summary.id }) {
                        return@Callable false
                    }
                    hostsSourceDao.insert(source)
                    val saved = hostsSourceDao.getByUrl(url).orElse(null)?.let(::RemovalTarget)
                    if (saved == null || !saved.fromDirectory || saved.listId != summary.id) return@Callable false
                    // Roll back the insert if the user reversed the switch while Room was busy.
                    addition.publish(saved)
                    true
                })
                if (!inserted) {
                    finish(R.string.source_edit_duplicate_url)
                    return@execute
                }
                committed = addition.saved
                cacheResolvedUrl(appContext, summary.id, url)
                SourceUpdateService.enqueueUpdateNow(appContext)
                finish(R.string.filterlists_subscribe_done)
            } catch (_: PendingAddition.Cancelled) {
                // The switch already returned to Off. Do not report a failed subscription.
            } catch (failure: Exception) {
                if (failure !is IOException && failure !is RuntimeException) throw failure
                finish(R.string.filterlists_update_subscription_failed)
            }
        }
    }

    private fun confirmSubscribeAll(allDirectory: Boolean) {
        if (binding == null) return
        val scope = if (allDirectory) all else getSelectedSummariesForBulkScope()
        if (!allDirectory && scope.isEmpty()) {
            showSnackbar(getString(R.string.filterlists_no_selected_lists))
            return
        }
        val safeCount = countCompatible(scope)
        if (safeCount == 0) {
            if (!allDirectory && showUnsupportedSelectionReview(scope)) return
            val message = if (allDirectory) {
                R.string.filterlists_no_dns_safe_lists_in_scope
            } else {
                R.string.filterlists_no_dns_safe_selected_lists
            }
            showSnackbar(getString(message))
            return
        }
        val message = if (allDirectory) {
            R.string.filterlists_confirm_subscribe_all_message
        } else {
            R.string.filterlists_confirm_subscribe_filtered_message
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.filterlists_confirm_subscribe_all_title)
            .setMessage(getString(message, safeCount))
            .setNegativeButton(R.string.button_cancel, null)
            .setPositiveButton(R.string.filterlists_confirm_subscribe_all_action) { _, _ ->
                subscribeAll(allDirectory)
            }
            .show()
    }

    private fun subscribeAll(allDirectory: Boolean) {
        val views = binding ?: return
        val selectedIds = if (allDirectory) null else getSelectedIdsForBulkScope()
        if (selectedIds != null && selectedIds.isEmpty()) {
            showSnackbar(getString(R.string.filterlists_no_selected_lists))
            return
        }
        val appContext = requireContext().applicationContext
        val query = if (allDirectory) null else getCurrentSearchQuery()
        val tagId = if (allDirectory) 0 else filters.tagId
        val languageId = if (allDirectory) 0 else filters.languageId
        val safeOnly = !allDirectory && filters.compatibleOnly
        prepareBulk(views) {
            if (selectedIds != null && selectedIds.size > FilterListsSubscribeAllWorker.MAX_INLINE_SCOPE_IDS) {
                FilterListsSubscribeAllWorker.buildPersistedScopeInput(appContext, safeOnly, selectedIds)
            } else {
                FilterListsSubscribeAllWorker.buildScopeInput(query, tagId, languageId, safeOnly, selectedIds)
            }
        }
        val search = views.filterlistsSearchEditText
        search.clearFocus()
        try {
            requireContext().getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(search.windowToken, 0)
        } catch (_: RuntimeException) {
            // An unavailable keyboard must not prevent the confirmed subscription.
        }
    }

    /** Capture only immutable input, never a Fragment or an Activity, while disk I/O is pending. */
    private fun prepareBulk(
        views: FragmentDiscoverFilterlistsBinding,
        retryCount: Int = 0,
        buildInput: () -> Data,
    ) {
        val owner = tab
        if (owner.preparing != null || bulkOperationRunning) return
        val token = Any()
        owner.preparing = token
        showPreparing(views)
        currentWorkingId = null
        notifyFilterListRowsChanged()
        val appContext = requireContext().applicationContext
        val executors = AppExecutors.getInstance()
        executors.diskIO().execute {
            val request = try {
                val inputData = buildInput()
                if (owner.preparing !== token) return@execute
                val work = OneTimeWorkRequest.Builder(FilterListsSubscribeAllWorker::class.java)
                    .setInputData(inputData)
                    .build()
                if (!FilterListsSubscribeAllWorker.prepareForNewRun(appContext, work.id)) {
                    throw IOException("Unable to prepare subscription")
                }
                work
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null
            }
            executors.mainThread().execute deliver@{
                // Cancellation and actual submission have one ordering, even across rotation.
                if (owner.preparing !== token) return@deliver
                owner.preparing = null
                if (request == null) {
                    owner.bulkResult.value = BulkResult(false)
                    return@deliver
                }
                try {
                    val operation = WorkManager.getInstance(appContext).enqueueUniqueWork(
                        FilterListsSubscribeAllWorker.UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request,
                    )
                    Futures.addCallback(operation.result, object : FutureCallback<Operation.State.SUCCESS> {
                        override fun onSuccess(result: Operation.State.SUCCESS) {
                            if (owner.bulkResult.hasActiveObservers()) {
                                owner.bulkResult.value = BulkResult(true, retryCount)
                            }
                        }

                        override fun onFailure(t: Throwable) {
                            owner.bulkResult.value = BulkResult(false)
                        }
                    }, executors.mainThread())
                } catch (_: RuntimeException) {
                    owner.bulkResult.value = BulkResult(false)
                }
            }
        }
    }

    private fun confirmUnsubscribeAll(allDirectory: Boolean) {
        val views = binding ?: return
        if (!allDirectory) {
            val selectedScope = getSelectedSummariesForBulkScope()
            if (selectedScope.isEmpty()) {
                showSnackbar(getString(R.string.filterlists_no_selected_lists))
                return
            }
            if (selectedScope.none(::isSummarySubscribed)) {
                showSnackbar(getString(R.string.filterlists_no_subscribed_selected_lists))
                return
            }
        }
        val confirmed = removalTargets(allDirectory)
        if (confirmed.isEmpty()) {
            showSnackbar(getString(R.string.filterlists_no_subscribed_selected_lists))
            return
        }
        pendingRowOpen?.let(::finishRowOpen)
        val dialog = AlertDialog.Builder(requireContext())
            .setNegativeButton(R.string.button_cancel, null)
        if (allDirectory) {
            dialog.setTitle(R.string.filterlists_confirm_unsubscribe_all_title)
                .setMessage(R.string.filterlists_confirm_unsubscribe_all_message)
        } else {
            dialog.setTitle(R.string.filterlists_confirm_unsubscribe_filtered_title)
                .setMessage(R.string.filterlists_confirm_unsubscribe_filtered_message)
        }
        val action = if (allDirectory) R.string.filterlists_confirm_unsubscribe_all_action
            else R.string.filterlists_confirm_unsubscribe_filtered_action
        removalDialog?.dismiss()
        removalDialog = dialog.setPositiveButton(action) { _, _ ->
            if (binding !== views) return@setPositiveButton
            if (confirmed != removalTargets(allDirectory)) {
                showSnackbar(getString(R.string.filterlists_selection_changed))
            } else {
                removeSubscriptions(confirmed)
            }
        }.show()
    }

    private fun unsubscribeAll(allDirectory: Boolean) {
        removeSubscriptions(removalTargets(allDirectory))
    }

    private fun removalTargets(allDirectory: Boolean): Set<RemovalTarget> {
        if (allDirectory) return subscriptions.byUrl.values.toSet()
        return getSelectedSummariesForBulkScope().mapNotNullTo(linkedSetOf(), ::savedSource)
    }

    private fun savedSource(summary: ListSummary): RemovalTarget? = subscriptions[summary.id]

    private fun removeSubscriptions(targets: Set<RemovalTarget>) {
        if (binding == null || removalRunning) return
        if (targets.isEmpty()) {
            showSnackbar(getString(R.string.filterlists_selection_changed))
            return
        }
        removals.remove(targets)
    }

    private fun showPreparing(views: FragmentDiscoverFilterlistsBinding) {
        views.filterlistsSubscribeAllStatus.isVisible = true
        views.filterlistsSubscribeAllStatus.setText(R.string.filterlists_status_preparing)
        views.filterlistsCancelBulkButton.isVisible = true
        views.filterlistsCancelBulkButton.isEnabled = true
        setSubscribeAllStopping(false)
        bulkOperationRunning = true
        refreshBulkActionsState()
        refreshLastRunReviewAction(false)
    }

    private fun cancelSubscribeAll() {
        val views = binding ?: return
        if (tab.preparing != null) {
            tab.preparing = null
            updateBulkProgress(latestWork)
            return
        }
        val appContext = requireContext().applicationContext
        FilterListsSubscribeAllWorker.requestCancelAsync(appContext)
        WorkManager.getInstance(appContext).cancelUniqueWork(FilterListsSubscribeAllWorker.UNIQUE_WORK_NAME)
        setSubscribeAllStopping(true)
        bulkOperationRunning = true
        refreshBulkActionsState()
        views.filterlistsCancelBulkButton.isEnabled = false
        views.filterlistsSubscribeAllStatus.isVisible = true
        views.filterlistsSubscribeAllStatus.setText(R.string.filterlists_subscribe_all_stopping)
        showSnackbar(getString(R.string.filterlists_subscribe_all_stopping))
    }

    private fun getSelectedSummariesForBulkScope(): List<ListSummary> =
        filtered.filter { it.id in selectedListIds }

    private fun getSelectedIdsForBulkScope(): IntArray {
        val selected = getSelectedSummariesForBulkScope()
        return IntArray(selected.size) { selected[it].id }
    }

    private fun refreshBulkActionsState() {
        val views = binding ?: return
        val selectedCount = if (selectedListIds.isEmpty()) 0 else filtered.count { it.id in selectedListIds }
        val hasSelection = selectedCount > 0
        val allState = FilterListsSubscriptionState.resolve(all, ::getSourceUrlForFilterListId, subscriptions.byUrl.keys)
        val directoryBlocking = directoryLoading && all.isEmpty()
        val busy = directoryBlocking || bulkOperationRunning || removalRunning

        views.filterlistsBulkActionsRow.isVisible =
            all.isNotEmpty() || filtered.isNotEmpty() || bulkOperationRunning || subscriptions.byUrl.isNotEmpty()
        views.filterlistsSelectedActionsRow.isVisible = hasSelection && !bulkOperationRunning
        views.filterlistsAllActionsRow.isVisible = !hasSelection && !bulkOperationRunning
        views.filterlistsClearSelection.isEnabled = !busy
        if (hasSelection) {
            views.filterlistsClearSelection.text = String.format(resources.configuration.locales[0], "%d", selectedCount)
            views.filterlistsClearSelection.contentDescription = resources.getQuantityString(
                R.plurals.filterlists_clear_selection, selectedCount, selectedCount
            )
        }
        views.filterlistsSubscribeVisibleButton.isEnabled = !busy && hasSelection
        views.filterlistsRemoveVisibleButton.isEnabled = !busy && hasSelection
        views.filterlistsSubscribeAllButton.isEnabled = !busy &&
            allState != FilterListsSubscriptionState.ALL && all.any { isAdAwayCompatible(it.syntaxIds) }
        views.filterlistsRemoveAllButton.isEnabled =
            !bulkOperationRunning && !removalRunning && subscriptions.byUrl.isNotEmpty()
    }

    private fun showSnackbar(message: String) {
        val views = binding ?: return
        activeSnackbar = Snackbar.make(views.filterlistsRecyclerView, message, Snackbar.LENGTH_LONG)
            .also { it.show() }
    }

    private fun preferences(): SharedPreferences =
        requireContext().applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun isSubscribeAllStopping() = preferences().getBoolean(KEY_SUBSCRIBE_ALL_STOPPING, false)

    private fun setSubscribeAllStopping(stopping: Boolean) {
        preferences().edit().putBoolean(KEY_SUBSCRIBE_ALL_STOPPING, stopping).apply()
    }

    private fun refreshLastRunReviewAction(allowed: Boolean) {
        val views = binding ?: return
        if (!allowed) {
            views.filterlistsLastRunActions.isVisible = false
            return
        }
        val prefs = preferences()
        val outcomes = prefs.getString(FilterListsSubscribeAllWorker.KEY_LAST_RUN_OUTCOMES, "")
        val hasReview = hasLastRunReview(prefs, outcomes)
        val hasRetry = readLastRunNoUrlIds(prefs).isNotEmpty()
        val hasUnsupported = readLastRunUnsupportedIds(prefs).isNotEmpty()
        views.filterlistsLastRunActions.isVisible = hasReview || hasRetry || hasUnsupported
        views.filterlistsReviewLastRunButton.isVisible = hasReview
        views.filterlistsRetryLastRunButton.isVisible = hasRetry
        views.filterlistsReviewUnsupportedButton.isVisible = hasUnsupported
    }

    private fun hasLastRunReview(prefs: SharedPreferences, outcomes: String?): Boolean =
        prefs.getInt(FilterListsSubscribeAllWorker.KEY_LAST_RUN_REVIEW_COUNT, 0) > 0 && !outcomes.isNullOrEmpty()

    private fun showLastRunReviewDialog() {
        if (binding == null) return
        val prefs = preferences()
        val outcomes = prefs.getString(FilterListsSubscribeAllWorker.KEY_LAST_RUN_OUTCOMES, "").orEmpty()
        if (!hasLastRunReview(prefs, outcomes)) {
            showSnackbar(getString(R.string.filterlists_last_run_review_empty))
            refreshLastRunReviewAction(true)
            return
        }
        val message = formatLastRunReviewMessage(
            outcomes,
            prefs.getInt(FilterListsSubscribeAllWorker.KEY_LAST_RUN_OUTCOME_COUNT, 0),
            prefs.getBoolean(FilterListsSubscribeAllWorker.KEY_LAST_RUN_CANCELLED, false),
        )
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.filterlists_last_run_review_title)
            .setMessage(message)
            .setPositiveButton(R.string.button_close, null)
            .show()
    }

    private fun retryLastRunNoUrlLists() {
        val views = binding ?: return
        val appContext = requireContext().applicationContext
        val prefs = preferences()
        val retryIds = readLastRunNoUrlIds(prefs)
        if (retryIds.isEmpty()) {
            showSnackbar(getString(R.string.filterlists_retry_last_run_empty))
            refreshLastRunReviewAction(true)
            return
        }

        prepareBulk(views, retryIds.size) {
            val scope = if (retryIds.size > FilterListsSubscribeAllWorker.MAX_INLINE_SCOPE_IDS) {
                FilterListsSubscribeAllWorker.buildPersistedScopeInput(appContext, false, retryIds)
            } else {
                FilterListsSubscribeAllWorker.buildScopeInput(null, 0, 0, false, retryIds)
            }
            Data.Builder().putAll(scope)
                .putBoolean(FilterListsSubscribeAllWorker.INPUT_RETRY_NO_URL, true)
                .build()
        }
    }

    private fun reviewLastRunUnsupportedLists() {
        if (binding == null) return
        val unsupportedIds = readLastRunUnsupportedIds(preferences())
        if (unsupportedIds.isEmpty()) {
            showSnackbar(getString(R.string.filterlists_review_unsupported_empty))
            refreshLastRunReviewAction(true)
            return
        }
        val summaries = findSummariesByIds(unsupportedIds)
        if (summaries.isEmpty()) {
            showSnackbar(getString(R.string.filterlists_review_unsupported_not_loaded))
            refreshLastRunReviewAction(true)
            return
        }
        showUnsupportedChoicesDialog(summaries)
    }

    private fun showUnsupportedSelectionReview(summaries: List<ListSummary>): Boolean {
        val unsupported = summaries.filterNot { isAdAwayCompatible(it.syntaxIds) }
        if (unsupported.isEmpty()) return false
        showUnsupportedChoicesDialog(unsupported)
        return true
    }

    private fun showUnsupportedChoicesDialog(summaries: List<ListSummary>) {
        if (summaries.size == 1) {
            showUnsupportedReviewDialog(summaries.single())
            return
        }
        val labels = Array<CharSequence>(summaries.size) { index ->
            val summary = summaries[index]
            summary.name.orEmpty().ifEmpty { "List ${summary.id}" }
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.filterlists_review_unsupported_choices_title)
            .setItems(labels) { _, which -> showUnsupportedReviewDialog(summaries[which]) }
            .setNegativeButton(R.string.button_close, null)
            .show()
    }

    private fun findSummariesByIds(ids: IntArray): List<ListSummary> {
        val byId = all.associateBy { it.id }
        return buildList {
            for (id in ids) byId[id]?.let { add(it) }
        }
    }

    private fun showUnsupportedReviewDialog(summary: ListSummary) {
        resolveRowDetails(summary) { label, url ->
            val urlMessage = if (url == null) {
                getString(R.string.filterlists_review_unsupported_no_url)
            } else {
                getString(R.string.filterlists_review_unsupported_url, url)
            }
            val support = FilterListCompatibility.disclosure(summary.syntaxIds)
            val message = getString(
                R.string.filterlists_review_unsupported_message,
                getString(support.label),
                getString(support.detail),
                urlMessage,
            )
            val builder = AlertDialog.Builder(requireContext())
                .setTitle(R.string.filterlists_review_unsupported_title)
                .setMessage(message)
                .setNegativeButton(R.string.button_close, null)
            if (url != null) {
                builder.setPositiveButton(R.string.filterlists_add_manually) { _, _ ->
                    openSourceEditForFilterList(summary, label, url)
                }
            }
            builder.show()
        }
    }

    private fun formatSubscribeAllResult(info: WorkInfo?): String? {
        if (info == null || !info.state.isFinished) return null

        val output = info.outputData
        val subscribed = output.getInt(FilterListsSubscribeAllWorker.OUTPUT_SUBSCRIBED, 0)
        val already = output.getInt(FilterListsSubscribeAllWorker.OUTPUT_ALREADY, 0)
        val conflicts = output.getInt(FilterListsSubscribeAllWorker.OUTPUT_CONFLICTS, 0)
        val skippedNoUrl = output.getInt(FilterListsSubscribeAllWorker.OUTPUT_SKIPPED_NO_URL, 0)
        val skippedUnsupported = output.getInt(FilterListsSubscribeAllWorker.OUTPUT_SKIPPED_UNSUPPORTED, 0)
        val cancelled = info.state == WorkInfo.State.CANCELLED ||
            output.getBoolean(FilterListsSubscribeAllWorker.OUTPUT_CANCELLED, false)

        if (subscribed == 0 && already == 0 && skippedNoUrl == 0 && skippedUnsupported == 0 && conflicts == 0) {
            return if (cancelled) getString(R.string.filterlists_subscribe_all_cancelled) else null
        }
        val message = if (cancelled) {
            R.string.filterlists_subscribe_all_cancelled_summary
        } else {
            R.string.filterlists_subscribe_all_done_summary
        }
        val summary = getString(message, subscribed, already, skippedNoUrl, skippedUnsupported) +
            if (conflicts > 0) " | " + resources.getQuantityString(R.plurals.filterlists_subscription_conflicts, conflicts, conflicts)
            else ""
        val preview = output.getString(FilterListsSubscribeAllWorker.OUTPUT_REVIEW_PREVIEW)
        val reviewCount = output.getInt(FilterListsSubscribeAllWorker.OUTPUT_REVIEW_COUNT, 0)
        if (reviewCount <= 0 || preview.isNullOrEmpty()) return summary
        return getString(R.string.filterlists_subscribe_all_review_summary, summary, preview)
    }

    private fun formatSyntax(ids: IntArray?): String = ids?.joinToString(", ") { id ->
        syntaxNames[id] ?: getString(R.string.filterlists_syntax_fallback, id)
    }.orEmpty()

    private fun runOnMainThreadIfAdded(views: FragmentDiscoverFilterlistsBinding, action: () -> Unit) {
        AppExecutors.getInstance().mainThread().execute {
            if (isAdded && binding === views) action()
        }
    }

    internal open class RowVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        @JvmField val selectionCheckBox: MaterialCheckBox = itemView.findViewById(R.id.filterlistsItemSelectionCheckBox)
        @JvmField val switchView: MaterialSwitch = itemView.findViewById(R.id.filterlistsItemSwitch)
        @JvmField val name: TextView = itemView.findViewById(R.id.filterlistsItemName)
        @JvmField val syntax: TextView = itemView.findViewById(R.id.filterlistsItemSyntax)
        @JvmField val status: TextView = itemView.findViewById(R.id.filterlistsItemStatus)
        @JvmField val desc: TextView = itemView.findViewById(R.id.filterlistsItemDesc)
    }

    private inner class Adapter : RecyclerView.Adapter<RowVH>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowVH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.filterlists_import_item, parent, false)
            return RowVH(view)
        }

        override fun getItemCount() = filtered.size

        override fun onBindViewHolder(holder: RowVH, position: Int) {
            val summary = filtered[position]
            val target = savedSource(summary)
            val subscribed = target != null
            val compatible = isAdAwayCompatible(summary.syntaxIds)
            val support = FilterListCompatibility.disclosure(summary.syntaxIds)
            val capabilitySummary = getString(support.detail)

            holder.selectionCheckBox.setOnCheckedChangeListener(null)
            holder.selectionCheckBox.isEnabled = !bulkOperationRunning && !removalRunning
            holder.selectionCheckBox.isChecked = summary.id in selectedListIds
            holder.selectionCheckBox.contentDescription =
                getString(R.string.filterlists_source_select_description, summary.name)
            holder.selectionCheckBox.setOnCheckedChangeListener { _, checked ->
                setFilterListSelected(summary, checked)
            }

            holder.switchView.setOnCheckedChangeListener(null)
            holder.switchView.isEnabled = !removalRunning
            var pending = tab.additions[summary.id]
            holder.switchView.isChecked = subscribed || pending != null
            holder.switchView.setOnCheckedChangeListener { _, checked ->
                val current = savedSource(summary)
                if (target == current || (!checked && target == null && pending?.saved == current)) {
                    setSubscribed(summary, checked)
                    pending = tab.additions[summary.id]
                } else {
                    notifyFilterListRowChanged(summary.id)
                    showSnackbar(getString(R.string.filterlists_selection_changed))
                }
            }
            holder.switchView.contentDescription =
                getString(R.string.filterlists_source_toggle_description, summary.name)

            holder.name.text = summary.name
            holder.syntax.text = formatSyntax(summary.syntaxIds)
            val current = currentWorkingId == summary.id
            val rowState = when {
                current -> getString(R.string.filterlists_status_processing)
                subscribed -> getString(R.string.filterlists_subscribe_done)
                else -> getString(support.status)
            }
            holder.status.isVisible = current || subscribed || !compatible
            holder.status.text = rowState
            holder.desc.text = formatDescriptionWithCapabilities(summary.description, capabilitySummary)
            holder.itemView.contentDescription = getString(
                R.string.filterlists_source_row_description, summary.name, "$rowState. $capabilitySummary",
            )
            holder.itemView.setOnClickListener {
                val currentTarget = savedSource(summary)
                if (target != currentTarget) {
                    notifyFilterListRowChanged(summary.id)
                    val message = if (currentTarget == null) R.string.filterlists_not_subscribed
                        else R.string.filterlists_selection_changed
                    showSnackbar(getString(message))
                } else if (target != null) {
                    openExistingSource(summary, target.url)
                } else {
                    onPick(summary)
                }
            }
        }
    }

    companion object {
        private const val PREFS = "filterlists_cache"
        private const val KEY_LISTS_JSON = "listsJson"
        private const val KEY_SYNTAXES_JSON = "syntaxesJson"
        private const val KEY_CACHED_AT = "cachedAt"
        private const val KEY_TAGS_JSON = "tagsJson"
        private const val KEY_LANGUAGES_JSON = "languagesJson"
        private const val KEY_TAGS_CACHED_AT = "tagsCachedAt"
        private const val KEY_URL_PREFIX = "listUrl_"
        private const val KEY_SUBSCRIBE_ALL_STOPPING = "subscribeAllStopping"
        private const val CACHE_TTL_MS = 24L * 60 * 60 * 1000
        private const val MAX_LAST_RUN_DIALOG_ROWS = 80
        private const val STATE_SELECTED_IDS = "discover.selectedIds"
        private const val STATE_TAG_ID = "discover.tagId"
        private const val STATE_LANGUAGE_ID = "discover.languageId"
        private const val STATE_QUERY = "discover.query"
        private const val STATE_COMPATIBLE_ONLY = "discover.compatibleOnly"
        private const val STATE_SUBSCRIBED_ONLY = "discover.subscribedOnly"

        private fun isAdAwayCompatible(syntaxIds: IntArray?) =
            FilterListsSubscriptionState.isCompatible(syntaxIds)

        private fun normalizeCachedUrl(url: String?): String? =
            url?.trim { it <= ' ' }?.takeIf(FilterListCompatibility::isUsableDownloadUrl)

        private fun pickBestWorkInfo(infos: List<WorkInfo>?): WorkInfo? =
            infos?.firstOrNull { it.state == WorkInfo.State.RUNNING }
                ?: infos?.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
                ?: infos?.lastOrNull()

        private fun formatDescriptionWithCapabilities(description: String?, capabilities: String): String {
            val text = description?.trim { it <= ' ' }
            return if (text.isNullOrEmpty()) capabilities else "$text\n$capabilities"
        }

        @JvmStatic
        fun parseRetryableNoUrlIds(outcomes: String): IntArray =
            parseOutcomeIds(outcomes, "SKIPPED_NO_URL")

        @JvmStatic
        fun parseUnsupportedIds(outcomes: String): IntArray =
            parseOutcomeIds(outcomes, "SKIPPED_UNSUPPORTED")

        @JvmStatic
        fun readLastRunNoUrlIds(prefs: SharedPreferences): IntArray {
            val key = FilterListsSubscribeAllWorker.KEY_LAST_RUN_NO_URL_IDS
            if (prefs.contains(key)) return FilterListsSubscribeAllWorker.readStoredIds(prefs, key)
            val outcomes = prefs.getString(FilterListsSubscribeAllWorker.KEY_LAST_RUN_OUTCOMES, "").orEmpty()
            return parseRetryableNoUrlIds(outcomes)
        }

        @JvmStatic
        fun readLastRunUnsupportedIds(prefs: SharedPreferences): IntArray {
            val key = FilterListsSubscribeAllWorker.KEY_LAST_RUN_UNSUPPORTED_IDS
            if (prefs.contains(key)) return FilterListsSubscribeAllWorker.readStoredIds(prefs, key)
            val outcomes = prefs.getString(FilterListsSubscribeAllWorker.KEY_LAST_RUN_OUTCOMES, "").orEmpty()
            return parseUnsupportedIds(outcomes)
        }

        private fun parseOutcomeIds(outcomes: String, expectedOutcome: String): IntArray {
            val ids = linkedSetOf<Int>()
            for (line in outcomes.splitToSequence('\n')) {
                val fields = line.split('\t', limit = 3)
                if (fields.size < 2 || fields[0] != expectedOutcome) continue
                val id = fields[1].toIntOrNull() ?: continue
                if (id > 0) ids.add(id)
            }
            return ids.toIntArray()
        }

        @JvmStatic
        fun formatLastRunReviewMessage(outcomes: String, outcomeCount: Int, cancelled: Boolean): String =
            buildString {
                if (cancelled) append("Cancelled\n\n")
                val ledger = outcomes.trimEnd('\n')
                var shown = 0
                if (ledger.isNotEmpty() || outcomes.isEmpty()) {
                    for (line in ledger.splitToSequence('\n').take(MAX_LAST_RUN_DIALOG_ROWS)) {
                        if (shown > 0) append('\n')
                        append(formatOutcomeLine(line))
                        shown++
                    }
                }
                val hidden = outcomeCount - shown
                if (hidden > 0) append('\n').append('+').append(hidden).append(" more")
            }

        private fun formatOutcomeLine(line: String): String {
            val parts = line.split('\t')
            val id = parts.getOrNull(1).orEmpty()
            val name = parts.getOrNull(2).orEmpty()
            val url = parts.getOrNull(3).orEmpty()
            val label = when {
                name.isNotEmpty() -> name
                id.isNotEmpty() && id != "0" -> "List $id"
                else -> "Unknown list"
            }
            val status = when (val outcome = parts.first()) {
                "SUBSCRIBED" -> "Added"
                "ALREADY" -> "Already"
                "SKIPPED_CONFLICT" -> "Source changed or URL in use"
                "SKIPPED_NO_URL" -> "No URL"
                "SKIPPED_UNSUPPORTED" -> "Unsupported"
                else -> outcome.ifEmpty { "Unknown" }
            }
            return if (url.isEmpty()) "$status - $label" else "$status - $label\n$url"
        }
    }
}
