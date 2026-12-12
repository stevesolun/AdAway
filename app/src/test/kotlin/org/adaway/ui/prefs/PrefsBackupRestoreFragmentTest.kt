package org.adaway.ui.prefs

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class PrefsBackupRestoreFragmentTest {
    @Test
    fun restoreAcceptsLegacyProvidersOnlyOnOlderPickers() {
        for (sdk in listOf(26, 27)) {
            assertArrayEquals(arrayOf("*/*"), PrefsBackupRestoreFragment.restoreMimeTypes(sdk))
        }
        assertArrayEquals(
            arrayOf("application/json", "application/octet-stream"),
            PrefsBackupRestoreFragment.restoreMimeTypes(28),
        )
        for (sdk in listOf(29, 36)) {
            assertArrayEquals(arrayOf("application/json"), PrefsBackupRestoreFragment.restoreMimeTypes(sdk))
        }
    }
}
