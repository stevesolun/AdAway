package org.adaway.model.source

import android.content.Context
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.util.AppExecutors
import java.util.Collections

/**
 * Seeds the user's WhatsApp and Telegram protection without replacing existing entries.
 * HostEntryDao expands wildcard entries during sync.
 */
object WaTgSafetyAllowlist {
    @JvmField
    val REQUIRED_DOMAINS: List<String> = Collections.unmodifiableList(
        listOf(
            "*.whatsapp.com",
            "*.whatsapp.net",
            "*.fbcdn.net",
            "*.facebook.com",
            "wa.me",
            "*.wa.me",
            "telegram.org",
            "*.telegram.org",
            "telegram.me",
            "*.telegram.me",
            "t.me",
            "*.t.me",
        )
    )

    @JvmStatic
    fun ensureAllowlist(context: Context) {
        val appContext = context.applicationContext
        AppExecutors.getInstance().diskIO().execute { seed(appContext) }
    }

    /** Called from diskIO when the entries must be present before returning. */
    @JvmStatic
    fun ensureAllowlistSync(context: Context) {
        seed(context.applicationContext)
    }

    private fun seed(appContext: Context) {
        val dao = AppDatabase.getInstance(appContext).hostsListItemDao()
        val existing = dao.getUserList()
        for (domain in REQUIRED_DOMAINS) {
            if (!isAlreadyPresent(domain, existing)) dao.insert(buildItem(domain))
        }
    }

    @JvmStatic
    @JvmName("buildItem")
    internal fun buildItem(domain: String): HostListItem = HostListItem().apply {
        host = domain
        type = ListType.ALLOWED
        sourceId = HostsSource.USER_SOURCE_ID
        isEnabled = true
        generation = 0
    }

    @JvmStatic
    @JvmName("isAlreadyPresent")
    internal fun isAlreadyPresent(domain: String, existing: List<HostListItem>): Boolean =
        existing.any { it.host == domain }
}
