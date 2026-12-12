package org.adaway.util.log

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.topjohnwu.superuser.Shell
import org.adaway.helper.PreferenceHelper
import timber.log.Timber

/**
 * Configures application logging.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object ApplicationLog {
    @JvmStatic
    fun init(application: Application) {
        if (isApplicationDebuggable(application) || PreferenceHelper.getDebugEnabled(application)) {
            Shell.enableVerboseLogging = true
            Timber.plant(Timber.DebugTree())
        } else {
            Shell.enableVerboseLogging = false
            SentryLog.init(application)
        }
    }

    private fun isApplicationDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
