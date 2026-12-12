package org.adaway

import android.app.Application
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import org.adaway.helper.NotificationHelper
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.source.PendingSourceApply
import org.adaway.model.source.SiteCompatibilityAllowlist
import org.adaway.model.source.SourceModel
import org.adaway.model.source.SourceOperationCoordinator
import org.adaway.model.update.UpdateModel
import org.adaway.model.vpn.VpnModel
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.util.AppExecutors
import org.adaway.util.Constants
import org.adaway.util.log.ApplicationLog

/**
 * Application-wide models and startup configuration for AdAway.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AdAwayApplication : Application() {
    // These two properties also have Kotlin callers that use property syntax.
    @get:JvmSynthetic @get:JvmName("getSourceOperationsCompat")
    val sourceOperations = SourceOperationCoordinator()

    // These require an attached context. Workers also read them off the main thread.
    @Volatile
    private lateinit var sourceModel: SourceModel

    @Volatile
    @get:JvmSynthetic @get:JvmName("getUpdateModelCompat")
    lateinit var updateModel: UpdateModel
        private set

    private var pendingSourceApply: PendingSourceApply? = null

    // Guarded by the application monitor. DNS proxies retain the selected VPN model.
    private var adBlockModel: AdBlockModel? = null

    override fun onCreate() {
        super.onCreate()

        // AppCompat does not automatically restore application locales before Android 13.
        val prefs = getSharedPreferences(Constants.PREFS_NAME, MODE_PRIVATE)
        AppCompatDelegate.setApplicationLocales(startupLocales(prefs))
        ApplicationLog.init(this)
        NotificationHelper.createNotificationChannels(this)

        sourceModel = SourceModel(this)
        updateModel = UpdateModel(this)
        AppExecutors.getInstance().diskIO().execute {
            if (SiteCompatibilityAllowlist.ensureAllowlistSync(this)) {
                sourceModel.syncHostEntries()
            }
        }

        // A restore can be followed by immediate process death. Reconcile on launch too.
        FilterSetUpdateService.syncPreferences(this)
    }

    open fun getSourceModel(): SourceModel = sourceModel

    open fun getUpdateModel(): UpdateModel = updateModel

    open fun getSourceOperations(): SourceOperationCoordinator = sourceOperations

    @Synchronized
    open fun getPendingSourceApply(): PendingSourceApply =
        pendingSourceApply ?: PendingSourceApply(
            getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY, MODE_PRIVATE)
        ).also { pendingSourceApply = it }

    @Synchronized
    open fun getAdBlockModel(): AdBlockModel {
        val method = PreferenceHelper.getAdBlockMethod(this)
        val current = adBlockModel
        if (current != null && current.getMethod() == method) return current
        return AdBlockModel.build(this, method).also { adBlockModel = it }
    }

    /** Direct rule syncs must invalidate the retained VPN model without selecting a new one. */
    @Synchronized
    open fun invalidateVpnRulesCache() {
        (adBlockModel as? VpnModel)?.invalidateRulesCache()
    }
}

internal fun startupLocales(prefs: SharedPreferences?): LocaleListCompat {
    // Settings has not had a chance to repair a restored value of the wrong type yet.
    val forceEnglish = try {
        prefs?.getBoolean("forceEnglish", false) == true
    } catch (_: ClassCastException) {
        false
    }
    return if (forceEnglish) LocaleListCompat.forLanguageTags("en") else LocaleListCompat.getEmptyLocaleList()
}
