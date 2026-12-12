package org.adaway.ui.source

import android.content.Context
import org.adaway.ui.hosts.FilterSetStore.SCHEDULE_DAILY
import org.adaway.ui.hosts.FilterSetStore.ScheduleSnapshot
import org.adaway.ui.source.SourceScheduleStore.DueSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class SourceScheduleStoreTest {
    @Test
    fun legacyScheduleExposesJavaRecordAndKotlinAccessorsAndIncludesEditIdentity() {
        val url = "https://example.org/hosts"
        val snapshot = ScheduleSnapshot(SCHEDULE_DAILY, 1, 3, 0, 0L)
        val run = DueSchedule(url, snapshot, null)

        assertEquals(url, run.url())
        assertSame(snapshot, run.schedule())
        assertNull(run.editToken())
        assertEquals(url, run.javaClass.getMethod("url").invoke(run))
        assertSame(snapshot, run.javaClass.getMethod("schedule").invoke(run))
        assertNull(run.javaClass.getMethod("editToken").invoke(run))
        assertEquals(run, DueSchedule(url, snapshot, null))
        assertNotEquals(run, DueSchedule(url, snapshot, "replacement"))
    }

    @Test
    fun editorAndWorkerOperationsStillSynchronizeOnTheSameClass() {
        val store = SourceScheduleStore::class.java
        val context = Context::class.java
        val url = String::class.java
        val int = Integer.TYPE
        val long = java.lang.Long.TYPE
        for (method in listOf(
            store.getDeclaredMethod("save", context, url, int, int, int, int),
            store.getDeclaredMethod("due", context, url, long),
            store.getDeclaredMethod("complete", context, DueSchedule::class.java, long),
            store.getDeclaredMethod("clear", context, url),
        )) {
            assertTrue(method.name, Modifier.isStatic(method.modifiers))
            assertTrue(method.name, Modifier.isSynchronized(method.modifiers))
        }
    }
}
