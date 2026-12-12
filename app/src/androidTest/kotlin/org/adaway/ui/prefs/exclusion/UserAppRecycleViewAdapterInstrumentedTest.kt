package org.adaway.ui.prefs.exclusion

import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.R
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UserAppRecycleViewAdapterInstrumentedTest {
    @Test
    fun rebindingSameLabelWithOppositeSelectionDoesNotWriteToEitherPackage() {
        val apps = arrayOf(
            UserApp("VPN exclusion QA", "org.example.first", null, false),
            UserApp("VPN exclusion QA", "org.example.second", null, true),
        )
        val controller = object : ExcludedAppController {
            override fun getUserApplications() = apps

            override fun excludeApplications(vararg applications: UserApp) {
                fail("Binding must not exclude a package")
            }

            override fun includeApplications(vararg applications: UserApp) {
                fail("Binding must not include a package")
            }
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = ContextThemeWrapper(
                ApplicationProvider.getApplicationContext(),
                R.style.Theme_AdAway,
            )
            val adapter = UserAppRecycleViewAdapter(controller)
            val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
            for (position in listOf(0, 1, 0)) {
                adapter.onBindViewHolder(holder, position)
                val app = apps[position]
                assertEquals(app.packageName, holder.binding.packageTextView.text.toString())
                assertEquals(app.excluded, holder.binding.excludedSwitch.isChecked)
            }
        }
    }
}
