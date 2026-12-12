package org.adaway.ui.hosts

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.adaway.R
import org.adaway.helper.ThemeHelper

/**
 * Standalone activity for the hosts sources list.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class HostsSourcesActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, HostsSourcesFragment())
                .commit()
        }
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setTitle(R.string.hosts_title)
        }
    }
}
