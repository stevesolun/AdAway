package org.adaway.model.source

import org.adaway.db.entity.HostsSource
import org.adaway.model.error.HostErrorException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.function.Supplier

class SourceModelContractTest {
    @Test
    fun javaUpdateOverridesCanStillThrowHostErrorException() {
        val model = SourceModel::class.java
        assertFalse(Modifier.isFinal(model.modifiers))
        for (method in listOf(
            model.getMethod("runSourceMutation", Supplier::class.java),
            model.getMethod("checkForUpdate"),
            model.getMethod("retrieveHostsSources"),
            model.getMethod("checkAndRetrieveHostsSources"),
            model.getMethod("retrieveHostsSourcesWithReceipt"),
            model.getMethod("retrieveHostsSource", Integer.TYPE),
            model.getMethod("retrieveHostsSourceWithReceipt", Integer.TYPE),
            model.getMethod("retrieveHostsSources", List::class.java)
        )) {
            assertFalse(method.toString(), Modifier.isFinal(method.modifiers))
            assertEquals(method.toString(), listOf(HostErrorException::class.java), method.exceptionTypes.toList())
        }
    }

    @Test
    fun failedOrRedirectEnabledSourcesBypassBothValidatorsEvenWhenFresh() {
        val fetched = ZonedDateTime.now(ZoneOffset.UTC).minusDays(1)
        val source = HostsSource().apply {
            setUrl("https://lists.example/hosts")
            setLocalModificationDate(fetched)
            setOnlineModificationDate(fetched.minusHours(1))
            setEntityTag("W/\"revision\"")
        }

        source.setLastDownloadError("HTTP 500")
        assertUnconditionalRequest(source)
        source.setLastDownloadError(null)
        source.setRedirectEnabled(true)
        assertUnconditionalRequest(source)

        source.setRedirectEnabled(false)
        val retry = SourceModel.getRequestFor(source).build()
        assertFalse(retry.cacheControl.noCache)
        assertEquals(source.getEntityTag(), retry.header("If-None-Match"))
    }

    private fun assertUnconditionalRequest(source: HostsSource) {
        val request = SourceModel.getRequestFor(source).build()
        assertTrue(request.cacheControl.noCache)
        assertNull(request.header("If-None-Match"))
        assertNull(request.header("If-Modified-Since"))
    }

    @Test
    fun growingQueuesPreserveDisplayedProgressButRawFractionsUseCurrentCounts() {
        val builder = SourceModel.MultiPhaseProgressBuilder()
        builder.setTotalToCheck(3)
        builder.incrementChecked()
        repeat(2) { builder.incrementTotalToDownload() }
        builder.incrementDownloaded()
        builder.setTotalToParse(2)
        builder.incrementParsed()
        val initial = builder.build()
        assertEquals(33, initial.getCheckPercent())
        assertEquals(45.0, initial.getOverallPercentDouble(), 0.0001)
        assertEquals(3333, initial.toLegacyProgress().basisPoints)

        repeat(2) { builder.incrementTotalToDownload() }
        builder.setTotalToParse(4)
        builder.setTotalToParse(1)
        val expanded = builder.build()
        assertEquals(3, expanded.downloadQueued)
        assertEquals(3, expanded.parseQueued)
        assertEquals(50, expanded.getDownloadPercent())
        assertEquals(50, expanded.getParsePercent())
        assertEquals(initial.getOverallPercent(), expanded.getOverallPercent())
        assertEquals(25.0, expanded.getDownloadPercentDouble(), 0.0001)
        assertEquals(25.0, expanded.getParsePercentDouble(), 0.0001)
        assertEquals(27.5, expanded.getOverallPercentDouble(), 0.0001)
    }

    @Test
    fun exhaustedParseSlotsDoNotAnnounceSuccessBeforePublication() {
        val builder = SourceModel.MultiPhaseProgressBuilder()
        fun phase() = FilterOperationState.fromMultiPhaseProgress(builder.build(), 10L, 20L).phase
        builder.setTotalToCheck(1)
        builder.incrementTotalToDownload()
        builder.setTotalToParse(1)
        builder.incrementChecked()
        builder.incrementDownloaded()
        builder.incrementParsed()

        assertEquals(100, builder.build().getOverallPercent())
        assertEquals(FilterOperationState.Phase.PARSE, phase())
        builder.setFinalizing(true)
        assertEquals(FilterOperationState.Phase.FINALIZE, phase())
        builder.setFinalizing(false)
        builder.setComplete(true)
        assertEquals(FilterOperationState.Phase.COMPLETE, phase())
    }

    @Test
    fun noParseWorkFinishesWithDownloadAndResetClearsTerminalState() {
        val builder = SourceModel.MultiPhaseProgressBuilder()
        builder.setTotalToCheck(1)
        builder.incrementChecked()
        builder.incrementTotalToDownload()
        assertTrue(builder.build().isActive())
        assertEquals(0, builder.build().getParsePercent())
        builder.incrementDownloaded()
        val finished = builder.build()
        assertEquals(100, finished.getParsePercent())
        assertEquals(100.0, finished.getParsePercentDouble(), 0.0)
        assertFalse(finished.isActive())

        builder.setComplete(true)
        builder.setSchedulerTaskName("Daily update")
        builder.setCurrentLabel("First")
        builder.addParsedHosts(Int.MAX_VALUE.toLong())
        builder.addParsedHosts(1L)
        assertTrue(builder.build().isActive())
        assertEquals(Int.MAX_VALUE.toLong() + 1L, builder.build().parsedHostCount)
        builder.reset()
        val idle = builder.build()
        assertFalse(idle.isActive())
        assertFalse(idle.isComplete)
        assertFalse(idle.toLegacyProgress().isActive())
        assertEquals(0L, idle.parsedHostCount)
        assertEquals(0, idle.getOverallPercent())
        assertNull(idle.currentLabel)
        assertNull(idle.schedulerTaskName)
    }
}
