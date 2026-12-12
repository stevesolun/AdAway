package org.adaway.ui.lists

import android.view.View
import org.adaway.db.entity.HostListItem

/**
 * Row actions handled by [org.adaway.ui.lists.type.AbstractListFragment].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
interface ListsViewCallback {
    fun onToggleListItem(item: HostListItem, isChecked: Boolean)

    fun startAction(item: HostListItem, sourceView: View): Boolean

    fun copyHostToClipboard(item: HostListItem): Boolean
}
