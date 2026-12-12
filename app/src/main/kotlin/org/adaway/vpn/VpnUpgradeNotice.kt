package org.adaway.vpn

import android.content.Context
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN

/** Package replacement can kill the tunnel without delivering a service stop callback. */
internal object VpnUpgradeNotice {
    fun onPackageReplaced(context: Context) {
        if (PreferenceHelper.getAdBlockMethod(context) != VPN) return
        val before = PreferenceHelper.getVpnServiceStatus(context)
        if (!wasRequested(before) || VpnServiceControls.isEnabled(context)) return

        // Keep the reason in the existing status slot. The next start or stop supersedes
        // it, and neither the heartbeat nor Home will treat this as an active request.
        PreferenceHelper.setVpnServiceStatus(context, VpnStatus.PAUSED_AFTER_UPGRADE)
        VpnServiceHeartbeat.stop(context)
    }

    internal fun wasRequested(status: VpnStatus): Boolean =
        status.isStarted && status != VpnStatus.STOPPING
}
