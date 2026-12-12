package org.adaway.ui.update

import android.content.Context

/**
 * Application update download status.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
interface DownloadStatus {
    fun getProgress(): Int

    fun format(context: Context): String
}
