package org.adaway.ui.lists

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.SearchView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.adaway.R
import org.adaway.databinding.ListsFragmentBinding
import org.adaway.helper.ThemeHelper
import org.adaway.ui.adblocking.ApplyConfigurationSnackbar

/**
 * Displays blocked, allowed and redirected hosts.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class ListsActivity : AppCompatActivity() {
    private lateinit var binding: ListsFragmentBinding
    private lateinit var listsViewModel: ListsViewModel
    private lateinit var pagerAdapter: ListsFragmentPagerAdapter
    private var searchItem: MenuItem? = null
    private var failureDialog: AlertDialog? = null

    private val onBackPressedCallback: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            listsViewModel.clearSearch()
            isEnabled = false
        }
    }

    private val pageCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            binding.navigation.menu.getItem(position).isChecked = true
            pagerAdapter.ensureActionModeCanceled()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        binding = ListsFragmentBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        listsViewModel = ViewModelProvider(this)[ListsViewModel::class.java]
        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)

        val viewPager = binding.listsViewPager
        pagerAdapter = ListsFragmentPagerAdapter(this)
        viewPager.adapter = pagerAdapter
        viewPager.registerOnPageChangeCallback(pageCallback)
        binding.navigation.setOnItemSelectedListener { item ->
            viewPager.currentItem = when (item.itemId) {
                R.id.lists_navigation_blocked -> BLOCKED_HOSTS_TAB
                R.id.lists_navigation_allowed -> ALLOWED_HOSTS_TAB
                R.id.lists_navigation_redirected -> REDIRECTED_HOSTS_TAB
                else -> return@setOnItemSelectedListener false
            }
            true
        }
        observeWrites()

        if (savedInstanceState == null) {
            viewPager.currentItem = intent.getIntExtra(TAB, BLOCKED_HOSTS_TAB)
            handleQuery(intent)
        } else {
            // ViewPager2 and the retained model own the current tab and query, not the launch intent.
            onBackPressedCallback.isEnabled =
                savedInstanceState.getBoolean(CLEAR_SEARCH_ON_BACK) && listsViewModel.isSearching()
        }
    }

    private fun observeWrites() {
        val applySnackbar = object : ApplyConfigurationSnackbar(binding.coordinator, false, false) {
            override fun apply() {
                listsViewModel.beginApply()
                super.apply()
            }

            override fun endLoading(outcome: ApplyOutcome) {
                super.endLoading(outcome)
                if (outcome == ApplyOutcome.BUSY || outcome == ApplyOutcome.FAILED) {
                    listsViewModel.applyFailed()
                }
            }
        }
        listsViewModel.getModelChanged().observe(this) { pending ->
            if (pending && !isFinishing) applySnackbar.notifyUpdateAvailable()
        }
        listsViewModel.writeFailure.observe(this) { failure ->
            failureDialog?.dismiss()
            failureDialog = null
            if (failure == null || isFinishing) return@observe
            failureDialog = MaterialAlertDialogBuilder(this)
                .setMessage(R.string.rule_write_failed)
                .setPositiveButton(R.string.lists_state_retry) { _, _ ->
                    listsViewModel.resolveFailure(failure, retry = true)
                }
                .setNegativeButton(R.string.button_cancel) { _, _ ->
                    listsViewModel.resolveFailure(failure, retry = false)
                }
                .setOnCancelListener { listsViewModel.resolveFailure(failure, retry = false) }
                .show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(CLEAR_SEARCH_ON_BACK, onBackPressedCallback.isEnabled)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleQuery(intent)
    }

    private fun handleQuery(intent: Intent) {
        if (intent.action != Intent.ACTION_SEARCH) return
        val query = intent.getStringExtra(SearchManager.QUERY) ?: return
        listsViewModel.search(query)
        onBackPressedCallback.isEnabled = true
        // The tab now displays the query. An expanded toolbar would consume Back first.
        val item = searchItem ?: return
        if (item.isActionViewExpanded) {
            (item.actionView as? SearchView)?.apply {
                clearFocus()
                setQuery("", false)
            }
            item.collapseActionView()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.list_menu, menu)
        val searchManager = getSystemService(SEARCH_SERVICE) as? SearchManager ?: return true
        searchItem = menu.findItem(R.id.menu_search)
        (searchItem?.actionView as? SearchView)?.apply {
            setSearchableInfo(searchManager.getSearchableInfo(componentName))
            setIconifiedByDefault(false)
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.lists_add -> pagerAdapter.addItem(binding.listsViewPager.currentItem)
            R.id.menu_toggle_source -> listsViewModel.toggleSources()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun onDestroy() {
        failureDialog?.dismiss()
        failureDialog = null
        binding.listsViewPager.unregisterOnPageChangeCallback(pageCallback)
        binding.navigation.setOnItemSelectedListener(null)
        searchItem = null
        super.onDestroy()
    }

    companion object {
        const val TAB = "org.adaway.lists.tab"
        const val BLOCKED_HOSTS_TAB = 0
        const val ALLOWED_HOSTS_TAB = 1
        const val REDIRECTED_HOSTS_TAB = 2
        private const val CLEAR_SEARCH_ON_BACK = "org.adaway.lists.clearSearchOnBack"
    }
}
