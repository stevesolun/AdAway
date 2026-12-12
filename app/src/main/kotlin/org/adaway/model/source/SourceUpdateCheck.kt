package org.adaway.model.source

import androidx.annotation.UiThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.R
import org.adaway.model.error.HostErrorException
import timber.log.Timber
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

internal class SourceUpdateCheck(
    private val check: Check,
    private val worker: Executor,
    private val mainThread: Executor,
) {
    fun interface Check {
        @Throws(HostErrorException::class)
        fun run(): Boolean
    }

    private val message = MutableLiveData<Int?>()

    // Written only on the UI thread; a retrieval worker snapshots it before doing I/O.
    @Volatile
    private var messageRevision = 0L

    fun getMessage(): LiveData<Int?> = message

    fun getMessageRevision(): Long = messageRevision

    fun retireOfflineResult(priorRevision: Long) {
        mainThread.execute {
            if (messageRevision == priorRevision && message.value == R.string.error_no_connection_message) {
                dismiss()
            }
        }
    }

    @UiThread
    private fun publish(result: Int?) {
        messageRevision++
        message.value = result
    }

    @UiThread
    fun dismiss() {
        if (message.value != R.string.status_check) publish(null)
    }

    @UiThread
    fun start() {
        if (message.value == R.string.status_check) return
        publish(R.string.status_check)
        try {
            worker.execute {
                val result = try {
                    if (check.run()) R.string.status_update_available else R.string.status_no_update_found
                } catch (error: HostErrorException) {
                    error.getError().getMessageKey()
                } catch (error: RuntimeException) {
                    Timber.w(error, "Could not complete the manual source update check.")
                    R.string.status_source_check_failed
                }
                mainThread.execute { publish(result) }
            }
        } catch (error: RejectedExecutionException) {
            Timber.w(error, "Could not schedule the manual source update check.")
            publish(R.string.status_source_check_failed)
        }
    }
}
