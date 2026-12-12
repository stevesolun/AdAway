package org.adaway.helper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.getActivity
import android.content.Context
import android.content.Intent
import android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
import android.content.Intent.FLAG_ACTIVITY_NEW_TASK
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationCompat.PRIORITY_LOW
import org.adaway.R
import org.adaway.ui.home.HomeActivity
import org.adaway.ui.update.UpdateActivity

/**
 * Creates the application's notification channels and alerts.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object NotificationHelper {
    const val UPDATE_NOTIFICATION_CHANNEL = "UpdateChannel"
    const val FILTERLISTS_NOTIFICATION_CHANNEL = "FilterListsChannel"
    const val VPN_SERVICE_NOTIFICATION_CHANNEL = "VpnServiceChannel"
    internal const val UPDATE_HOSTS_NOTIFICATION_ID = 10
    internal const val UPDATE_APP_NOTIFICATION_ID = 11
    const val VPN_RUNNING_SERVICE_NOTIFICATION_ID = 20
    const val VPN_RESUME_SERVICE_NOTIFICATION_ID = 21

    @JvmStatic
    fun createNotificationChannels(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        val updateChannel = NotificationChannel(
            UPDATE_NOTIFICATION_CHANNEL,
            context.getString(R.string.notification_update_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        updateChannel.description = context.getString(R.string.notification_update_channel_description)
        val filterListsChannel = NotificationChannel(
            FILTERLISTS_NOTIFICATION_CHANNEL,
            context.getString(R.string.notification_filterlists_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        filterListsChannel.description = context.getString(R.string.notification_filterlists_channel_description)
        val vpnServiceChannel = NotificationChannel(
            VPN_SERVICE_NOTIFICATION_CHANNEL,
            context.getString(R.string.notification_vpn_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        vpnServiceChannel.description = context.getString(R.string.notification_vpn_channel_description)

        notificationManager.createNotificationChannel(updateChannel)
        notificationManager.createNotificationChannel(filterListsChannel)
        notificationManager.createNotificationChannel(vpnServiceChannel)
    }

    @JvmStatic
    fun showUpdateHostsNotification(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!canPostNotification(notificationManager, UPDATE_NOTIFICATION_CHANNEL)) return
        notificationManager.notify(UPDATE_HOSTS_NOTIFICATION_ID, buildUpdateHostsNotification(context))
    }

    @JvmStatic
    @JvmName("buildUpdateHostsNotification")
    internal fun buildUpdateHostsNotification(context: Context): Notification {
        val color = context.getColor(R.color.notification)
        val title = context.getString(R.string.notification_update_host_available_title)
        val text = context.getString(R.string.notification_update_host_available_text)
        val intent = Intent(context, HomeActivity::class.java)
        intent.flags = FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK
        val pendingIntent = getActivity(context, 0, intent, FLAG_IMMUTABLE)
        return buildUpdateNotification(context, color, title, text, pendingIntent)
    }

    private fun buildUpdateNotification(
        context: Context,
        color: Int,
        title: String,
        text: String,
        pendingIntent: PendingIntent,
    ): Notification {
        return NotificationCompat.Builder(context, UPDATE_NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.logo)
            .setColorized(true)
            .setColor(color)
            .setShowWhen(false)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setPriority(PRIORITY_LOW)
            .setAutoCancel(true)
            .build()
    }

    @JvmStatic
    fun showUpdateApplicationNotification(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!canPostNotification(notificationManager, UPDATE_NOTIFICATION_CHANNEL)) return
        notificationManager.notify(UPDATE_APP_NOTIFICATION_ID, buildUpdateApplicationNotification(context))
    }

    @JvmStatic
    @JvmName("buildUpdateApplicationNotification")
    internal fun buildUpdateApplicationNotification(context: Context): Notification {
        val color = context.getColor(R.color.notification)
        val title = context.getString(R.string.notification_update_app_available_title)
        val text = context.getString(R.string.notification_update_app_available_text)
        val intent = Intent(context, UpdateActivity::class.java)
        intent.flags = FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK
        val pendingIntent = getActivity(context, 0, intent, FLAG_IMMUTABLE)
        return buildUpdateNotification(context, color, title, text, pendingIntent)
    }

    /** Offer Home's user-initiated resume flow when boot cannot restore VPN consent. */
    @JvmStatic
    fun showVpnPermissionNotification(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!canPostNotification(notificationManager, VPN_SERVICE_NOTIFICATION_CHANNEL)) return
        notificationManager.notify(VPN_RESUME_SERVICE_NOTIFICATION_ID, buildVpnPermissionNotification(context))
    }

    /** Opening Home does not authorize or start the VPN; the user must choose Resume. */
    @JvmStatic
    @JvmName("buildVpnPermissionNotification")
    internal fun buildVpnPermissionNotification(context: Context): Notification {
        val intent = Intent(context, HomeActivity::class.java)
        intent.flags = FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK
        val pendingIntent = getActivity(context, VPN_RESUME_SERVICE_NOTIFICATION_ID, intent, FLAG_IMMUTABLE)
        return NotificationCompat.Builder(context, VPN_SERVICE_NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.logo)
            .setColor(context.getColor(R.color.notification))
            .setShowWhen(false)
            .setContentTitle(context.getString(R.string.notification_vpn_permission_title))
            .setContentText(context.getString(R.string.notification_vpn_permission_text))
            .setContentIntent(pendingIntent)
            .setPriority(PRIORITY_LOW)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    /** Channel suppression is independent of app-wide notification permission. */
    @JvmStatic
    @JvmName("canPostNotification")
    internal fun canPostNotification(notificationManager: NotificationManager?, channelId: String): Boolean {
        if (notificationManager == null || !notificationManager.areNotificationsEnabled()) return false
        val channel = notificationManager.getNotificationChannel(channelId)
        return channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    @JvmStatic
    fun clearUpdateNotifications(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        notificationManager.cancel(UPDATE_HOSTS_NOTIFICATION_ID)
        notificationManager.cancel(UPDATE_APP_NOTIFICATION_ID)
    }
}
