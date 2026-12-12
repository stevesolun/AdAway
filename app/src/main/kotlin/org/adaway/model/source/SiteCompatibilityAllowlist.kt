package org.adaway.model.source

import android.content.Context
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.adaway.util.AppExecutors
import java.util.Collections

/** First-party site infrastructure that common regional lists can over-block at DNS level. */
object SiteCompatibilityAllowlist {
    @JvmField
    val REQUIRED_DOMAINS: List<String> = Collections.unmodifiableList(
        listOf(
            "ynet.co.il",
            "www.ynet.co.il",
            "images1.ynet.co.il",
            "pplus.ynet.co.il",
            "premium.ynet.co.il",
            "projects.ynet.co.il",
            "weather.ynet.co.il",
            "z.ynet.co.il",
            "www.mynet.co.il",
            "www.ynetnews.com",
            "www.vesty.co.il",
            "yit.co.il",
            "ynet-pic1.yit.co.il",
            "vod-hls.ynethd.com",
            "vod-progressive.ynethd.com",
        )
    )

    @JvmStatic
    fun ensureAllowlist(context: Context) {
        val appContext = context.applicationContext
        AppExecutors.getInstance().diskIO().execute { ensureAllowlistSync(appContext) }
    }

    /** Returns true only when the caller needs to refresh runtime entries. */
    @JvmStatic
    fun ensureAllowlistSync(context: Context): Boolean {
        val appContext = context.applicationContext
        val database = AppDatabase.getInstance(appContext)
        ensureUserSource(appContext, database)
        val dao = database.hostsListItemDao()
        val existing = dao.getUserList()
        var inserted = false
        for (domain in REQUIRED_DOMAINS) {
            if (!isAlreadyPresent(domain, existing)) {
                dao.insert(buildItem(domain))
                inserted = true
            }
        }
        return inserted
    }

    private fun ensureUserSource(context: Context, database: AppDatabase) {
        val sources = database.hostsSourceDao()
        if (sources.getById(HostsSource.USER_SOURCE_ID).isPresent) return
        val userSource = HostsSource().apply {
            label = context.getString(R.string.hosts_user_source)
            id = HostsSource.USER_SOURCE_ID
            url = HostsSource.USER_SOURCE_URL
            isAllowEnabled = true
            isRedirectEnabled = true
        }
        sources.insert(userSource)
    }

    @JvmStatic
    @JvmName("buildItem")
    internal fun buildItem(domain: String): HostListItem = HostListItem().apply {
        host = domain
        type = ListType.ALLOWED
        kind = RuleKind.EXACT
        sourceId = HostsSource.USER_SOURCE_ID
        isEnabled = true
        generation = 0
    }

    // An existing block, redirect or disabled rule is also an explicit user choice.
    @JvmStatic
    @JvmName("isAlreadyPresent")
    internal fun isAlreadyPresent(domain: String, existing: List<HostListItem>): Boolean =
        existing.any { it.host == domain }
}
