package org.adaway.ui.home

import android.content.Context
import android.provider.Settings
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.vpn.VpnServiceControls

class LeakStatus private constructor(
    @JvmField val method: AdBlockMethod,
    @JvmField val vpnRunning: Boolean,
    @JvmField val privateDnsMode: String?,
    @JvmField val privateDnsSpecifier: String?,
    @JvmField val vpnBypassAllowed: Boolean,
    excludedUserAppCount: Int,
    @JvmField val excludedSystemApps: String,
) {
    @JvmField val excludedUserAppCount = excludedUserAppCount.coerceAtLeast(0)

    fun hasPrivateDnsRisk(): Boolean =
        method == AdBlockMethod.VPN && (isPrivateDnsUnknown() || isPrivateDnsActive())

    fun hasDohRisk(): Boolean = !hasCommonDohRouteCoverage()

    fun hasVpnStoppedRisk(): Boolean = method == AdBlockMethod.VPN && !vpnRunning

    fun hasVpnBypassRisk(): Boolean =
        method == AdBlockMethod.VPN &&
            (vpnBypassAllowed || excludedUserAppCount > 0 || excludedSystemApps != VPN_EXCLUDED_SYSTEM_NONE)

    fun hasProtectionModeRisk(): Boolean = method == AdBlockMethod.UNDEFINED

    fun riskCount(): Int {
        var count = 0
        if (hasProtectionModeRisk()) count++
        if (hasPrivateDnsRisk()) count++
        if (hasDohRisk()) count++
        if (hasVpnStoppedRisk()) count++
        if (hasVpnBypassRisk()) count++
        return count
    }

    fun hasRisks(): Boolean = riskCount() > 0

    fun isPrivateDnsActive(): Boolean =
        !privateDnsMode.isNullOrEmpty() && privateDnsMode != PRIVATE_DNS_MODE_OFF

    fun isPrivateDnsUnknown(): Boolean = privateDnsMode == null

    fun hasCommonDohRouteCoverage(): Boolean = method == AdBlockMethod.VPN && vpnRunning

    companion object {
        const val PRIVATE_DNS_MODE_OFF = "off"
        const val PRIVATE_DNS_MODE_OPPORTUNISTIC = "opportunistic"
        const val PRIVATE_DNS_MODE_HOSTNAME = "hostname"
        const val VPN_EXCLUDED_SYSTEM_NONE = "none"

        @JvmStatic
        fun from(context: Context): LeakStatus {
            val method = PreferenceHelper.getAdBlockMethod(context)
            val vpnRunning = method == AdBlockMethod.VPN && VpnServiceControls.isRunning(context)
            val excludedApps = PreferenceHelper.getVpnExcludedApps(context)
            return create(
                method,
                vpnRunning,
                getGlobalSetting(context, "private_dns_mode"),
                getGlobalSetting(context, "private_dns_specifier"),
                PreferenceHelper.getVpnAllowAppBypass(context),
                excludedApps?.size ?: 0,
                PreferenceHelper.getVpnExcludedSystemApps(context),
            )
        }

        @JvmStatic
        fun create(
            method: AdBlockMethod,
            vpnRunning: Boolean,
            privateDnsMode: String?,
            privateDnsSpecifier: String?,
            vpnBypassAllowed: Boolean,
            excludedUserAppCount: Int,
            excludedSystemApps: String?,
        ): LeakStatus = LeakStatus(
            method,
            vpnRunning,
            normalize(privateDnsMode),
            normalize(privateDnsSpecifier),
            vpnBypassAllowed,
            excludedUserAppCount,
            normalize(excludedSystemApps, VPN_EXCLUDED_SYSTEM_NONE),
        )

        @JvmStatic
        private fun normalize(value: String?, fallback: String): String =
            normalize(value)?.takeIf { it.isNotEmpty() } ?: fallback

        // Match String.trim() in Java, including control characters through U+0020.
        @JvmStatic
        private fun normalize(value: String?): String? = value?.trim { it <= ' ' }

        @JvmStatic
        private fun getGlobalSetting(context: Context, key: String): String? = try {
            Settings.Global.getString(context.contentResolver, key)
        } catch (_: SecurityException) {
            null
        }
    }
}
