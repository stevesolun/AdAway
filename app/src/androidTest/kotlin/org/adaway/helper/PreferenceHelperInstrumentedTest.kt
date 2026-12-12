package org.adaway.helper

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.R
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.startupLocales
import org.adaway.util.Constants.PREFS_NAME
import org.adaway.vpn.VpnStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PreferenceHelperInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val file = "prefs-test-" + UUID.randomUUID()
    private val prefs = app.getSharedPreferences(file, Context.MODE_PRIVATE)
    private val context = withPreferences(prefs)

    private fun withPreferences(store: SharedPreferences?) = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? {
            assertEquals(PREFS_NAME, name)
            assertEquals(Context.MODE_PRIVATE, mode)
            return store
        }
    }

    @After
    fun cleanUp() {
        // Flush queued apply() calls before deleting the test file.
        prefs.edit().clear().commit()
        app.deleteSharedPreferences(file)
    }

    @Test
    fun nullStringsAndStringSetsUseTheSameDefaultsAsMissingKeys() {
        val legacy = withPreferences(object : SharedPreferences by prefs {
            override fun getString(key: String?, defValue: String?): String? = null
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = null
        })
        for (source in listOf(context, legacy, withPreferences(null))) {
            assertEquals(AppCompatDelegate.MODE_NIGHT_YES, PreferenceHelper.getDarkThemeMode(source))
            assertEquals(
                app.getString(R.string.pref_redirection_ipv4_def),
                PreferenceHelper.getRedirectionIpv4(source),
            )
            assertEquals(
                app.getString(R.string.pref_redirection_ipv6_def),
                PreferenceHelper.getRedirectionIpv6(source),
            )
            assertEquals("none", PreferenceHelper.getVpnExcludedSystemApps(source))
            assertTrue(PreferenceHelper.getVpnExcludedApps(source).isEmpty())
            assertFalse(PreferenceHelper.getTelemetryEnabled(source))
            assertTrue(PreferenceHelper.getDisplayTelemetryConsent(source))
            assertEquals(AdBlockMethod.UNDEFINED, PreferenceHelper.getAdBlockMethod(source))
            assertEquals(VpnStatus.STOPPED, PreferenceHelper.getVpnServiceStatus(source))
        }
    }

    @Test
    fun startupLocaleHonorsOnlyBooleanOverridesWithoutRepairingTheStore() {
        val key = app.getString(R.string.pref_force_english_key)
        assertEquals("", startupLocales(prefs).toLanguageTags())
        prefs.edit().putString(key, "true").apply()
        assertEquals("", startupLocales(prefs).toLanguageTags())
        assertEquals("true", prefs.getString(key, null))
        prefs.edit().putBoolean(key, true).apply()
        assertEquals("en", startupLocales(prefs).toLanguageTags())
        prefs.edit().putBoolean(key, false).apply()
        assertEquals("", startupLocales(prefs).toLanguageTags())
    }

    @Test
    fun wrongTypesFallBackWithoutRewritingTheStoreOrImplyingConsent() {
        prefs.edit()
            .putString(app.getString(R.string.pref_enable_telemetry_key), "true")
            .putInt(app.getString(R.string.pref_display_telemetry_consent_key), 0)
            .putString(app.getString(R.string.pref_ad_block_method_key), "2")
            .putBoolean(app.getString(R.string.pref_vpn_service_status_key), true)
            .putInt(app.getString(R.string.pref_vpn_excluded_system_apps_key), 1)
            .putString(app.getString(R.string.pref_vpn_excluded_user_apps_key), "old.package")
            .apply()
        val before = prefs.all
        assertFalse(PreferenceHelper.getTelemetryEnabled(context))
        assertTrue(PreferenceHelper.getDisplayTelemetryConsent(context))
        assertEquals(AdBlockMethod.UNDEFINED, PreferenceHelper.getAdBlockMethod(context))
        assertEquals(VpnStatus.STOPPED, PreferenceHelper.getVpnServiceStatus(context))
        assertEquals("none", PreferenceHelper.getVpnExcludedSystemApps(context))
        assertTrue(PreferenceHelper.getVpnExcludedApps(context).isEmpty())
        assertEquals(before, prefs.all)
    }

    @Test
    fun nullExclusionsRemoveOnlyTheUserSetAndConsentFlagsStayIndependent() {
        PreferenceHelper.setDisplayTelemetryConsent(context, false)
        assertFalse(PreferenceHelper.getTelemetryEnabled(context))
        PreferenceHelper.setTelemetryEnabled(context, true)
        assertFalse(PreferenceHelper.getDisplayTelemetryConsent(context))
        PreferenceHelper.setVpnExcludedApps(context, setOf("example.app"))
        assertEquals(setOf("example.app"), PreferenceHelper.getVpnExcludedApps(context))

        PreferenceHelper.setVpnExcludedApps(context, null)

        assertFalse(prefs.contains(app.getString(R.string.pref_vpn_excluded_user_apps_key)))
        assertTrue(PreferenceHelper.getVpnExcludedApps(context).isEmpty())
        assertTrue(PreferenceHelper.getTelemetryEnabled(context))
        assertFalse(PreferenceHelper.getDisplayTelemetryConsent(context))
    }
}
