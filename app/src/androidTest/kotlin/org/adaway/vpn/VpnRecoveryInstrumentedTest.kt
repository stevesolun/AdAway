package org.adaway.vpn

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import org.adaway.broadcast.Command
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.vpn.VpnServiceHeartbeat.Companion.RECOVERY_TOKEN
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class VpnRecoveryInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val method = PreferenceHelper.getAdBlockMethod(context)
    private val status = PreferenceHelper.getVpnServiceStatus(context)
    private val preferences = context.getSharedPreferences("vpn_recovery", Context.MODE_PRIVATE)
    private var touched = false

    @Before
    fun setUp() {
        assumeTrue(status == VpnStatus.STOPPED && VpnServiceControls.noActiveVpn(context))
        assumeTrue(!VpnServiceControls.isVpnServiceRunning(context))
        assumeTrue("Do not take over existing heartbeat work", noScheduledHeartbeat())
        touched = true
        // A connected device can immediately execute real periodic work once we simulate RUNNING.
        requireNotNull(VpnServiceHeartbeat.issueRecoveryToken(context))
        assertTrue("The recovery fixture must not schedule a worker", noScheduledHeartbeat())
        PreferenceHelper.setAbBlockMethod(context, VPN)
        PreferenceHelper.setVpnServiceStatus(context, VpnStatus.RUNNING)
    }

    private fun noScheduledHeartbeat(): Boolean = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork("vpnHeartbeat").get(5, TimeUnit.SECONDS).all { it.state.isFinished }

    @After
    fun tearDown() {
        if (!touched) return
        VpnServiceHeartbeat.stop(context)
        PreferenceHelper.setVpnServiceStatus(context, status)
        PreferenceHelper.setAbBlockMethod(context, method)
    }

    @Test
    fun delayedHeartbeatAndAlreadyDispatchedStartCannotUndoUpgradePause() {
        val token = requireNotNull(preferences.getString(RECOVERY_TOKEN, null))
        assertTrue(VpnServiceHeartbeat.canRecover(context, token))
        val worker = TestListenableWorkerBuilder.from(context, VpnServiceHeartbeat::class.java)
            .setInputData(Data.Builder().putString(RECOVERY_TOKEN, token).build()).build()
        val intent = Intent(context, VpnService::class.java).putExtra(RECOVERY_TOKEN, token)
        Command.START.appendToIntent(intent)

        VpnUpgradeNotice.onPackageReplaced(context)
        assertEquals(VpnStatus.PAUSED_AFTER_UPGRADE, PreferenceHelper.getVpnServiceStatus(context))
        assertEquals(Result.success(), worker.doWork())
        assertFalse(VpnServiceHeartbeat.canRecover(context, token))
        awaitRejectedStart { requireNotNull(context.startForegroundService(intent)) }
        assertEquals(VpnStatus.PAUSED_AFTER_UPGRADE, PreferenceHelper.getVpnServiceStatus(context))
    }

    @Test
    fun delayedReconfigurationDoesNotResumeAStoppedSession() {
        VpnServiceHeartbeat.stop(context)
        PreferenceHelper.setVpnServiceStatus(context, VpnStatus.STOPPED)
        awaitRejectedStart { assertTrue(VpnServiceControls.restart(context)) }
        assertEquals(VpnStatus.STOPPED, PreferenceHelper.getVpnServiceStatus(context))
        assertFalse(preferences.contains(RECOVERY_TOKEN))
    }

    private fun awaitRejectedStart(dispatch: () -> Unit) {
        // Absence before the system has delivered the intent is not evidence of rejection.
        val destroyed = CountDownLatch(1)
        val started = CountDownLatch(1)
        val events = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (message == "Destroyed VPN service.") destroyed.countDown()
                if (message == "startVpn() called") started.countDown()
            }
        }
        Timber.plant(events)
        try {
            dispatch()
            assertTrue("Service did not retire after delivery", destroyed.await(8, TimeUnit.SECONDS))
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals("Delayed command attempted to create a tunnel", 1L, started.count)
            assertFalse(VpnServiceControls.isVpnServiceRunning(context))
        } finally {
            Timber.uproot(events)
            if (VpnServiceControls.isVpnServiceRunning(context)) VpnServiceControls.stop(context)
        }
    }

    @Test
    fun disabledBootRetiresOnlyTheObsoleteSessionAndPreservesAManualStart() {
        val token = requireNotNull(preferences.getString(RECOVERY_TOKEN, null))
        val (version, _, id) = token.split(':')
        preferences.edit().putString(RECOVERY_TOKEN, "$version:-1:$id").apply()

        VpnServiceHeartbeat.retireObsoleteHeartbeat(context)
        assertFalse(preferences.contains(RECOVERY_TOKEN))

        val current = requireNotNull(VpnServiceHeartbeat.issueRecoveryToken(context))
        VpnServiceHeartbeat.retireObsoleteHeartbeat(context)
        assertTrue(VpnServiceHeartbeat.canRecover(context, current))
        assertEquals(VpnStatus.RUNNING, PreferenceHelper.getVpnServiceStatus(context))
    }

    @Test
    fun recoveryRequiresTheCurrentSessionBootAndAppVersion() {
        val first = requireNotNull(preferences.getString(RECOVERY_TOKEN, null))
        VpnServiceHeartbeat.stop(context)
        assertFalse(VpnServiceHeartbeat.canRecover(context, first))
        val current = requireNotNull(VpnServiceHeartbeat.issueRecoveryToken(context))
        assertTrue(noScheduledHeartbeat())
        assertFalse(VpnServiceHeartbeat.canRecover(context, first))
        assertTrue(VpnServiceHeartbeat.canRecover(context, current))
        val (version, boot, id) = current.split(':')
        for (stale in listOf("-1:$boot:$id", "$version:-1:$id")) {
            preferences.edit().putString(RECOVERY_TOKEN, stale).apply()
            assertFalse(VpnServiceHeartbeat.canRecover(context, stale))
        }
    }
}
