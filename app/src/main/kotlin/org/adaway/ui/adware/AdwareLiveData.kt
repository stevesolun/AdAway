package org.adaway.ui.adware

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.util.concurrent.Executor

/** Installed adware, published only when the latest requested scan finishes. */
open class AdwareLiveData internal constructor(
    private val context: Context?,
    private val scanExecutor: Executor,
    private val mainExecutor: Executor,
) : LiveData<List<@JvmSuppressWildcards AdwareInstall>?>() {
    constructor(context: Context) : this(
        context,
        AppExecutors.getInstance().packageScanIO(),
        AppExecutors.getInstance().mainThread(),
    )

    data class ScanResult(val installs: List<AdwareInstall>, val incomplete: Boolean)

    var isPartial = false
        private set

    // Requested and checked only on the main thread, including completion delivery.
    private var scanGeneration = 0L
    private val scanFailed = MutableLiveData(false)

    fun getScanFailed(): LiveData<Boolean> = scanFailed

    @MainThread
    open fun refresh() {
        val generation = ++scanGeneration
        try {
            scanExecutor.execute {
                val scan = try {
                    loadData()
                } catch (_: RuntimeException) {
                    Timber.w("Unable to scan installed applications.")
                    null
                }
                mainExecutor.execute {
                    // Checking before postValue would still allow a queued old result to win.
                    if (generation == scanGeneration) {
                        scanFailed.value = scan == null
                        if (scan != null) {
                            isPartial = scan.incomplete
                            value = scan.installs
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            Timber.w("Unable to schedule application scan.")
            scanFailed.value = true
        }
    }

    @WorkerThread
    open fun loadData(): ScanResult = loadData(checkNotNull(context).packageManager)

    @WorkerThread
    @SuppressLint("QueryPermissionsNeeded")
    @Suppress("DEPRECATION")
    internal fun loadData(
        pm: PackageManager,
        inspect: (String, Int) -> PackageInfo = pm::getPackageInfo,
        label: (ApplicationInfo) -> CharSequence = pm::getApplicationLabel,
    ): ScanResult {
        var incomplete = false
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES
        val installs = mutableListOf<AdwareInstall>()
        for (app in pm.getInstalledApplications(0)) {
            try {
                val info = inspect(app.packageName, flags)
                if (!isAdware(info)) continue
                val name = try {
                    label(info.applicationInfo ?: app).toString().ifBlank { info.packageName }
                } catch (_: RuntimeException) {
                    // Missing label resources must not hide a confirmed match.
                    info.packageName
                }
                installs.add(AdwareInstall(name, info.packageName))
            } catch (_: PackageManager.NameNotFoundException) {
                // The app may have been removed since the scan began.
            } catch (_: RuntimeException) {
                incomplete = true
                Timber.w("Unable to inspect an installed application.")
            }
        }
        installs.sort()
        return ScanResult(installs, incomplete)
    }

    private fun isAdware(info: PackageInfo): Boolean =
        checkComponent(info.activities) || checkComponent(info.receivers) || checkComponent(info.services)

    private fun checkComponent(components: Array<out ComponentInfo?>?): Boolean {
        if (components == null) return false
        for (component in components) {
            val componentName = component?.name ?: continue
            for (adPackagePrefix in AD_PACKAGE_PREFIXES) {
                if (componentName.startsWith(adPackagePrefix)) return true
            }
        }
        return false
    }

    private companion object {
        val AD_PACKAGE_PREFIXES = arrayOf(
            "com.airpush.",
            "com.adnotify.",
            "com.appbucks.sdk.",
            "com.appenda.",
            "com.applovin.",
            "com.iac.notification.",
            "com.inmobi.",
            "com.Leadbolt.",
            "com.sellaring.",
            "com.senddroid.",
            "com.tapjoy.",
            "cn.kuguo.",
        )
    }
}
