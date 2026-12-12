package org.adaway.ui.prefs

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Context
import android.content.Intent
import android.content.Intent.FLAG_ACTIVITY_NEW_TASK
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.TIRAMISU
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import androidx.annotation.StringRes
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.helper.PreferenceHelper
import org.adaway.model.source.SourceUpdateService
import org.adaway.model.update.ApkUpdateService
import org.adaway.model.update.UpdateStore.ADAWAY
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.util.Constants.PREFS_NAME

/**
 * Preferences for application and hosts updates.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PrefsUpdateFragment : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = PREFS_NAME
        addPreferencesFromResource(R.xml.preferences_update)
        bindNotificationPreferencesAction()
        bindAppUpdatePrefAction()
        bindAppChannelPrefAction()
        bindHostsUpdatePrefAction()
        updateNotificationPreferencesState()
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        PrefsActivity.setAppBarTitle(this, R.string.pref_update_title)
    }

    override fun onResume() {
        super.onResume()
        updateNotificationPreferencesState()
    }

    private fun bindNotificationPreferencesAction() {
        val context = requireContext()
        findPreference<Preference>(getString(R.string.pref_update_open_notification_preferences_key))
            ?.setOnPreferenceClickListener {
                val settingsIntent = Intent(ACTION_APP_NOTIFICATION_SETTINGS)
                    .addFlags(FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(EXTRA_APP_PACKAGE, context.packageName)
                launchExternal(R.string.pref_notification_settings_unavailable) {
                    context.startActivity(settingsIntent)
                }
                true
            }
    }

    private fun bindUpdateSwitch(@StringRes key: Int, onChange: (Boolean) -> Unit) {
        findPreference<Preference>(getString(key))?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue !is Boolean) return@setOnPreferenceChangeListener false
            onChange(newValue)
            true
        }
    }

    private fun bindAppUpdatePrefAction() {
        val context = requireContext()
        bindUpdateSwitch(R.string.pref_update_check_app_daily_key) { enabled ->
            if (enabled) ApkUpdateService.enable(context) else ApkUpdateService.disable(context)
        }
    }

    private fun bindAppChannelPrefAction() {
        val application = requireContext().applicationContext as AdAwayApplication
        val store = application.getUpdateModel().getStore()
        findPreference<Preference>(getString(R.string.pref_update_include_beta_releases_key))
            ?.isEnabled = store == ADAWAY
    }

    private fun bindHostsUpdatePrefAction() {
        val context = requireContext()
        bindUpdateSwitch(R.string.pref_update_check_hosts_daily_key) { enabled ->
            if (enabled) {
                SourceUpdateService.enable(context, PreferenceHelper.getUpdateOnlyOnWifi(context))
            } else {
                SourceUpdateService.disable(context)
            }
        }
        val app = context.applicationContext
        bindUpdateSwitch(R.string.pref_update_only_on_wifi_key) {
            // The listener runs before SwitchPreference persists the new value.
            Handler(Looper.getMainLooper()).post {
                SourceUpdateService.syncPreferences(app)
                FilterSetUpdateService.syncPreferences(app)
            }
        }
    }

    private fun updateNotificationPreferencesState() {
        val row = findPreference<Preference>(getString(R.string.pref_update_open_notification_preferences_key))
            ?: return
        row.isVisible = SDK_INT >= TIRAMISU && shouldShowNotificationPreferences(
            SDK_INT, requireContext().checkSelfPermission(POST_NOTIFICATIONS),
        )
    }

    companion object {
        @JvmStatic
        @JvmName("shouldShowNotificationPreferences")
        internal fun shouldShowNotificationPreferences(sdkInt: Int, postNotificationsPermission: Int): Boolean =
            sdkInt >= TIRAMISU && postNotificationsPermission != PERMISSION_GRANTED
    }
}
