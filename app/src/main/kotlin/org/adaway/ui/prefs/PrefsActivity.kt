package org.adaway.ui.prefs

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.snackbar.Snackbar
import org.adaway.R
import org.adaway.helper.ThemeHelper
import org.adaway.util.Constants.PREFS_NAME

/**
 * The preferences activity.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PrefsActivity : AppCompatActivity(), PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {
    override fun onCreate(savedInstanceState: Bundle?) {
        repairRestoredWidgetValues()
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, createInitialFragment())
                .commit()
        }
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    // AndroidX reads these values directly, including while super.onCreate restores
    // a nested fragment. Let the widgets use their XML defaults for mismatched types.
    private fun repairRestoredWidgetValues() {
        val store = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val values = store.all
        val invalid = mutableListOf<String>()
        for (resource in toggleKeys) {
            val key = getString(resource)
            if (values.containsKey(key) && values[key] !is Boolean) invalid.add(key)
        }
        for (resource in textKeys) {
            val key = getString(resource)
            if (values.containsKey(key) && values[key] !is String) invalid.add(key)
        }
        if (invalid.isNotEmpty()) {
            val editor = store.edit()
            invalid.forEach(editor::remove)
            editor.apply()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStack()
        } else {
            super.onSupportNavigateUp()
        }
        return true
    }

    private fun createInitialFragment(): Fragment {
        if (intent.getStringExtra(EXTRA_INITIAL_FRAGMENT) == INITIAL_FRAGMENT_BACKUP_RESTORE) {
            return PrefsBackupRestoreFragment()
        }
        return PrefsMainFragment()
    }

    override fun onPreferenceStartFragment(caller: PreferenceFragmentCompat, pref: Preference): Boolean {
        val fragmentClassName = pref.fragment ?: return false
        val fragment = supportFragmentManager.fragmentFactory.instantiate(classLoader, fragmentClassName)
        fragment.arguments = pref.extras
        // Retain the caller for nested preference screens.
        @Suppress("DEPRECATION")
        fragment.setTargetFragment(caller, 0)
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.animator.adaway_fragment_open_enter,
                R.animator.adaway_fragment_open_exit,
                R.animator.adaway_fragment_close_enter,
                R.animator.adaway_fragment_close_exit,
            )
            .replace(android.R.id.content, fragment)
            .addToBackStack(null)
            .commit()
        return true
    }

    companion object {
        private val toggleKeys = intArrayOf(
            R.string.pref_force_english_key, R.string.pref_enable_ipv6_key,
            R.string.pref_enable_telemetry_key, R.string.pref_enable_debug_key,
            R.string.pref_update_check_app_startup_key, R.string.pref_update_check_app_daily_key,
            R.string.pref_update_include_beta_releases_key, R.string.pref_update_check_key,
            R.string.pref_update_check_hosts_daily_key, R.string.pref_automatic_update_daily_key,
            R.string.pref_update_only_on_wifi_key, R.string.pref_vpn_service_on_boot_key,
            R.string.pref_vpn_watchdog_enabled_key, R.string.pref_vpn_allow_app_bypass_key,
            R.string.pref_never_reboot_key, R.string.pref_webserver_enabled_key, R.string.pref_webserver_icon_key,
        )
        private val textKeys = intArrayOf(
            R.string.pref_dark_theme_mode_key, R.string.pref_vpn_excluded_system_apps_key,
            R.string.pref_redirection_ipv4_key, R.string.pref_redirection_ipv6_key,
        )
        internal const val EXTRA_INITIAL_FRAGMENT = "org.adaway.extra.INITIAL_PREFS_FRAGMENT"
        internal const val INITIAL_FRAGMENT_BACKUP_RESTORE = "backup_restore"
        internal const val PREFERENCE_NOT_FOUND = "preference not found"

        @JvmStatic
        fun createBackupRestoreIntent(context: Context): Intent =
            Intent(context, PrefsActivity::class.java)
                .putExtra(EXTRA_INITIAL_FRAGMENT, INITIAL_FRAGMENT_BACKUP_RESTORE)

        @JvmStatic
        @JvmName("setAppBarTitle")
        internal fun setAppBarTitle(fragment: PreferenceFragmentCompat, @StringRes title: Int) {
            (fragment.activity as? PrefsActivity)?.supportActionBar?.setTitle(title)
        }
    }
}

/** System activities may be absent or restricted on managed devices. */
internal inline fun PreferenceFragmentCompat.launchExternal(@StringRes unavailable: Int, launch: () -> Unit) {
    try {
        launch()
        return
    } catch (_: ActivityNotFoundException) {
        // No activity registered for the system intent.
    } catch (_: SecurityException) {
        // Device policy or caller permissions prevent this action.
    }
    view?.let { Snackbar.make(it, unavailable, Snackbar.LENGTH_LONG).show() }
}
