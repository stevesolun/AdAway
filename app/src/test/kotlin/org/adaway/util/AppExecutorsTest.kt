package org.adaway.util

import org.junit.Assert.assertEquals
import org.junit.Test

class AppExecutorsTest {
    @Test
    fun adaptiveLimitsAreAvailableWithoutCreatingTheMainLooperExecutor() {
        val runtime = Runtime.getRuntime()
        val cores = runtime.availableProcessors()
        assertEquals(maxOf(32, minOf(cores * 8, 64)), AppExecutors.getCheckParallelism())
        assertEquals(maxOf(12, minOf(cores * 4, 32)), AppExecutors.getDownloadParallelism())

        val heapMb = runtime.maxMemory() / (1024 * 1024)
        val expectedParsers = when {
            heapMb < 128 -> 2
            heapMb < 256 -> 4
            heapMb < 512 -> 6
            else -> 8
        }
        assertEquals(expectedParsers, AppExecutors.getParseParallelism())
    }
}
