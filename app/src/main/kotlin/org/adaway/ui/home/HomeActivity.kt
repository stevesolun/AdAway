package org.adaway.ui.home

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.snackbar.Snackbar
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.databinding.ActivityHomeNavBinding
import org.adaway.helper.NotificationHelper
import org.adaway.helper.PreferenceHelper
import org.adaway.helper.ThemeHelper
import org.adaway.model.adblocking.AdBlockMethod.UNDEFINED
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.ui.discover.DiscoverFragment
import org.adaway.ui.hosts.HostsSourcesTabFragment
import org.adaway.ui.more.MoreFragment
import org.adaway.ui.onboarding.InitialSourcesViewModel
import org.adaway.ui.onboarding.OnboardingActivity
import org.adaway.util.AppExecutors
import org.adaway.util.Constants
import timber.log.Timber
import java.util.concurrent.CompletableFuture

/**
 * Navigation shell for [HomeFragment], [DiscoverFragment], [HostsSourcesTabFragment]
 * and [MoreFragment]. Home status, progress and inline controls live in [HomeFragment].
 */
open class HomeActivity : AppCompatActivity() {
    private lateinit var binding: ActivityHomeNavBinding
    private var currentSelectedId = R.id.nav_home
    private var vpnEnableRequested = false
    private lateinit var prepareVpnLauncher: ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_AdAway_NoActionBar_Content)
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        NotificationHelper.clearUpdateNotifications(this)
        Timber.i("HomeActivity: starting nav shell")

        binding = ActivityHomeNavBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val provider = ViewModelProvider(this)
        val homeViewModel = provider[HomeViewModel::class.java]
        vpnEnableRequested = savedInstanceState?.getBoolean(KEY_VPN_ENABLE_REQUESTED) == true
        homeViewModel.setVpnConsentPending(vpnEnableRequested)
        prepareVpnLauncher = registerForActivityResult(StartActivityForResult()) { result ->
            val requested = vpnEnableRequested
            vpnEnableRequested = false
            if (!requested) {
                homeViewModel.setVpnConsentPending(false)
                return@registerForActivityResult
            }
            val vpnMethod = PreferenceHelper.getAdBlockMethod(this) == VPN
            val authorized = try {
                vpnMethod && result.resultCode == RESULT_OK && VpnService.prepare(this) == null
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalStateException) {
                false
            }
            homeViewModel.onVpnConsentResult(authorized)
            if (vpnMethod && !authorized) {
                Snackbar.make(binding.root, R.string.home_vpn_permission_required, Snackbar.LENGTH_LONG).show()
            }
        }

        if (intent.getBooleanExtra(EXTRA_ONBOARDING_COMPLETE, false)) {
            provider[InitialSourcesViewModel::class.java].initialize(
                applicationContext,
                homeViewModel::update,
                homeViewModel::beginInitialSources,
                homeViewModel::endInitialSources,
            )
        }

        if (savedInstanceState != null) {
            currentSelectedId = savedInstanceState.getInt(KEY_SELECTED_TAB, R.id.nav_home)
        }
        setupBottomNavigation()
        if (savedInstanceState == null) {
            val startTab = if (intent.getBooleanExtra(EXTRA_NAV_DISCOVER, false)) {
                R.id.nav_discover
            } else {
                R.id.nav_home
            }
            showTab(startTab)
        } else {
            // FragmentManager restores the fragments automatically; only sync the indicator.
            binding.bottomNavigation.selectedItemId = currentSelectedId
        }
        checkAppUpdateAtStartup(savedInstanceState)
        checkHostsAtStartup(savedInstanceState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when {
            intent.getBooleanExtra(EXTRA_NAV_DISCOVER, false) -> showTab(R.id.nav_discover)
            intent.getBooleanExtra(EXTRA_NAV_HOME, false) -> showTab(R.id.nav_home)
        }
    }

    override fun onResume() {
        super.onResume()
        checkFirstStep()
        val model = ViewModelProvider(this)[HomeViewModel::class.java]
        model.reconcileVpnProtection()
        model.resumeDeferredOperations()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SELECTED_TAB, currentSelectedId)
        outState.putBoolean(KEY_VPN_ENABLE_REQUESTED, vpnEnableRequested)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        val fm = supportFragmentManager
        if (fm.backStackEntryCount > 0) {
            // Pop synchronously before replacing the tab left empty by AdwareFragment.
            fm.popBackStackImmediate()
            showTab(currentSelectedId)
        } else {
            super.onBackPressed()
        }
    }

    private fun setupBottomNavigation() {
        binding.bottomNavigation.setOnItemSelectedListener { item ->
            if (item.itemId != currentSelectedId) showTab(item.itemId)
            true
        }
        binding.bottomNavigation.setOnItemReselectedListener { }
    }

    private fun showTab(menuItemId: Int) {
        if (menuItemId != currentSelectedId) {
            // Queue the pop before replacing the tab, even if the tool's commit is still pending.
            supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        currentSelectedId = menuItemId
        val fragment: Fragment
        val tag: String
        when (menuItemId) {
            R.id.nav_discover -> {
                fragment = DiscoverFragment()
                tag = "discover"
            }
            R.id.nav_sources -> {
                fragment = HostsSourcesTabFragment()
                tag = "sources"
            }
            R.id.nav_more -> {
                fragment = MoreFragment()
                tag = "more"
            }
            else -> {
                fragment = HomeFragment()
                tag = "home"
            }
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.nav_fragment_container, fragment, tag)
            .commit()
        binding.bottomNavigation.selectedItemId = menuItemId
    }

    private fun checkFirstStep() {
        if (PreferenceHelper.getAdBlockMethod(this) == UNDEFINED) {
            val onboardingIntent = Intent(this, OnboardingActivity::class.java)
            onboardingIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(onboardingIntent)
            finish()
        }
    }

    open fun setProtectionEnabled(enabled: Boolean) {
        val model = ViewModelProvider(this)[HomeViewModel::class.java]
        if (!model.canChangeProtection()) return
        if (enabled && PreferenceHelper.getAdBlockMethod(this) == VPN) {
            try {
                val prepare = VpnService.prepare(this)
                if (prepare != null) {
                    vpnEnableRequested = true
                    model.setVpnConsentPending(true)
                    prepareVpnLauncher.launch(prepare)
                    return
                }
            } catch (exception: ActivityNotFoundException) {
                return onVpnLaunchFailed(model, exception)
            } catch (exception: SecurityException) {
                return onVpnLaunchFailed(model, exception)
            } catch (exception: IllegalStateException) {
                return onVpnLaunchFailed(model, exception)
            }
        }
        model.setProtectionEnabled(enabled)
    }

    private fun onVpnLaunchFailed(model: HomeViewModel, exception: RuntimeException) {
        vpnEnableRequested = false
        model.onVpnConsentResult(false)
        Timber.w(exception, "VPN authorization could not be opened.")
        Snackbar.make(binding.root, R.string.error_enable_vpn_failed_message, Snackbar.LENGTH_LONG).show()
    }

    private fun checkAppUpdateAtStartup(savedInstanceState: Bundle?) {
        if (savedInstanceState != null) return
        if (!PreferenceHelper.getUpdateCheckAppStartup(this)) return
        ViewModelProvider(this)[HomeViewModel::class.java].checkForAppUpdate()
    }

    private fun checkHostsAtStartup(savedInstanceState: Bundle?) {
        val intent = intent
        if (savedInstanceState != null || intent.action != Intent.ACTION_MAIN ||
            !intent.hasCategory(Intent.CATEGORY_LAUNCHER) ||
            intent.getBooleanExtra(EXTRA_ONBOARDING_COMPLETE, false) ||
            intent.getBooleanExtra(EXTRA_NAV_DISCOVER, false) ||
            PreferenceHelper.getAdBlockMethod(this) == UNDEFINED ||
            !PreferenceHelper.getUpdateCheck(this) ||
            hostsStartupCheck != null
        ) return

        val app = application as AdAwayApplication
        // A busy launcher attempt still consumes the one check for this process.
        hostsStartupCheck = CompletableFuture.completedFuture(null)
        if (app.getSourceOperations().isBusy()) return
        hostsStartupCheck = CompletableFuture.runAsync({
            val prefs = app.getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
            val previous = prefs.getInt(STARTUP_SOURCE_CURSOR, 0)
            val next = app.getSourceModel().checkStartupBatch(previous) { mayProbeHosts(app) }
            if (next != previous) prefs.edit().putInt(STARTUP_SOURCE_CURSOR, next).apply()
        }, AppExecutors.getInstance().checkIO()).exceptionally { error ->
            Timber.i(error, "Skipped startup source check.")
            null
        }
    }

    /**
     * Navigate from a fragment to R.id.nav_home, R.id.nav_discover, R.id.nav_sources or R.id.nav_more.
     */
    open fun navigateTo(navItemId: Int) {
        showTab(navItemId)
    }

    companion object {
        const val EXTRA_ONBOARDING_COMPLETE = "onboarding_complete"

        /** When true on the launch intent, open the Discover tab. */
        const val EXTRA_NAV_DISCOVER = "nav_discover"
        const val EXTRA_NAV_HOME = "nav_home"
        private const val KEY_SELECTED_TAB = "selected_tab"
        private const val KEY_VPN_ENABLE_REQUESTED = "vpn_enable_requested"
        private const val STARTUP_SOURCE_CURSOR = "hostsStartupLastCheckedId"
        private var hostsStartupCheck: CompletableFuture<Void>? = null

        @JvmStatic
        private fun mayProbeHosts(app: AdAwayApplication): Boolean {
            if (app.getSourceOperations().isBusy() || !PreferenceHelper.getUpdateCheck(app)) return false
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
            val network = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (!PreferenceHelper.getUpdateOnlyOnWifi(app) || !cm.isActiveNetworkMetered)
        }
    }
}
