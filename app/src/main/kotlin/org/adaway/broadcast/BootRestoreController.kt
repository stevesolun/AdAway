/*
 * Copyright (C) 2011-2012 Dominik Schurmann <dominik@dominikschuermann.de>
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
 */

package org.adaway.broadcast

import android.content.Context
import android.content.Intent
import org.adaway.helper.NotificationHelper
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.vpn.VpnServiceControls
import org.adaway.vpn.VpnServiceHeartbeat

internal open class BootRestoreController(
    private val vpnGateway: VpnGateway = PlatformVpnGateway(),
) {
    open fun restoreAfterBoot(context: Context) {
        // Retire previous-boot work even if restoration cannot proceed. A manual start
        // from this boot has a current token and is left alone.
        vpnGateway.retireObsoleteHeartbeat(context)
        if (PreferenceHelper.getAdBlockMethod(context) != VPN ||
            !PreferenceHelper.getVpnServiceOnBoot(context)
        ) {
            return
        }

        // Preparing a previously authorized VPN can disconnect another provider.
        if (!vpnGateway.canRestore(context)) return
        val prepareIntent = try {
            vpnGateway.prepare(context)
        } catch (_: SecurityException) {
            return
        } catch (_: IllegalStateException) {
            return
        }
        if (prepareIntent != null) {
            vpnGateway.requestPermissionNotification(context)
            return
        }

        vpnGateway.start(context)
    }

    interface VpnGateway {
        fun retireObsoleteHeartbeat(context: Context)
        fun canRestore(context: Context): Boolean
        fun prepare(context: Context): Intent?
        fun requestPermissionNotification(context: Context)
        fun start(context: Context): Boolean
    }

    private class PlatformVpnGateway : VpnGateway {
        override fun retireObsoleteHeartbeat(context: Context) = VpnServiceHeartbeat.retireObsoleteHeartbeat(context)

        override fun canRestore(context: Context): Boolean = VpnServiceControls.noActiveVpn(context)

        override fun prepare(context: Context): Intent? = android.net.VpnService.prepare(context)

        override fun requestPermissionNotification(context: Context) {
            NotificationHelper.showVpnPermissionNotification(context)
        }

        override fun start(context: Context): Boolean = VpnServiceControls.start(context)
    }
}
