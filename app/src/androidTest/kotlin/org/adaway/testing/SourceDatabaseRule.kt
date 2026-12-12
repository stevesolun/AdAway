package org.adaway.testing

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.model.source.SourceModel
import org.adaway.util.AppExecutors
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A full refresh can discard every disabled list's rules, not just the fixture's. */
class SourceDatabaseRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val app = ApplicationProvider.getApplicationContext<AdAwayApplication>()
            InstrumentedTestState.resetForPassiveRootUi(app, description.methodName)
            drainDisk()
            val singleton = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
            val source = AdAwayApplication::class.java.getDeclaredField("sourceModel").apply { isAccessible = true }
            val blocker = AdAwayApplication::class.java.getDeclaredField("adBlockModel").apply { isAccessible = true }
            val previousDb = singleton.get(null)
            val previousSource = source.get(app)
            val previousBlocker = blocker.get(app)
            val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
            try {
                db.openHelper.writableDatabase.execSQL(
                    "INSERT INTO hosts_meta (id, active_generation) VALUES (0, 0)"
                )
                db.hostsSourceDao().insert(HostsSource().apply {
                    id = HostsSource.USER_SOURCE_ID
                    url = HostsSource.USER_SOURCE_URL
                    label = "User"
                })
                singleton.set(null, db)
                source.set(app, SourceModel(app))
                blocker.set(app, null)
                try {
                    base.evaluate()
                } finally {
                    InstrumentedTestState.resetForPassiveRootUi(app, description.methodName + " cleanup")
                    drainDisk()
                }
            } finally {
                singleton.set(null, previousDb)
                source.set(app, previousSource)
                blocker.set(app, previousBlocker)
                db.close()
            }
        }
    }

    private fun drainDisk() {
        val drained = CountDownLatch(1)
        AppExecutors.getInstance().diskIO().execute { drained.countDown() }
        check(drained.await(15, TimeUnit.SECONDS)) { "Pending source writes did not drain" }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
}
