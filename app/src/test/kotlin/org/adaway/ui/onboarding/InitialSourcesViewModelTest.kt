package org.adaway.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

class InitialSourcesViewModelTest {
    private val direct = Executor { it.run() }

    @Test
    fun failingStartCallbackReleasesBusyWithoutSchedulingWork() {
        val events = mutableListOf<String>()
        val failure = IllegalStateException("start failed")
        val thrown = assertThrows(IllegalStateException::class.java) {
            InitialSourcesViewModel().initialize(
                { events.add("scheduled") }, direct, { true }, { events.add("update") },
                { events.add("started"); throw failure },
                { events.add("finished") },
            )
        }
        assertSame(failure, thrown)
        assertEquals(listOf("started", "finished"), events)
    }

    @Test
    fun rejectedDiskWorkFinishesOnceAndDoesNotRetryOnRecreation() {
        val model = InitialSourcesViewModel()
        val events = mutableListOf<String>()
        val rejecting = Executor { throw RejectedExecutionException() }
        assertThrows(RejectedExecutionException::class.java) {
            model.initialize(
                rejecting, direct, { true }, { events.add("update") },
                { events.add("started") }, { events.add("finished") },
            )
        }
        model.initialize(direct, direct, { true }, { events.add("retry") })
        assertEquals(listOf("started", "finished"), events)
    }
}
