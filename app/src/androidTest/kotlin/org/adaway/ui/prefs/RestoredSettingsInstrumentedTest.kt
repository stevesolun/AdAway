package org.adaway.ui.prefs

import android.content.Context
import androidx.preference.ListPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.R
import org.adaway.helper.PreferenceHelper
import org.adaway.testing.InstrumentedTestState
import org.adaway.util.Constants.PREFS_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoredSettingsInstrumentedTest {
    @Test
    fun settingsRepairOnlyWrongTypesBeforeInflationAndRecreation() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        InstrumentedTestState.resetForPassiveRootUi(app, "seed restored settings")
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val telemetry = app.getString(R.string.pref_enable_telemetry_key)
        val exclusions = app.getString(R.string.pref_vpn_excluded_system_apps_key)
        val monitor = app.getString(R.string.pref_vpn_watchdog_enabled_key)
        try {
            prefs.edit().putString(telemetry, "true").putInt(exclusions, 1)
                .putBoolean(monitor, true).putString("unrelated", "preserved").apply()
            ActivityScenario.launch(PrefsActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    val fragments = activity.supportFragmentManager
                    fragments.executePendingTransactions()
                    val main = fragments.findFragmentById(android.R.id.content) as PrefsMainFragment
                    assertFalse(requireNotNull(main.findPreference<SwitchPreferenceCompat>(telemetry)).isChecked)
                    fragments.beginTransaction().replace(android.R.id.content, PrefsVpnFragment()).commitNow()
                }
                screen.recreate()
                screen.onActivity { activity ->
                    val vpn = activity.supportFragmentManager
                        .findFragmentById(android.R.id.content) as PrefsVpnFragment
                    assertEquals("none", requireNotNull(vpn.findPreference<ListPreference>(exclusions)).value)
                    assertTrue(requireNotNull(vpn.findPreference<SwitchPreferenceCompat>(monitor)).isChecked)
                    assertFalse(PreferenceHelper.getTelemetryEnabled(activity))
                    assertEquals("preserved", prefs.getString("unrelated", null))
                }
            }
        } finally {
            InstrumentedTestState.resetForPassiveRootUi(app, "clear restored settings")
        }
    }
}
