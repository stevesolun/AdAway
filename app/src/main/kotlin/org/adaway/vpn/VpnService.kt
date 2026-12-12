/*
 * Derived from dns66:
 * Copyright (C) 2016-2019 Julian Andres Klode <jak@jak-linux.org>
 *
 * Derived from AdBuster:
 * Copyright (C) 2016 Daniel Brodie <dbrodie@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.vpn

import android.app.Notification
import android.app.NotificationManager
import android.app.NotificationManager.IMPORTANCE_LOW
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Intent
import android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
import android.content.Intent.FLAG_ACTIVITY_NEW_TASK
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
import android.net.ConnectivityManager
import android.net.VpnService.SERVICE_INTERFACE
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.adaway.R
import org.adaway.broadcast.Command
import org.adaway.broadcast.Command.START
import org.adaway.broadcast.Command.STOP
import org.adaway.broadcast.CommandReceiver
import org.adaway.helper.NotificationHelper.VPN_RESUME_SERVICE_NOTIFICATION_ID
import org.adaway.helper.NotificationHelper.VPN_RUNNING_SERVICE_NOTIFICATION_ID
import org.adaway.helper.NotificationHelper.VPN_SERVICE_NOTIFICATION_CHANNEL
import org.adaway.helper.NotificationHelper.canPostNotification
import org.adaway.helper.PreferenceHelper
import org.adaway.ui.home.HomeActivity
import org.adaway.vpn.VpnStatus.RECONNECTING
import org.adaway.vpn.VpnStatus.RECONNECTING_NETWORK_ERROR
import org.adaway.vpn.VpnStatus.RUNNING
import org.adaway.vpn.VpnStatus.STARTING
import org.adaway.vpn.VpnStatus.STOPPED
import org.adaway.vpn.VpnStatus.STOPPING
import org.adaway.vpn.VpnStatus.WAITING_FOR_NETWORK
import org.adaway.vpn.worker.VpnWorker
import timber.log.Timber
import java.lang.ref.WeakReference

/**
 * Handles VPN commands and network changes, manages the [VpnWorker] and publishes VPN status.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class VpnService : android.net.VpnService(), Handler.Callback {
    private val handler = MyHandler(this)
    private var networkMonitor = VpnNetworkMonitor(::scheduleNetworkChange)
    private var networkCallbacksRegistered = false
    private val networkChange = Runnable(::applyNetworkChange)
    private var vpnWorker: VpnWorker? = null
    private var vpnRequested = false

    override fun onCreate() {
        super.onCreate()
        Timber.d("Creating VPN service…")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Timber.d("VpnService onStartCommand called. Intent: %s", intent)
        val command = readServiceCommand(intent)
        Timber.d("Command received: %s", command)
        return when (command) {
            START -> {
                if (!vpnRequested && intent?.getBooleanExtra(VpnServiceControls.RECONFIGURE_ONLY, false) == true) {
                    return rejectDelayedStart(startId)
                }
                if (intent?.hasExtra(VpnServiceHeartbeat.RECOVERY_TOKEN) == true) {
                    if (vpnRequested) return START_STICKY
                    val token = intent.getStringExtra(VpnServiceHeartbeat.RECOVERY_TOKEN)
                    if (!VpnServiceHeartbeat.canRecover(this, token)) {
                        return rejectDelayedStart(startId)
                    }
                }
                Timber.d("Processing START command")
                startVpn()
                if (vpnRequested) START_STICKY else START_NOT_STICKY
            }
            STOP -> {
                Timber.d("Processing STOP command")
                stopVpn()
                START_NOT_STICKY
            }
            else -> {
                Timber.w("Unknown command: %s", command)
                START_NOT_STICKY
            }
        }
    }

    private fun rejectDelayedStart(startId: Int): Int {
        // A rejected startForegroundService call still needs foreground acknowledgement.
        // Do not touch the saved state or create a tunnel.
        enterForeground(getNotification(STOPPING))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Timber.d("Destroying VPN service…")
        val wasRequested = vpnRequested
        vpnRequested = false
        VpnSession.stop()
        unregisterNetworkCallback()
        stopWorker()
        handler.removeMessages(VPN_STATUS_UPDATE_MESSAGE_TYPE)
        handler.removeMessages(VPN_RECONNECT_MESSAGE_TYPE)
        handler.removeCallbacks(networkChange)
        // A bind-only instance must not erase an upgrade pause or an explicit stop.
        if (wasRequested) PreferenceHelper.setVpnServiceStatus(this, STOPPED)
        super.onDestroy()
        Timber.d("Destroyed VPN service.")
    }

    override fun onRevoke() {
        handler.post(::stopVpn)
    }

    override fun handleMessage(message: Message): Boolean {
        if (!vpnRequested || message.obj !== vpnWorker) return true

        when (message.what) {
            VPN_RECONNECT_MESSAGE_TYPE -> reconnect()
            VPN_STATUS_UPDATE_MESSAGE_TYPE -> {
                val status = VpnStatus.fromCode(message.arg1)
                if (status == STOPPED) {
                    stopVpn()
                } else {
                    updateVpnStatus(status)
                }
            }
        }
        return true
    }

    open fun requestReconnect(worker: VpnWorker) {
        handler.obtainMessage(VPN_RECONNECT_MESSAGE_TYPE, worker).sendToTarget()
    }

    open fun notifyVpnStatus(worker: VpnWorker, status: VpnStatus) {
        handler.obtainMessage(VPN_STATUS_UPDATE_MESSAGE_TYPE, status.toCode(), 0, worker).sendToTarget()
    }

    private fun startVpn() {
        Timber.d("startVpn() called")
        if (!vpnRequested) VpnSession.start()
        vpnRequested = true
        try {
            PreferenceHelper.setVpnServiceStatus(this, STARTING)
            if (!updateVpnStatus(STARTING)) {
                throw IllegalStateException("Failed to enter VPN foreground mode.")
            }
            registerNetworkCallback()
            startWorker()
        } catch (exception: RuntimeException) {
            Timber.e(exception, "Failed to start VPN network monitoring.")
            stopVpn()
            return
        }
        Timber.i("VPN service started.")
    }

    private fun stopVpn() {
        Timber.d("Stopping VPN service…")
        vpnRequested = false
        VpnSession.stop()
        handler.removeCallbacks(networkChange)
        unregisterNetworkCallback()
        VpnServiceHeartbeat.stop(this)
        PreferenceHelper.setVpnServiceStatus(this, STOPPED)
        stopWorker()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        updateVpnStatus(STOPPED)
        Timber.i("VPN service stopped.")
    }

    protected open fun waitForNetVpn() {
        stopWorker()
        updateVpnStatus(WAITING_FOR_NETWORK)
    }

    protected open fun reconnect() {
        updateVpnStatus(RECONNECTING)
        startWorker()
    }

    private fun startWorker() {
        handler.removeCallbacks(networkChange)
        stopWorker()
        val selection = networkMonitor.getSelection()
        if (selection == null) {
            updateVpnStatus(WAITING_FOR_NETWORK)
            return
        }
        // A retiring worker may still be returning from platform or database I/O.
        // Give the new tunnel its own queues, mapper and monitor.
        val worker = VpnWorker(this, selection.network, selection.dnsServers)
        vpnWorker = worker
        worker.start()
    }

    private fun stopWorker() {
        val worker = vpnWorker
        vpnWorker = null
        worker?.stop()
    }

    private fun updateVpnStatus(status: VpnStatus): Boolean {
        Timber.d("updateVpnStatus called with status: %s", status)
        // RUNNING comes from VpnWorker only after VpnBuilder.establish() succeeds.
        PreferenceHelper.setVpnServiceStatus(this, status)
        val notification = getNotification(status)
        val notificationManager = NotificationManagerCompat.from(this)
        if (status == STOPPED) {
            if (canPostNotification(getSystemService(NotificationManager::class.java), VPN_SERVICE_NOTIFICATION_CHANNEL)) {
                try {
                    notificationManager.notify(VPN_RESUME_SERVICE_NOTIFICATION_ID, notification)
                } catch (exception: SecurityException) {
                    Timber.d(exception, "Permission revoked before posting the VPN resume action.")
                }
            }
            return true
        }

        // Waiting and reconnecting still belong to the same requested foreground service.
        notificationManager.cancel(VPN_RESUME_SERVICE_NOTIFICATION_ID)
        return enterForeground(notification)
    }

    private fun enterForeground(notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                startForeground(VPN_RUNNING_SERVICE_NOTIFICATION_ID, notification, FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } catch (e: Exception) {
                Timber.d(e, "startForeground FAILED")
                return false
            }
        } else {
            startForeground(VPN_RUNNING_SERVICE_NOTIFICATION_ID, notification)
        }
        return true
    }

    private fun getNotification(status: VpnStatus): Notification {
        val title = getString(R.string.vpn_notification_title, getString(status.textResource))
        val intent = Intent(applicationContext, HomeActivity::class.java)
            .setFlags(FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK)
        val contentIntent = PendingIntent.getActivity(applicationContext, 0, intent, FLAG_IMMUTABLE)

        val builder = NotificationCompat.Builder(this, VPN_SERVICE_NOTIFICATION_CHANNEL)
            .setPriority(IMPORTANCE_LOW)
            .setContentIntent(contentIntent)
            .setSmallIcon(R.drawable.logo)
            .setColorized(true)
            .setColor(getColor(R.color.notification))
            .setContentTitle(title)
        when (status) {
            RUNNING, WAITING_FOR_NETWORK, RECONNECTING, RECONNECTING_NETWORK_ERROR -> {
                val stopIntent = Intent(this, CommandReceiver::class.java).setAction(CommandReceiver.SEND_COMMAND_ACTION)
                    .putExtra(CommandReceiver.VPN_ONLY, true)
                STOP.appendToIntent(stopIntent)
                builder.addAction(
                    R.drawable.ic_pause_24dp,
                    getString(R.string.vpn_notification_action_pause),
                    PendingIntent.getBroadcast(this, REQUEST_CODE_PAUSE, stopIntent, FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT),
                ).setOngoing(true)
            }
            STOPPED -> {
                val startIntent = Intent(this, CommandReceiver::class.java).setAction(CommandReceiver.SEND_COMMAND_ACTION)
                    .putExtra(CommandReceiver.VPN_ONLY, true)
                START.appendToIntent(startIntent)
                builder.addAction(
                    0,
                    getString(R.string.vpn_notification_action_resume),
                    PendingIntent.getBroadcast(this, REQUEST_CODE_START, startIntent, FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT),
                )
            }
            STARTING, STOPPING, VpnStatus.PAUSED_AFTER_UPGRADE -> Unit
        }
        return builder.build()
    }

    private fun registerNetworkCallback() {
        if (networkCallbacksRegistered) return
        networkMonitor.close()
        networkMonitor = VpnNetworkMonitor(::scheduleNetworkChange)
        networkMonitor.register(getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager, handler)
        networkCallbacksRegistered = true
    }

    private fun unregisterNetworkCallback() {
        networkCallbacksRegistered = false
        networkMonitor.close()
        try {
            networkMonitor.unregister(getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager)
        } catch (exception: RuntimeException) {
            // The monitor retires all callbacks and attempts every release before throwing.
            Timber.e(exception, "Failed to release VPN network callbacks.")
        }
    }

    private fun scheduleNetworkChange() {
        if (vpnRequested) {
            // Collapse the ordered availability/capability/link callback burst into one rebuild.
            handler.removeCallbacks(networkChange)
            handler.postDelayed(networkChange, 100)
        }
    }

    protected open fun applyNetworkChange() {
        if (!vpnRequested) return
        if (networkMonitor.getSelection() == null) {
            waitForNetVpn()
        } else {
            reconnect()
        }
    }

    // A queued message must not keep the service alive.
    private class MyHandler(callback: Handler.Callback) : Handler(Looper.myLooper()!!) {
        private val callback = WeakReference(callback)

        override fun handleMessage(msg: Message) {
            callback.get()?.handleMessage(msg)
            super.handleMessage(msg)
        }
    }

    companion object {
        private const val REQUEST_CODE_START = 43
        private const val REQUEST_CODE_PAUSE = 42
        private const val VPN_STATUS_UPDATE_MESSAGE_TYPE = 0
        private const val VPN_RECONNECT_MESSAGE_TYPE = 1

        @JvmStatic
        @JvmName("readServiceCommand")
        internal fun readServiceCommand(intent: Intent?): Command {
            // START_STICKY recreation has no intent.
            if (intent == null) return START

            // Android starts always-on VPNs with the service action, without our private extra.
            val fallback = if (intent.action == SERVICE_INTERFACE) START else Command.UNKNOWN
            return Command.readFromIntent(intent, fallback)
        }
    }
}
