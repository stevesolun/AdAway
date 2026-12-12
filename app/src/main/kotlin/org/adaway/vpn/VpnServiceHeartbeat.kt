package org.adaway.vpn

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy.UPDATE
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.adaway.BuildConfig
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.TimeUnit.MINUTES

/**
 * Requests a restart when [VpnService] is still enabled but no longer running.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class VpnServiceHeartbeat(
    context: Context,
    workerParams: WorkerParameters,
) : Worker(context, workerParams) {
    override fun doWork(): Result {
        val context = applicationContext
        val token = inputData.getString(RECOVERY_TOKEN) ?: return Result.success()
        if (!isStopped && !VpnServiceControls.isVpnServiceRunning(context) && canRecover(context, token)) {
            val intent = Intent(context, VpnService::class.java).putExtra(RECOVERY_TOKEN, token)
            if (!VpnServiceControls.launchVpn(context, intent)) Timber.w("VPN recovery request was not accepted.")
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "vpnHeartbeat"
        internal const val RECOVERY_TOKEN = "org.adaway.vpn.RECOVERY_TOKEN"

        private fun preferences(context: Context) =
            context.getSharedPreferences("vpn_recovery", Context.MODE_PRIVATE)

        private fun sessionPrefix(context: Context): String? {
            val boot = try {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            } catch (_: SecurityException) {
                return null
            }
            return if (boot < 0) null else "${BuildConfig.VERSION_CODE}:$boot:"
        }

        // WorkManager cancellation is asynchronous. Revalidate at service dispatch as well.
        internal fun canRecover(context: Context, token: String?): Boolean =
            token != null && token == preferences(context).getString(RECOVERY_TOKEN, null) &&
                sessionPrefix(context)?.let(token::startsWith) == true &&
                PreferenceHelper.getAdBlockMethod(context) == VPN &&
                VpnUpgradeNotice.wasRequested(PreferenceHelper.getVpnServiceStatus(context)) &&
                VpnServiceControls.noActiveVpn(context)

        @Synchronized
        internal fun issueRecoveryToken(context: Context): String? {
            val prefix = sessionPrefix(context) ?: return null
            val token = prefix + UUID.randomUUID()
            preferences(context).edit().putString(RECOVERY_TOKEN, token).apply()
            return token
        }

        @JvmStatic
        @Synchronized
        fun start(context: Context) {
            val token = issueRecoveryToken(context) ?: return
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val workRequest = PeriodicWorkRequest.Builder(VpnServiceHeartbeat::class.java, 15, MINUTES)
                .addTag("VPN-heartbeat")
                .setInputData(Data.Builder().putString(RECOVERY_TOKEN, token).build())
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, UPDATE, workRequest)
        }

        // UPDATE can reuse the running worker's ID. Only retire from disabled boot
        // restoration, checking the stored session under the same lock as start().
        @Synchronized
        internal fun retireObsoleteHeartbeat(context: Context) {
            val token = preferences(context).all[RECOVERY_TOKEN] as? String ?: return
            val prefix = sessionPrefix(context) ?: return
            if (!token.startsWith(prefix)) stop(context)
        }

        @JvmStatic
        @Synchronized
        fun stop(context: Context) {
            preferences(context).edit().remove(RECOVERY_TOKEN).apply()
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
