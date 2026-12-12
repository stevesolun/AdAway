package org.adaway.broadcast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_MY_PACKAGE_REPLACED
import org.adaway.AdAwayApplication
import org.adaway.model.source.SourceUpdateService
import org.adaway.model.update.ApkUpdateService
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.vpn.VpnUpgradeNotice
import timber.log.Timber

/**
 * This broadcast receiver is executed at application update.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_MY_PACKAGE_REPLACED) {
            val application = context.applicationContext as AdAwayApplication
            val versionName = application.updateModel.getVersionName()
            Timber.d("UpdateReceiver invoked")
            Timber.i("Application update to version %s", versionName)
            VpnUpgradeNotice.onPackageReplaced(context)
            SourceUpdateService.syncPreferences(context)
            ApkUpdateService.syncPreferences(context)
            FilterSetUpdateService.syncPreferences(context)
        }
    }
}
