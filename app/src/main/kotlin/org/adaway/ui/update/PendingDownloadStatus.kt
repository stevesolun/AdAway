package org.adaway.ui.update

import android.content.Context
import android.text.format.Formatter
import org.adaway.R

/**
 * Application update download progress.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PendingDownloadStatus internal constructor(
    @JvmField val downloaded: Long,
    @JvmField val total: Long,
) : DownloadStatus {
    @JvmField val progress: Int = (downloaded * 100L / total).toInt()

    override fun getProgress(): Int = progress

    override fun format(context: Context): String = context.getString(
        R.string.update_progress_label,
        Formatter.formatFileSize(context, downloaded),
        Formatter.formatFileSize(context, total),
    )
}
