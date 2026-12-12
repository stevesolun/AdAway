package org.adaway.ui.update

import android.content.Context
import org.adaway.R

/**
 * A finished download, not a confirmed installation.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class CompleteDownloadStatus : DownloadStatus {
    override fun getProgress(): Int = 100

    override fun format(context: Context): String = context.getString(R.string.update_downloaded_label)
}
