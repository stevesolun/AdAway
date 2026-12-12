package org.adaway.util.log

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryLevel.ERROR
import io.sentry.SentryLevel.INFO
import io.sentry.SentryLogLevel
import io.sentry.android.core.SentryAndroid
import io.sentry.android.timber.SentryTimberIntegration
import org.adaway.helper.PreferenceHelper
import java.lang.reflect.InvocationTargetException

/**
 * Configures Sentry according to the user's telemetry preference.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object SentryLog {
    private const val SENTRY_DSN_META_DATA = "io.sentry.dsn"

    @JvmStatic
    fun init(application: Application) {
        setEnabled(application, PreferenceHelper.getTelemetryEnabled(application))
    }

    @JvmStatic
    fun setEnabled(application: Application, enabled: Boolean) {
        if (!enabled || !isSupported(application)) {
            closeIfAvailable()
            return
        }

        SentryAndroid.init(application) { options ->
            // ATK-12: ship only ERROR-level logs, without fragment navigation events.
            options.addIntegration(SentryTimberIntegration(ERROR, ERROR, SentryLogLevel.ERROR))
        }
    }

    @JvmStatic
    fun isSupported(application: Application): Boolean = !isStub() && hasConfiguredDsn(application)

    @JvmStatic
    fun recordBreadcrumb(message: String?) {
        Sentry.configureScope { scope ->
            val breadcrumb = Breadcrumb()
            breadcrumb.setMessage(message)
            breadcrumb.setLevel(INFO)
            scope.addBreadcrumb(breadcrumb)
        }
    }

    @JvmStatic
    fun isStub(): Boolean = try {
        Sentry::class.java.getDeclaredField("STUB")
        true
    } catch (_: NoSuchFieldException) {
        false
    }

    private fun hasConfiguredDsn(application: Application): Boolean {
        val dsn = getApplicationMetaData(application)?.getString(SENTRY_DSN_META_DATA) ?: return false
        return dsn.trim { it <= ' ' }.isNotEmpty()
    }

    @Suppress("DEPRECATION")
    private fun getApplicationMetaData(application: Application): Bundle? {
        val packageManager = application.packageManager
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(
                    application.packageName,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())
                )
            } else {
                packageManager.getApplicationInfo(application.packageName, PackageManager.GET_META_DATA)
            }
            info.metaData
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun closeIfAvailable() {
        try {
            Sentry::class.java.getMethod("close").invoke(null)
        } catch (_: NoSuchMethodException) {
            // The sentrystub implementation has no active client to close.
        } catch (_: IllegalAccessException) {
            // Shutdown is unavailable at runtime.
        } catch (_: InvocationTargetException) {
            // Avoid surfacing logging failures to users.
        }
    }
}
