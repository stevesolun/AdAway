package org.adaway.ui.lists

/**
 * Filter shared by the host lists.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class ListsFilter(
    @JvmField val sourcesIncluded: Boolean,
    @JvmField val query: String,
) {
    @JvmField
    val sqlQuery = "%${query.replace('*', '%').replace('?', '_')}%"

    open fun isEmpty(): Boolean = query.isEmpty()

    companion object {
        @JvmField
        val ALL = ListsFilter(true, "")
    }
}
