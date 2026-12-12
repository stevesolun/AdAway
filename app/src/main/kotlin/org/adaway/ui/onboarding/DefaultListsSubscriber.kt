package org.adaway.ui.onboarding

import android.content.Context
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostsSourceDao
import org.adaway.model.source.FilterListCatalog
import org.adaway.model.source.SiteCompatibilityAllowlist
import org.adaway.model.source.WaTgSafetyAllowlist

/** Synchronous first-run source preparation. Called on diskIO, never on the main thread. */
object DefaultListsSubscriber {
    /**
     * Subscribe defaults only if there are no external sources. Already-seeded sources
     * also need a download when they have no local modification date.
     */
    @JvmStatic
    fun prepareInitialSources(context: Context): Boolean {
        val applicationContext = context.applicationContext
        val hostsSourceDao = AppDatabase.getInstance(applicationContext).hostsSourceDao()
        return prepareInitialSources(hostsSourceDao) {
            WaTgSafetyAllowlist.ensureAllowlistSync(applicationContext)
            SiteCompatibilityAllowlist.ensureAllowlistSync(applicationContext)
        }
    }

    @JvmStatic
    @JvmName("prepareInitialSources")
    internal fun prepareInitialSources(hostsSourceDao: HostsSourceDao, ensureAllowlists: Runnable): Boolean {
        if (hostsSourceDao.getAll().isEmpty()) {
            val toInsert = FilterListCatalog.getDefaults().map { it.toHostsSource() }
            if (toInsert.isNotEmpty()) {
                hostsSourceDao.insertAll(toInsert)
                // Finish safety entries on diskIO before the download can start.
                ensureAllowlists.run()
            }
        }
        return hostsSourceDao.getEnabled().any { it.getLocalModificationDate() == null }
    }
}
