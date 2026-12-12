package org.adaway.model.update

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingPeriodicWorkPolicy.UPDATE
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.adaway.AdAwayApplication
import org.adaway.helper.NotificationHelper
import org.adaway.helper.PreferenceHelper
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.DAYS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeoutException

/**
 * Manages periodic application update checks with WorkManager.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object ApkUpdateService {
    const val WORK_NAME = "ApkUpdateWork"

    @JvmStatic
    fun enable(context: Context) {
        enqueueWork(context, UPDATE)
    }

    @JvmStatic
    fun disable(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    @JvmStatic
    fun syncPreferences(context: Context) {
        if (PreferenceHelper.getUpdateCheckAppDaily(context)) {
            enqueueWork(context, UPDATE)
        } else {
            disable(context)
        }
    }

    private fun enqueueWork(context: Context, workPolicy: ExistingPeriodicWorkPolicy) {
        val workRequest = PeriodicWorkRequest.Builder(ApkUpdateWorker::class.java, 1, DAYS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, workPolicy, workRequest)
    }

    internal fun buildNotification(context: Context, offer: Manifest, now: Instant = Instant.now()): Notification? {
        val remaining = Duration.between(now, offer.expiresAt).toMillis()
        // Android treats a zero timeout as indefinite.
        if (!offer.updateAvailable || remaining <= 0L) return null
        val notification = NotificationHelper.buildUpdateApplicationNotification(context)
        return Notification.Builder.recoverBuilder(context, notification).setTimeoutAfter(remaining).build()
    }

    /**
     * Checks for an application update and notifies the user if needed.
     *
     * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
     */
    open class ApkUpdateWorker(context: Context, workerParams: WorkerParameters) :
        Worker(context, workerParams) {
        override fun doWork(): Result {
            Timber.i("Starting update worker")
            val application = applicationContext as AdAwayApplication
            if (!mayNotify()) return Result.success()
            val model = application.getUpdateModel()
            val offer = model.checkForUpdateManifest() ?: return Result.success()
            if (!offer.updateAvailable || !mayNotify()) return Result.success()

            // Queue behind the model's publication. An older worker must not repost an
            // alert after a newer result or a channel change has already withdrawn it.
            val delivery = FutureTask<Unit> {
                if (model.getManifest().value === offer &&
                    model.getCurrentInstallState() == UpdateModel.InstallState.IDLE &&
                    offer.isAllowedOn(model.getChannel()) && !offer.isExpired() && mayNotify()
                ) {
                    notifyUpdate(offer)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                delivery.run()
            } else {
                AppExecutors.getInstance().mainThread().execute(delivery)
            }
            try {
                delivery.get(5, SECONDS)
            } catch (_: InterruptedException) {
                delivery.cancel(false)
                Thread.currentThread().interrupt()
            } catch (_: TimeoutException) {
                delivery.cancel(false)
            } catch (failure: ExecutionException) {
                val cause = failure.cause
                if (cause !is RuntimeException) throw failure
                Timber.w("Unable to post update notification: %s", cause.javaClass.simpleName)
            }
            return Result.success()
        }

        private fun mayNotify(): Boolean =
            !isStopped && !Thread.currentThread().isInterrupted &&
                PreferenceHelper.getUpdateCheckAppDaily(applicationContext)

        protected open fun notifyUpdate(offer: Manifest) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return
            if (!NotificationHelper.canPostNotification(manager, NotificationHelper.UPDATE_NOTIFICATION_CHANNEL)) return
            val notification = buildNotification(applicationContext, offer) ?: return
            if (mayNotify() && !offer.isExpired() && offer.isAllowedOn(currentUpdateChannel(applicationContext))) {
                manager.notify(NotificationHelper.UPDATE_APP_NOTIFICATION_ID, notification)
            }
        }
    }
}
