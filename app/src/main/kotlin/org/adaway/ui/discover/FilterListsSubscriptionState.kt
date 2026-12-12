package org.adaway.ui.discover

import org.adaway.model.source.FilterListCompatibility
import org.adaway.model.source.FilterListsDirectoryApi.ListSummary

internal object FilterListsSubscriptionState {
    const val NONE = 0
    const val PARTIAL = 1
    const val ALL = 2

    fun interface UrlResolver {
        fun getUrl(id: Int): String?
    }

    @JvmStatic
    fun resolve(summaries: List<ListSummary>, urlResolver: UrlResolver, existingUrls: Set<String>): Int {
        var hasSubscribed = false
        var hasUnsubscribed = false
        for (summary in summaries) {
            if (!isCompatible(summary.syntaxIds)) continue

            val url = urlResolver.getUrl(summary.id)
            if (!url.isNullOrEmpty() && url in existingUrls) {
                hasSubscribed = true
            } else {
                hasUnsubscribed = true
            }
        }
        return when {
            !hasSubscribed -> NONE
            hasUnsubscribed -> PARTIAL
            else -> ALL
        }
    }

    @JvmStatic
    fun isCompatible(syntaxIds: IntArray?): Boolean = FilterListCompatibility.isBulkSafe(syntaxIds)
}
