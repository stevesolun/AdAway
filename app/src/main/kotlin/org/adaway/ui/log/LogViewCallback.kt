package org.adaway.ui.log

import org.adaway.db.entity.ListType

/**
 * Row actions provided by [LogActivity].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
interface LogViewCallback {
    fun addListItem(hostName: String, type: ListType)
    fun removeListItem(hostName: String, type: ListType)
    fun openHostInBrowser(hostName: String)
    fun copyHostToClipboard(hostName: String)
    fun getColor(colorId: Int): Int
}
