package org.adaway.ui.discover

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.snackbar.Snackbar
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.databinding.FragmentDiscoverBinding
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.model.source.FilterListCatalog
import org.adaway.model.source.SourceUpdateService
import org.adaway.ui.home.HomeActivity
import org.adaway.ui.hosts.FilterProfileState
import org.adaway.ui.hosts.FilterSetStore
import org.adaway.util.AppExecutors
import kotlin.math.roundToInt

/** Discover combines quick-start presets and the FilterLists.com browser in one scrolling tab. */
open class DiscoverFragment : Fragment() {
    private var binding: FragmentDiscoverBinding? = null
    private var profileStatusGeneration = 0
    private val browserLifecycle = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(
            fm: FragmentManager,
            f: Fragment,
            v: View,
            savedInstanceState: Bundle?,
        ) {
            if (f is DiscoverFilterListsFragment) attachHeader(v)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val views = FragmentDiscoverBinding.inflate(inflater, container, false)
        binding = views
        return views.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val views = checkNotNull(binding)
        childFragmentManager.registerFragmentLifecycleCallbacks(browserLifecycle, false)
        if (savedInstanceState == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.discoverBrowserContainer, DiscoverFilterListsFragment())
                .commit()
        }
        childFragmentManager.findFragmentById(R.id.discoverBrowserContainer)?.view?.let(::attachHeader)

        views.chipDiscoverSafe.setOnClickListener { applyPreset(FilterSetStore.PROFILE_SAFE) }
        views.chipDiscoverBalanced.setOnClickListener { applyPreset(FilterSetStore.PROFILE_BALANCED) }
        views.chipDiscoverAggressive.setOnClickListener { applyPreset(FilterSetStore.PROFILE_AGGRESSIVE) }

