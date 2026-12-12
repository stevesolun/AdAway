package org.adaway.ui.about

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.adaway.BuildConfig
import org.adaway.R
import org.adaway.helper.ThemeHelper

/** Simple About screen with credits and attribution. */
open class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        setContentView(R.layout.about_activity)

        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setTitle(R.string.pref_about_title)
        }
        findViewById<TextView>(R.id.aboutVersion).text =
            getString(R.string.app_description_version, getString(R.string.app_description), BuildConfig.VERSION_NAME)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
