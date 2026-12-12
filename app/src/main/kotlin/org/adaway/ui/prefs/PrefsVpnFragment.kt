package org.adaway.ui.prefs

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import org.adaway.R
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.ui.prefs.exclusion.PrefsVpnExcludedAppsActivity
import org.adaway.util.Constants.PREFS_NAME
import org.adaway.vpn.VpnServiceControls

/**
 * Preferences for the VPN ad blocker.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PrefsVpnFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {
    private var vpnPreferences: SharedPreferences? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = PREFS_NAME
        addPreferencesFromResource(R.xml.preferences_vpn)
        val startActivityLauncher = registerForActivityResult(StartActivityForResult()) {
            context?.let { restartRunningVpn(it) }
        }
        findPreference<Preference>(getString(R.string.pref_vpn_excluded_user_apps_key))
            ?.setOnPreferenceClickListener {
                startActivityLauncher.launch(Intent(requireContext(), PrefsVpnExcludedAppsActivity::class.java))
                true
            }
        vpnPreferences = preferenceManager.sharedPreferences
        vpnPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onDestroy() {
        vpnPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        vpnPreferences = null
        super.onDestroy()
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        val context = context ?: return
        if (key == context.getString(R.string.pref_vpn_watchdog_enabled_key) ||
            key == context.getString(R.string.pref_vpn_allow_app_bypass_key) ||
            key == context.getString(R.string.pref_vpn_excluded_system_apps_key)
        ) {
            // SharedPreferences has already published the new value before this callback.
            restartRunningVpn(context)
        }
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        PrefsActivity.setAppBarTitle(this, R.string.pref_vpn_title)
    }

    companion object {
        @JvmStatic
        @JvmName("restartRunningVpn")
        internal fun restartRunningVpn(context: Context) {
            // A requested service can be replacing its tunnel when the preference changes.
            if (PreferenceHelper.getAdBlockMethod(context) == VPN && VpnServiceControls.isEnabled(context)) {
                VpnServiceControls.restart(context)
            }
        }
    }
}