        AppDatabase.getInstance(requireContext()).hostsSourceDao().loadAll()
            .observe(viewLifecycleOwner) { updateProfileStatus() }
    }

    override fun onResume() {
        super.onResume()
        updateProfileStatus()
    }

    override fun onDestroyView() {
        childFragmentManager.unregisterFragmentLifecycleCallbacks(browserLifecycle)
        super.onDestroyView()
        binding = null
    }

    private fun attachHeader(browser: View) {
        val header = binding?.discoverHeader ?: return
        val slot = browser.findViewById<ViewGroup>(R.id.filterlistsHeaderContainer)
        if (header.parent === slot) return

        // Presets and filters scroll together so neither can crowd out the list.
        (header.parent as? ViewGroup)?.removeView(header)
        slot.addView(header, 0)
        browser.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                view: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
            ) {
                val appBar = view.findViewById<AppBarLayout>(R.id.filterlistsAppBar)
                if (view.height == 0 || appBar.height == 0) return
                view.removeOnLayoutChangeListener(this)
                val listSpace = (120 * view.resources.displayMetrics.density).roundToInt()
                if (view.height < appBar.height + listSpace) appBar.setExpanded(false, false)
            }
        })
    }

    private fun applyPreset(preset: String) {
        val views = binding ?: return
        val appContext = requireContext().applicationContext
        val executors = AppExecutors.getInstance()
        executors.diskIO().execute {
            val entries = when (preset) {
                FilterSetStore.PROFILE_SAFE -> FilterListCatalog.getDefaults()
                FilterSetStore.PROFILE_BALANCED -> FilterListCatalog.getBalancedPreset()
                FilterSetStore.PROFILE_AGGRESSIVE -> FilterListCatalog.getAggressivePreset()
                else -> return@execute
            }
            val database = AppDatabase.getInstance(appContext)
            val sourceDao = database.hostsSourceDao()
            val profileUrls = hashSetOf<String>()
            var added = 0
            var existingNeedingUpdate = 0
            var reenabled = false
            var problem: String? = null
            database.runInTransaction {
                val retired = sourceDao.getByUrl(FilterListCatalog.RETIRED_COINBLOCKER).orElse(null)
                if (retired != null && retired.isEnabled) {
                    if (retired.lastDownloadError != null) {
                        problem = appContext.getString(R.string.filter_preset_unavailable)
                        return@runInTransaction
                    }
                    if (retired.url in FilterSetStore.getSetUrls(appContext, preset)) {
                        profileUrls.add(retired.url)
                    }
                }

                // Check every URL before changing any selections. A saved allowlist or
                // redirect at the same URL is not interchangeable with a block list.
                val selections = entries.associateWith { entry ->
                    val source = FilterListCatalog.presetSource(appContext, entry) {
                        sourceDao.getByUrl(it).orElse(null)
                    }
                    if (source != null && !entry.accepts(source)) {
                        problem = appContext.getString(R.string.filter_preset_conflict, source.label)
                        return@runInTransaction
                    }
                    source
                }
                for ((entry, source) in selections) {
                    if (source == null) {
                        sourceDao.insert(entry.toHostsSource().apply { isEnabled = true })
                        profileUrls.add(entry.url)
                        added++
                        continue
                    }
                    profileUrls.add(source.url)
                    val disabled = !source.isEnabled
                    if (disabled) {
                        sourceDao.applySourceSelection(source.id, true)
                        reenabled = true
                    }
                    if (disabled || source.localModificationDate == null ||
                        source.hasNewerOnlineCopy() || source.size <= 0 ||
                        source.lastDownloadError != null
                    ) {
                        existingNeedingUpdate++
                    }
                }
            }
            problem?.let { message ->
                executors.mainThread().execute {
                    if (binding === views && isAdded) {
                        Snackbar.make(views.root, message, Snackbar.LENGTH_LONG)
                            .setAction(R.string.nav_sources) { (activity as? HomeActivity)?.navigateTo(R.id.nav_sources) }
                            .show()
                    }
                }
                return@execute
            }
            if (reenabled) (appContext as AdAwayApplication).invalidateVpnRulesCache()
            FilterSetStore.savePresetProfile(appContext, preset, profileUrls)
            if (added > 0 || existingNeedingUpdate > 0) {
                SourceUpdateService.enqueueUpdateNow(appContext)
            }
            executors.mainThread().execute ui@{
                if (binding !== views || !isAdded) return@ui
                updateProfileStatus()
                val message = when {
                    added > 0 -> resources.getQuantityString(
                        R.plurals.filter_preset_added_updating, added, added,
                    )
                    existingNeedingUpdate > 0 -> resources.getQuantityString(
                        R.plurals.filter_preset_existing_updating, existingNeedingUpdate, existingNeedingUpdate,
                    )
                    else -> getString(R.string.filter_preset_already_subscribed)
                }
                Snackbar.make(views.root, message, Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateProfileStatus() {
        val appContext = context?.applicationContext ?: return
        val views = binding ?: return
        val generation = ++profileStatusGeneration
        val executors = AppExecutors.getInstance()
        executors.diskIO().execute {
            val enabledUrls = getEnabledSourceUrls(appContext)
            val activeProfile = FilterSetStore.reconcileActiveProfile(appContext, enabledUrls)
            val profileUrls = FilterSetStore.getSetUrls(appContext, activeProfile)
            val state = FilterProfileState.resolve(profileUrls, enabledUrls)
            executors.mainThread().execute ui@{
                if (binding !== views || generation != profileStatusGeneration) return@ui
                views.discoverProfileStatus.text = formatProfileStatus(activeProfile, state)
            }
        }
    }

    private fun getEnabledSourceUrls(appContext: Context): Set<String> = buildSet {
        for (source in AppDatabase.getInstance(appContext).hostsSourceDao().getAll()) {
            if (source.id != HostsSource.USER_SOURCE_ID && source.isEnabled) {
                add(source.url)
            }
        }
    }

    private fun formatProfileStatus(profile: String, state: FilterProfileState): String {
        if (profile == FilterSetStore.PROFILE_CUSTOM || state == FilterProfileState.NONE) {
            return getString(R.string.filter_profile_status_custom)
        }
        val label = when (profile) {
            FilterSetStore.PROFILE_SAFE -> getString(R.string.filter_preset_safe)
            FilterSetStore.PROFILE_BALANCED -> getString(R.string.filter_preset_balanced)
            FilterSetStore.PROFILE_AGGRESSIVE -> getString(R.string.filter_preset_aggressive)
            else -> profile
        }
        val status = when (state) {
            FilterProfileState.EXACT -> R.string.filter_profile_status_exact
            FilterProfileState.EXTENDED -> R.string.filter_profile_status_extended
            else -> R.string.filter_profile_status_partial
        }
        return getString(status, label)
    }
}
