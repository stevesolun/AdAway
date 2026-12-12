package org.adaway.model.source

import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.Observer
import org.adaway.R
import org.adaway.model.error.HostError
import org.adaway.model.error.HostErrorException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.ArrayDeque

class SourceUpdateCheckRotationTest {
    @Before
    fun directDelivery() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
    }

    @After
    fun resetDelivery() = ArchTaskExecutor.getInstance().setDelegate(null)

    @Test
    fun observersReplacedBetweenIoAndPublicationSeeOnlyTheCurrentCheckAndResult() {
        val main = ArrayDeque<Runnable>()
        var scans = 0
        val check = SourceUpdateCheck(
            check = {
                when (++scans) {
                    1 -> throw HostErrorException(HostError.NO_CONNECTION)
                    2 -> false
                    else -> true
                }
            },
            worker = Runnable::run,
            mainThread = main::addLast,
        )
        val results = listOf(
            R.string.error_no_connection_message,
            R.string.status_no_update_found,
            R.string.status_update_available,
        )
        for ((index, expected) in results.withIndex()) {
            val oldRevision = check.getMessageRevision()
            check.start()
            val messages = mutableListOf<Int?>()
            val replacement = Observer<Int?> { messages.add(it) }
            check.getMessage().observeForever(replacement)
            try {
                check.start()
                assertEquals(1, main.size)
                main.removeFirst().run()
                check.retireOfflineResult(oldRevision)
                main.removeFirst().run()
                assertEquals(listOf(R.string.status_check, expected), messages)
                assertEquals(index + 1, scans)
            } finally {
                check.getMessage().removeObserver(replacement)
            }
        }
    }
}
