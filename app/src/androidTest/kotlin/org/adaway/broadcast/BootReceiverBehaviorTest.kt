/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.broadcast

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.Intent.ACTION_BOOT_COMPLETED
import android.content.Intent.ACTION_MY_PACKAGE_REPLACED
import android.content.Intent.ACTION_PACKAGE_REPLACED
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.R
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.util.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BootReceiverBehaviorTest {
    private lateinit var context: Context
    private lateinit var originalMethod: AdBlockMethod
    private var originalVpnOnBoot = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        originalMethod = PreferenceHelper.getAdBlockMethod(context)
        originalVpnOnBoot = PreferenceHelper.getVpnServiceOnBoot(context)
    }

    @After
    fun tearDown() {
        PreferenceHelper.setAbBlockMethod(context, originalMethod)
        setVpnOnBoot(originalVpnOnBoot)
    }

    @Test
    fun bootReceiverIgnoresNonBootIntent() {
        val controller = RecordingBootRestoreController()
        val receiver = BootReceiver(controller)

        receiver.onReceive(context, null)
        receiver.onReceive(context, Intent())
        receiver.onReceive(context, Intent(ACTION_PACKAGE_REPLACED))
        receiver.onReceive(context, Intent(ACTION_MY_PACKAGE_REPLACED))

        assertEquals(0, controller.restoreCalls)
    }

    @Test
    fun bootReceiverDispatchesBootCompletedIntent() {
        val controller = RecordingBootRestoreController()

        BootReceiver(controller).onReceive(context, Intent(ACTION_BOOT_COMPLETED))

        assertEquals(1, controller.restoreCalls)
    }

    @Test
    fun disabledBootOnlyRequestsObsoleteHeartbeatCleanup() {
        val recordingContext = RecordingContext(context)
        val gateway = RecordingVpnGateway()
        val controller = BootRestoreController(gateway)

        PreferenceHelper.setAbBlockMethod(context, ROOT)
        setVpnOnBoot(true)
        controller.restoreAfterBoot(recordingContext)
        assertEquals(1, gateway.cleanupRequests)

        PreferenceHelper.setAbBlockMethod(context, VPN)
        setVpnOnBoot(false)
        controller.restoreAfterBoot(recordingContext)

        assertEquals(2, gateway.cleanupRequests)
        assertEquals(0, gateway.prepareCalls)
        assertEquals(0, gateway.startCalls)
        assertEquals(0, gateway.notificationRequests)
        assertTrue(recordingContext.startedActivities.isEmpty())
    }

    @Test
    fun bootRestoreDoesNotPrepareOrReplaceAnotherVpn() {
        val gateway = RecordingVpnGateway(vpnAlreadyActive = true)
        PreferenceHelper.setAbBlockMethod(context, VPN)
        setVpnOnBoot(true)

        BootRestoreController(gateway).restoreAfterBoot(context)

        assertEquals(1, gateway.cleanupRequests)
        assertEquals(0, gateway.prepareCalls)
        assertEquals(0, gateway.startCalls)
        assertEquals(0, gateway.notificationRequests)
    }

    @Test
    fun failedPreparationStillRetiresThePreviousBootHeartbeat() {
        PreferenceHelper.setAbBlockMethod(context, VPN)
        setVpnOnBoot(true)
        for (failure in listOf(SecurityException(), IllegalStateException())) {
            val gateway = RecordingVpnGateway(prepareFailure = failure)
            BootRestoreController(gateway).restoreAfterBoot(context)

            assertEquals(1, gateway.cleanupRequests)
            assertEquals(1, gateway.prepareCalls)
            assertEquals(0, gateway.startCalls)
            assertEquals(0, gateway.notificationRequests)
        }
    }

    @Test
    fun bootRestoreRequestsNotificationWithoutLaunchingConsentOrStartingService() {
        val recordingContext = RecordingContext(context)
        val gateway = RecordingVpnGateway(permissionRequired = true)
        val controller = BootRestoreController(gateway)

        PreferenceHelper.setAbBlockMethod(context, VPN)
        setVpnOnBoot(true)
        controller.restoreAfterBoot(recordingContext)

        assertEquals(1, gateway.cleanupRequests)
        assertEquals(1, gateway.prepareCalls)
        assertEquals(0, gateway.startCalls)
        assertEquals(1, gateway.notificationRequests)
        assertTrue(recordingContext.startedActivities.isEmpty())
    }

    @Test
    fun bootRestoreStartsVpnServiceWhenPermissionIsAlreadyGranted() {
        val recordingContext = RecordingContext(context)
        val gateway = RecordingVpnGateway()
        val controller = BootRestoreController(gateway)

        PreferenceHelper.setAbBlockMethod(context, VPN)
        setVpnOnBoot(true)
        controller.restoreAfterBoot(recordingContext)

        assertEquals(1, gateway.cleanupRequests)
        assertEquals(1, gateway.prepareCalls)
        assertEquals(1, gateway.startCalls)
        assertEquals(0, gateway.notificationRequests)
        assertTrue(recordingContext.startedActivities.isEmpty())
    }

    private fun setVpnOnBoot(enabled: Boolean) {
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        assertTrue(
            prefs.edit()
                .putBoolean(context.getString(R.string.pref_vpn_service_on_boot_key), enabled)
                .commit(),
        )
    }

    private class RecordingBootRestoreController : BootRestoreController(RecordingVpnGateway()) {
        var restoreCalls = 0

        override fun restoreAfterBoot(context: Context) {
            restoreCalls++
        }
    }

    private class RecordingVpnGateway(
        private val permissionRequired: Boolean = false,
        private val vpnAlreadyActive: Boolean = false,
        private val prepareFailure: RuntimeException? = null,
    ) : BootRestoreController.VpnGateway {
        var cleanupRequests = 0
        var prepareCalls = 0
        var startCalls = 0
        var notificationRequests = 0

        override fun retireObsoleteHeartbeat(context: Context) {
            cleanupRequests++
        }

        override fun canRestore(context: Context): Boolean = !vpnAlreadyActive

        override fun prepare(context: Context): Intent? {
            prepareCalls++
            prepareFailure?.let { throw it }
            return if (permissionRequired) Intent("org.adaway.TEST_VPN_PERMISSION") else null
        }

        override fun requestPermissionNotification(context: Context) {
            // Record the request only; this is not a real notification or consent grant.
            notificationRequests++
        }

        override fun start(context: Context): Boolean {
            startCalls++
            return true
        }
    }

    private class RecordingContext(base: Context) : ContextWrapper(base) {
        val startedActivities = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            startedActivities.add(Intent(intent))
        }
    }
}
