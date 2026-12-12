package org.adaway.ui.more

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.adaway.R
import org.adaway.testing.InstrumentedTestState
import org.adaway.ui.about.AboutActivity
import org.adaway.ui.adware.AdwareFragment
import org.adaway.ui.domainchecker.DomainCheckerFragment
import org.adaway.ui.home.HomeActivity
import org.adaway.ui.home.HomeFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MoreNavigationInstrumentedTest {
    @Test
    fun switchingTabsDropsTheScannerEntryAndAllowsReopeningIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        InstrumentedTestState.resetForPassiveRootUi(context, "set up scanner navigation")
        try {
            ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val nav = requireNotNull(activity.findViewById<BottomNavigationView>(R.id.bottom_navigation))
                    val manager = activity.supportFragmentManager
                    fun current() = manager.findFragmentById(R.id.nav_fragment_container)
                    repeat(2) {
                        nav.selectedItemId = R.id.nav_more
                        manager.executePendingTransactions()
                        val more = requireNotNull(current()) as MoreFragment
                        val row = requireNotNull(more.requireView().findViewById<View>(R.id.more_row_adware_scanner))
                        row.performClick()
                        row.performClick()
                        manager.executePendingTransactions()
                        assertTrue(current() is AdwareFragment)
                        assertEquals(1, manager.backStackEntryCount)
                        nav.selectedItemId = R.id.nav_home
                        manager.executePendingTransactions()
                        assertTrue(current() is HomeFragment)
                        assertEquals(0, manager.backStackEntryCount)
                    }
                }
            }
        } finally {
            InstrumentedTestState.resetForPassiveRootUi(context, "tear down scanner navigation")
        }
    }

    @Test
    fun doubleTapAddsOneEntryAndReturningToMoreAllowsNavigationAgain() {
        // Use a passive fragment host without Home's startup checks or tab back handling.
        ActivityScenario.launch(AboutActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val container = R.id.nav_fragment_container
                activity.setContentView(FrameLayout(activity).apply { id = container })
                val manager = activity.supportFragmentManager
                val more = MoreFragment()
                manager.beginTransaction().replace(container, more).commitNow()

                repeat(2) {
                    val row = requireNotNull(more.requireView().findViewById<View>(R.id.domainCheckerCard))
                    row.performClick()
                    row.performClick()
                    manager.executePendingTransactions()
                    assertEquals(1, manager.backStackEntryCount)
                    assertTrue(manager.findFragmentById(container) is DomainCheckerFragment)
                    assertTrue(manager.popBackStackImmediate())
                    assertSame(more, manager.findFragmentById(container))
                }
            }
        }
    }
}
