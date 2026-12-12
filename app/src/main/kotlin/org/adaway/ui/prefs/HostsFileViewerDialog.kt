package org.adaway.ui.prefs

import android.app.Dialog
import android.os.Bundle
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.adaway.R
import org.adaway.util.AppExecutors
import org.adaway.util.Constants.ANDROID_SYSTEM_ETC_HOSTS
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException

/** Internal viewer: no external intent, URI grant, root command, or write-back. */
open class HostsFileViewerDialog : DialogFragment() {
    private var mStatus: TextView? = null
    private var mContent: TextView? = null
    private var mLoadTask: FutureTask<Unit>? = null
    private var mGeneration = 0

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val view = layoutInflater.inflate(R.layout.hosts_file_viewer, null)
        mStatus = view.findViewById(R.id.hosts_viewer_status)
        mContent = view.findViewById(R.id.hosts_viewer_content)
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.hosts_viewer_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .create()
    }

    override fun onStart() {
        super.onStart()
        val generation = ++mGeneration
        mStatus?.setText(R.string.hosts_viewer_loading)
        mContent?.text = ""
        val executors = AppExecutors.getInstance()
        val task = FutureTask<Unit> {
            val snapshot = try {
                readSnapshot()
            } catch (exception: IOException) {
                Timber.w(exception, "Unable to read hosts preview.")
                null
            } catch (exception: SecurityException) {
                Timber.w(exception, "Unable to read hosts preview.")
                null
            }
            executors.mainThread().execute { showSnapshot(generation, snapshot) }
        }
        mLoadTask = task
        try {
            executors.diskIO().execute(task)
        } catch (exception: RejectedExecutionException) {
            Timber.w(exception, "Unable to schedule hosts preview.")
            showSnapshot(generation, null)
        }
    }

    @Throws(IOException::class)
    protected open fun readSnapshot(): HostsFileSnapshot {
        val hosts = File(ANDROID_SYSTEM_ETC_HOSTS)
        if (!hosts.isFile) throw IOException("Hosts path is not a readable regular file.")
        return HostsFileSnapshot.read(FileInputStream(hosts))
    }

    private fun showSnapshot(generation: Int, snapshot: HostsFileSnapshot?) {
        // A stopped/dismissed/recreated dialog must never receive an earlier read result.
        if (generation != mGeneration || mContent == null || dialog == null) return
        if (snapshot == null) {
            mStatus?.setText(R.string.hosts_viewer_error)
            mContent?.text = ""
            return
        }
        mStatus?.setText(
            if (snapshot.mTruncated) R.string.hosts_viewer_truncated else R.string.hosts_viewer_complete,
        )
        mContent?.text = snapshot.mText
    }

    override fun onStop() {
        ++mGeneration
        mLoadTask?.cancel(true)
        mLoadTask = null
        super.onStop()
    }

    override fun onDestroyView() {
        mStatus = null
        mContent = null
        super.onDestroyView()
    }

    companion object {
        internal const val TAG = "hosts-file-viewer"
    }
}
