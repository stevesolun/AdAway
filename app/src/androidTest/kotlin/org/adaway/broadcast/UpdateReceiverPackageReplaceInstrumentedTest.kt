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
import android.content.Intent
import android.content.Intent.ACTION_MY_PACKAGE_REPLACED
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.adaway.R
import org.adaway.model.source.SourceUpdateService
import org.adaway.model.update.ApkUpdateService
import org.adaway.testing.InstrumentedTestState
import org.adaway.ui.hosts.FilterSetStore
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.util.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class UpdateReceiverPackageReplaceInstrumentedTest {
    private lateinit var context: Context
    private lateinit var workManager: WorkManager
    private lateinit var hostsUpdateWorkName: String
    private lateinit var apkUpdateWorkName: String

    @Before
    @Throws(Exception::class)
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        InstrumentedTestState.resetForPassiveRootUi(context, "set up package replace receiver")
        workManager = WorkManager.getInstance(context)
        hostsUpdateWorkName = getWorkName(SourceUpdateService::class.java)
        apkUpdateWorkName = getWorkName(ApkUpdateService::class.java)
        resetWorkManager()
    }

    @After
    @Throws(Exception::class)
    fun tearDown() {
        if (::context.isInitialized) {
            resetWorkManager()
            InstrumentedTestState.resetForPassiveRootUi(context, "tear down package replace receiver")
        }
    }

    @Test(timeout = 60_000)
    @Throws(Exception::class)
    fun packageReplacedRepairsConfiguredUpdateSchedules() {
        setBoolean(R.string.pref_update_check_hosts_daily_key, true)
        setBoolean(R.string.pref_update_check_app_daily_key, true)
        setBoolean(R.string.pref_update_only_on_wifi_key, true)
        FilterSetStore.setGlobalSchedule(context, FilterSetStore.SCHEDULE_DAILY, 2, 4, 30)

        resetWorkManager()
        assertNoActiveWork(hostsUpdateWorkName)
        assertNoActiveWork(apkUpdateWorkName)
        assertNoActiveWork(FilterSetUpdateService.WORK_NAME)

        UpdateReceiver().onReceive(context, Intent(ACTION_MY_PACKAGE_REPLACED))

        assertSingleActiveWork(hostsUpdateWorkName, NetworkType.UNMETERED)
        assertSingleActiveApkWork()
        assertSingleActiveWork(FilterSetUpdateService.WORK_NAME, NetworkType.UNMETERED)
    }

    @Throws(Exception::class)
    private fun resetWorkManager() {
        workManager.cancelAllWork().result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        workManager.pruneWork().result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun setBoolean(keyResId: Int, value: Boolean) {
        val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean(context.getString(keyResId), value).commit())
    }

    @Throws(Exception::class)
    private fun assertSingleActiveWork(workName: String, expectedNetworkType: NetworkType) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val work = activeWork(workName).singleOrNull()
            if (work != null && work.constraints.requiredNetworkType == expectedNetworkType) {
                assertTrue(work.constraints.requiresStorageNotLow())
                return
            }
            SystemClock.sleep(100L)
        }

        val active = activeWork(workName)
        assertEquals(1, active.size)
        assertEquals(expectedNetworkType, active.single().constraints.requiredNetworkType)
        assertTrue(active.single().constraints.requiresStorageNotLow())
    }

    @Throws(Exception::class)
    private fun assertSingleActiveApkWork() {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        val daily = TimeUnit.DAYS.toMillis(1)
        while (SystemClock.uptimeMillis() < deadline) {
            val work = activeWork(apkUpdateWorkName).singleOrNull()
            if (work?.periodicityInfo?.repeatIntervalMillis == daily) return
            SystemClock.sleep(100L)
        }

        val active = activeWork(apkUpdateWorkName)
        assertEquals(1, active.size)
        assertEquals(daily, active.single().periodicityInfo?.repeatIntervalMillis)
    }

    @Throws(Exception::class)
    private fun assertNoActiveWork(workName: String) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (activeWork(workName).isEmpty()) return
            SystemClock.sleep(100L)
        }
        assertEquals(0, activeWork(workName).size)
    }

    @Throws(Exception::class)
    private fun activeWork(workName: String): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(workName)
            .get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .filterNot { it.state.isFinished }

    @Throws(Exception::class)
    private fun getWorkName(serviceClass: Class<*>): String {
        val field = serviceClass.getDeclaredField("WORK_NAME")
        field.isAccessible = true
        return field.get(null) as String
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val TIMEOUT_SECONDS = 10L
    }
}
