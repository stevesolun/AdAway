package org.adaway.helper

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * Applies the user-selected theme to the application activity.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object ThemeHelper {
    @JvmStatic
    fun applyTheme(context: Context) {
        AppCompatDelegate.setDefaultNightMode(PreferenceHelper.getDarkThemeMode(context))
    }
}
