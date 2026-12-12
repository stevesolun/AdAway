package org.adaway.model.update

import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotSame
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS

/** Wait for the real executor and its main-thread handoff, including nonterminal probes. */
internal class ApkWorkProbe {
    private val tasks = ConcurrentLinkedQueue<FutureTask<Unit>>()

    fun record(task: Runnable): Runnable = FutureTask {
        assertNotSame("APK work must run off main", Looper.getMainLooper(), Looper.myLooper())
        task.run()
    }.also { tasks.add(it) }

    fun awaitIdle() {
        while (true) {
            val task = tasks.poll() ?: break
            task.get(10, SECONDS)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
}
