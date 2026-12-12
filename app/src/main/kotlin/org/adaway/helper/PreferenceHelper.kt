/*
 * Copyright (C) 2011-2012 Dominik Schürmann <dominik@dominikschuermann.de>
 *
 * This file is part of AdAway.
 *
 * AdAway is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AdAway is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AdAway.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.adaway.helper

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.BoolRes
import androidx.annotation.IntegerRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import org.adaway.R
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.util.Constants.PREFS_NAME
import org.adaway.vpn.VpnStatus

object PreferenceHelper {
    private fun Context.preferences(): SharedPreferences? =
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Old stores can contain a different type. Use the same default as an absent key,
    // without rewriting the preference or triggering its listeners.
    private inline fun <T : Any> readOrDefault(defaultValue: T, read: (T) -> T?): T = try {
        read(defaultValue) ?: defaultValue
    } catch (_: ClassCastException) {
        defaultValue
    }

    private fun Context.booleanPreference(
        @StringRes key: Int,
        @BoolRes defaultValue: Int,
        prefs: SharedPreferences? = preferences(),
    ): Boolean = readOrDefault(resources.getBoolean(defaultValue)) {
        prefs?.getBoolean(getString(key), it)
    }

    private fun Context.stringPreference(@StringRes key: Int, @StringRes defaultValue: Int): String =
        readOrDefault(getString(defaultValue)) { preferences()?.getString(getString(key), it) }

    private fun Context.intPreference(@StringRes key: Int, @IntegerRes defaultValue: Int): Int =
        readOrDefault(resources.getInteger(defaultValue)) { preferences()?.getInt(getString(key), it) }

    private inline fun Context.editPreferences(write: SharedPreferences.Editor.() -> Unit) {
        val editor = preferences()?.edit() ?: return
        editor.write()
        editor.apply()
    }

    @JvmStatic
    fun getDarkThemeMode(context: Context): Int = when (
        context.stringPreference(R.string.pref_dark_theme_mode_key, R.string.pref_dark_theme_mode_def)
    ) {
        "MODE_NIGHT_NO" -> AppCompatDelegate.MODE_NIGHT_NO
        "MODE_NIGHT_YES" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    @JvmStatic
    fun getUpdateCheck(context: Context): Boolean =
        context.booleanPreference(R.string.pref_update_check_key, R.bool.pref_update_check_def)

    @JvmStatic
    fun getNeverReboot(context: Context): Boolean =
        context.booleanPreference(R.string.pref_never_reboot_key, R.bool.pref_never_reboot_def)

    @JvmStatic
    fun setNeverReboot(context: Context, value: Boolean) {
        context.editPreferences { putBoolean(context.getString(R.string.pref_never_reboot_key), value) }
    }

    @JvmStatic
    fun getEnableIpv6(context: Context): Boolean =
        context.booleanPreference(R.string.pref_enable_ipv6_key, R.bool.pref_enable_ipv6_def)

    @JvmStatic
    fun getUpdateCheckAppStartup(context: Context): Boolean = context.booleanPreference(
        R.string.pref_update_check_app_startup_key, R.bool.pref_update_check_app_startup_def,
    )

    @JvmStatic
    fun getUpdateCheckAppDaily(context: Context): Boolean = context.booleanPreference(
        R.string.pref_update_check_app_daily_key, R.bool.pref_update_check_app_daily_def,
    )

    @JvmStatic
    fun getIncludeBetaReleases(context: Context): Boolean = context.booleanPreference(
        R.string.pref_update_include_beta_releases_key, R.bool.pref_update_include_beta_releases_def,
    )

    @JvmStatic
    fun getUpdateCheckHostsDaily(context: Context): Boolean = context.booleanPreference(
        R.string.pref_update_check_hosts_daily_key, R.bool.pref_update_check_hosts_daily_def,
    )

    @JvmStatic
    fun getAutomaticUpdateDaily(context: Context): Boolean = context.booleanPreference(
        R.string.pref_automatic_update_daily_key, R.bool.pref_automatic_update_daily_def,
    )

    @JvmStatic
    fun getUpdateOnlyOnWifi(context: Context): Boolean =
        context.booleanPreference(R.string.pref_update_only_on_wifi_key, R.bool.pref_update_only_on_wifi_def)

    @JvmStatic
    fun getRedirectionIpv4(context: Context): String =
        context.stringPreference(R.string.pref_redirection_ipv4_key, R.string.pref_redirection_ipv4_def)

    @JvmStatic
    fun getRedirectionIpv6(context: Context): String =
        context.stringPreference(R.string.pref_redirection_ipv6_key, R.string.pref_redirection_ipv6_def)

    @JvmStatic
    fun getWebServerEnabled(context: Context): Boolean = context.booleanPreference(
        R.string.pref_webserver_enabled_key, R.bool.pref_webserver_enabled_def,
        context.applicationContext.preferences(),
    )

    @JvmStatic
    fun getWebServerIcon(context: Context): Boolean =
        context.booleanPreference(R.string.pref_webserver_icon_key, R.bool.pref_webserver_icon_def)

    @JvmStatic
    fun getAdBlockMethod(context: Context): AdBlockMethod = AdBlockMethod.fromCode(
        context.intPreference(R.string.pref_ad_block_method_key, R.integer.pref_ad_block_method_key_def),
    )

    @JvmStatic
    fun setAbBlockMethod(context: Context, method: AdBlockMethod) {
        context.applicationContext.editPreferences {
            putInt(context.getString(R.string.pref_ad_block_method_key), method.toCode())
        }
    }

    @JvmStatic
    fun getVpnServiceStatus(context: Context): VpnStatus = VpnStatus.fromCode(
        context.intPreference(R.string.pref_vpn_service_status_key, R.integer.pref_vpn_service_status_def),
    )

    @JvmStatic
    fun setVpnServiceStatus(context: Context, status: VpnStatus) {
        context.applicationContext.editPreferences {
            putInt(context.getString(R.string.pref_vpn_service_status_key), status.toCode())
        }
    }

    @JvmStatic
    fun getVpnServiceOnBoot(context: Context): Boolean = context.booleanPreference(
        R.string.pref_vpn_service_on_boot_key, R.bool.pref_vpn_service_on_boot_def,
    )

    @JvmStatic
    fun getVpnWatchdogEnabled(context: Context): Boolean = context.booleanPreference(
        R.string.pref_vpn_watchdog_enabled_key, R.bool.pref_vpn_watchdog_enabled_def,
    )

    @JvmStatic
    fun getVpnAllowAppBypass(context: Context): Boolean = context.booleanPreference(
        R.string.pref_vpn_allow_app_bypass_key, R.bool.pref_vpn_allow_app_bypass_def,
    )

    @JvmStatic
    fun getDebugEnabled(context: Context): Boolean =
        context.booleanPreference(R.string.pref_enable_debug_key, R.bool.pref_enable_debug_def)

    @JvmStatic
    fun getTelemetryEnabled(context: Context): Boolean =
        context.booleanPreference(R.string.pref_enable_telemetry_key, R.bool.pref_enable_telemetry_def)

    @JvmStatic
    fun setTelemetryEnabled(context: Context, enabled: Boolean) {
        context.editPreferences {
            putBoolean(context.getString(R.string.pref_enable_telemetry_key), enabled)
        }
    }

    @JvmStatic
    fun getDisplayTelemetryConsent(context: Context): Boolean = context.booleanPreference(
        R.string.pref_display_telemetry_consent_key, R.bool.pref_display_telemetry_consent_def,
    )

    @JvmStatic
    fun setDisplayTelemetryConsent(context: Context, displayTelemetryConsent: Boolean) {
        context.editPreferences {
            putBoolean(context.getString(R.string.pref_display_telemetry_consent_key), displayTelemetryConsent)
        }
    }

    @JvmStatic
    fun getVpnExcludedSystemApps(context: Context): String = context.stringPreference(
        R.string.pref_vpn_excluded_system_apps_key, R.string.pref_vpn_excluded_system_apps_default,
    )

    @JvmStatic
    fun getVpnExcludedApps(context: Context): Set<String> = readOrDefault(emptySet<String>()) {
        context.preferences()?.getStringSet(context.getString(R.string.pref_vpn_excluded_user_apps_key), it)
    }

    @JvmStatic
    fun setVpnExcludedApps(context: Context, excludedApplicationPackageNames: Set<String>?) {
        context.editPreferences {
            putStringSet(context.getString(R.string.pref_vpn_excluded_user_apps_key), excludedApplicationPackageNames)
        }
    }
}
