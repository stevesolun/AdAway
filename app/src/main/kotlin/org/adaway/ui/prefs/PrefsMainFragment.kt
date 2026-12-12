package org.adaway.ui.prefs

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceFragmentCompat.OnPreferenceStartFragmentCallback
import androidx.preference.TwoStatePreference
import org.adaway.R
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.ui.about.AboutActivity
import org.adaway.ui.log.LogActivity
import org.adaway.ui.onboarding.OnboardingActivity
import org.adaway.util.Constants.PREFS_NAME
import org.adaway.util.log.SentryLog

/**
 * The main preferences screen.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PrefsMainFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {
    private var vpnPreferences: SharedPreferences? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = PREFS_NAME
        addPreferencesFromResource(R.xml.preferences_main)
        bindThemePrefAction()
        bindAdBlockMethod(R.string.pref_root_ad_block_method_key, ROOT)
        bindAdBlockMethod(R.string.pref_vpn_ad_block_method_key, VPN)
        bindTelemetryPrefAction()
        bindToolsAndSupportActions()
        bindLanguagePref()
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
        if (key == context.getString(R.string.pref_enable_ipv6_key)) {
            PrefsVpnFragment.restartRunningVpn(context)
        }
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        PrefsActivity.setAppBarTitle(this, R.string.pref_main_title)
    }

    override fun onResume() {
        super.onResume()
        PrefsActivity.setAppBarTitle(this, R.string.pref_main_title)
    }

    private fun bindThemePrefAction() {
        findPreference<Preference>(getString(R.string.pref_dark_theme_mode_key))
            ?.setOnPreferenceChangeListener { _, newValue ->
                if (newValue !is String) return@setOnPreferenceChangeListener false
                requireActivity().recreate()
                true
            }
    }

    private fun bindAdBlockMethod(@StringRes key: Int, method: AdBlockMethod) {
        val row = findPreference<Preference>(getString(key)) ?: return
        row.isEnabled = true
        row.setSummary(
            if (PreferenceHelper.getAdBlockMethod(requireContext()) == method) {
                R.string.pref_ad_block_method_active
            } else {
                R.string.pref_ad_block_method_switch
            },
        )
        // Recheck on tap: only onboarding can switch the active method.
        row.setOnPreferenceClickListener { preference ->
            if (PreferenceHelper.getAdBlockMethod(requireContext()) == method) {
                openConfiguration(preference)
            } else {
                launchOnboarding()
            }
            true
        }
    }

    private fun openConfiguration(preference: Preference) {
        val activity = requireActivity()
        if (activity is OnPreferenceStartFragmentCallback) {
            activity.onPreferenceStartFragment(this, preference)
        } else {
            Toast.makeText(requireContext(), R.string.pref_ad_block_method_already_active, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchOnboarding() {
        val intent = Intent(requireContext(), OnboardingActivity::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        startActivity(intent)
    }

    private fun bindTelemetryPrefAction() {
        val enableTelemetryPref = findPreference<Preference>(getString(R.string.pref_enable_telemetry_key))
        val application = requireActivity().application
        if (!SentryLog.isSupported(application)) {
            PreferenceHelper.setTelemetryEnabled(requireContext(), false)
            (enableTelemetryPref as? TwoStatePreference)?.isChecked = false
            enableTelemetryPref?.isEnabled = false
            enableTelemetryPref?.setSummary(R.string.pref_enable_telemetry_disabled_summary)
            return
        }
        enableTelemetryPref?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue !is Boolean) return@setOnPreferenceChangeListener false
            SentryLog.setEnabled(application, newValue)
            true
        }
    }

    private fun bindLanguagePref() {
        findPreference<Preference>(getString(R.string.pref_force_english_key))
            ?.setOnPreferenceChangeListener { _, newValue ->
                if (newValue !is Boolean) return@setOnPreferenceChangeListener false
                val locales = if (newValue) {
                    LocaleListCompat.forLanguageTags("en")
                } else {
                    LocaleListCompat.getEmptyLocaleList()
                }
                AppCompatDelegate.setApplicationLocales(locales)
                true
            }
    }

    private fun bindToolsAndSupportActions() {
        findPreference<Preference>("pref_dns_log")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), LogActivity::class.java))
            true
        }
        findPreference<Preference>("pref_help")?.setOnPreferenceClickListener {
            openSupportLink("https://github.com/AdAway/AdAway/wiki")
            true
        }
        findPreference<Preference>("pref_donate")?.setOnPreferenceClickListener {
            openSupportLink("https://paypal.me/BruceBUJON")
            true
        }
        findPreference<Preference>("pref_about")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), AboutActivity::class.java))
            true
        }
    }

    private fun openSupportLink(url: String) {
        launchExternal(R.string.update_support_link_unavailable) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }
}
