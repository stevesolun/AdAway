package org.adaway.model.source

/** Shared operation state for filter update/import flows. */
class FilterOperationState private constructor(
    @JvmField val kind: Kind,
    @JvmField val phase: Phase,
    totalSources: Int,
    checkedCount: Int,
    downloadedCount: Int,
    parsedCount: Int,
    overallPercent: Int,
    parsedHostCount: Long,
    @JvmField val currentLabel: String?,
    @JvmField val schedulerTaskName: String?,
    startedElapsedMs: Long,
    emittedElapsedMs: Long,
    @JvmField val paused: Boolean,
    @JvmField val stopped: Boolean,
) {
    enum class Kind { IDLE, SOURCE_UPDATE }

    enum class Phase { IDLE, CHECK, DOWNLOAD, PARSE, FINALIZE, STOPPED, COMPLETE }

    @JvmField val totalSources = totalSources.coerceAtLeast(0)
    @JvmField val checkedCount = checkedCount.coerceAtLeast(0)
    @JvmField val downloadedCount = downloadedCount.coerceAtLeast(0)
    @JvmField val parsedCount = parsedCount.coerceAtLeast(0)
    @JvmField val overallPercent = overallPercent.coerceIn(0, 100)
    @JvmField val parsedHostCount = parsedHostCount.coerceAtLeast(0L)
    @JvmField val startedElapsedMs = startedElapsedMs.coerceAtLeast(0L)
    @JvmField val emittedElapsedMs = emittedElapsedMs.coerceAtLeast(0L)

    companion object {
        @JvmStatic
        fun idle() = FilterOperationState(
            Kind.IDLE, Phase.IDLE, 0, 0, 0, 0, 0, 0L, null, null, 0L, 0L, false, false,
        )

        @JvmStatic
        fun fromMultiPhaseProgress(
            progress: SourceModel.MultiPhaseProgress,
            startedElapsedMs: Long,
            emittedElapsedMs: Long,
        ): FilterOperationState {
            if (progress.totalToCheck <= 0) return idle()

            val phase = when {
                progress.isStopped -> Phase.STOPPED
                progress.isFinalizing -> Phase.FINALIZE
                progress.isComplete -> Phase.COMPLETE
                progress.getCheckPercent() < 100 -> Phase.CHECK
                progress.getDownloadPercent() < 100 -> Phase.DOWNLOAD
                // Failed and unchanged sources also fill parse slots. Only publication can complete.
                else -> Phase.PARSE
            }
            return FilterOperationState(
                Kind.SOURCE_UPDATE,
                phase,
                progress.totalToCheck,
                progress.checkedCount,
                progress.downloadedCount,
                progress.parsedCount,
                progress.getOverallPercent(),
                progress.parsedHostCount,
                progress.currentLabel,
                progress.schedulerTaskName,
                startedElapsedMs,
                emittedElapsedMs,
                progress.isPaused,
                progress.isStopped,
            )
        }
    }
}
