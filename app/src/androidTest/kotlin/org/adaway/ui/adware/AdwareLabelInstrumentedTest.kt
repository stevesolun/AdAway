package org.adaway.ui.adware

import android.content.res.Resources
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdwareLabelInstrumentedTest {
    @Test
    fun deniedInspectionIsNotACleanScanAndDoesNotHideOtherResults() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val pm = context.packageManager
        val result = AdwareLiveData(context).loadData(pm, inspect = { name, flags ->
            if (name == context.packageName) throw SecurityException()
            @Suppress("DEPRECATION")
            pm.getPackageInfo(name, flags)
        })
        assertTrue(result.incomplete)
        assertTrue(result.installs.any { it[AdwareInstall.PACKAGE_NAME_KEY] == instrumentation.context.packageName })
    }

    @Test
    fun failedLabelLookupKeepsTheDetectedFixtureAndItsUninstallTarget() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = instrumentation.context.packageName
        val context = instrumentation.targetContext
        val pm = context.packageManager
        val result = AdwareLiveData(context).loadData(pm) { app ->
            if (app.packageName == fixture) throw Resources.NotFoundException()
            pm.getApplicationLabel(app)
        }
        val match = result.installs.single { it[AdwareInstall.PACKAGE_NAME_KEY] == fixture }
        assertEquals(fixture, match[AdwareInstall.APPLICATION_NAME_KEY])
    }
}
