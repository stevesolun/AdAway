package org.adaway.ui.hosts

import android.content.Context
import org.adaway.db.entity.HostsSource

/**
 * Actions for the sources displayed by [HostsSourcesFragment].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
interface HostsSourcesViewCallback {
    fun getContext(): Context?

    fun setEnabled(source: HostsSource, enabled: Boolean)

    fun setGroupEnabled(sourceIds: List<Int>, enabled: Boolean)

    fun updateSource(source: HostsSource)

    fun updateAllSources()

    /** Open the add-source options from the empty Custom category. */
    fun requestAddCustomSource()

    fun edit(source: HostsSource)
}
