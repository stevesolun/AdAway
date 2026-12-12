package org.adaway.model.source

import org.adaway.db.entity.HostsSource
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.TreeMap

/** Tracks source configuration, excluding download and presentation metadata. */
class SourceApplyState @JvmOverloads constructor(
    appliedConfiguration: String?,
    uncertain: Boolean,
    downloadedWork: String? = null,
) {
    constructor() : this(null, false)

    private var currentConfiguration: String? = null
    private var appliedConfiguration = appliedConfiguration
    private var currentSources: Map<Int, String> = emptyMap()
    private var appliedSources: TreeMap<Int, String>? = null

    // Partial completions while we have a fingerprint but not its matching Room rows.
    // A null row records a removal, not an absent change.
    private val targetedChanges = TreeMap<Int, String?>()
    private var lastCompletedWork: String? = null
    private var download: Download? = null
    private var restoredDownloadWork = downloadedWork
    private var workObserved = false
    private var acknowledgementUncertain = uncertain

    // Only manual downloads carry rows. WorkManager supplies an immutable fingerprint instead.
    private class Download(
        val configuration: String,
        val sources: Map<Int, String>? = null,
        val sourceId: Int? = null,
    )

    fun getAppliedConfiguration(): String? = appliedConfiguration

    fun pendingCheckpoint(awaitingSelection: Boolean, running: Boolean): String? {
        if (running || isUncertainOnRestore() || (awaitingSelection && appliedConfiguration == null)) {
            return UNCONFIRMED
        }
        // Wait for Room before deciding a restored fingerprint is no longer needed.
        return if (awaitingSelection || currentConfiguration == null || isPending()) appliedConfiguration else null
    }

    fun isUncertainOnRestore(): Boolean =
        acknowledgementUncertain || targetedChanges.isNotEmpty() || download?.sources != null

    /** Restore only this worker's immutable output, not arbitrary historical success. */
    fun getDownloadedWorkToRestore(): String? = when {
        download?.sources != null -> null
        download != null -> lastCompletedWork
        else -> restoredDownloadWork
    }

    fun hasMatchingDownload(): Boolean = download?.configuration?.let { it == currentConfiguration } ?: false

    fun acknowledgeDownload(tunnelEstablished: Boolean): Boolean {
        val receipt = download ?: return false
        if (!tunnelEstablished || receipt.configuration != currentConfiguration) return false
        if (receipt.sources == null) {
            applied(receipt.configuration)
        } else {
            appliedSources(receipt.sources, receipt.sourceId)
        }
        return true
    }

    fun downloadedSources(sources: List<HostsSource>, sourceId: Int?) {
        replaceDownload(sourceId)
        val rows = snapshot(sources)
        download = Download(fingerprint(rows), rows, sourceId)
    }

    fun updateSources(sources: List<HostsSource>?) {
        if (sources == null) return
        val matchedDownload = hasMatchingDownload()
        currentSources = snapshot(sources)
        currentConfiguration = fingerprint(currentSources)
        if (matchedDownload && !hasMatchingDownload()) invalidate()
        if (appliedConfiguration == null) appliedConfiguration = currentConfiguration
        if (!acknowledgementUncertain && currentConfiguration == appliedConfiguration) {
            recoverAppliedSources(currentSources)
        }
    }

    fun isPending(): Boolean = currentConfiguration != null &&
        (acknowledgementUncertain || download != null || currentConfiguration != appliedConfiguration)

    fun invalidate() {
        forgetDownload()
        acknowledgementUncertain = true
        appliedSources = null
        targetedChanges.clear()
    }

    fun applied(configuration: String?) {
        if (configuration == null) return
        forgetDownload()
        targetedChanges.clear()
        acknowledgementUncertain = false
        appliedConfiguration = configuration
        appliedSources = if (configuration == currentConfiguration) TreeMap(currentSources) else null
    }

    fun appliedSources(sources: List<HostsSource>, sourceId: Int?) {
        appliedSources(snapshot(sources), sourceId)
    }

    private fun appliedSources(completedSources: Map<Int, String>, sourceId: Int?) {
        replaceDownload(sourceId)
        if (sourceId == null) {
            acknowledgementUncertain = false
            targetedChanges.clear()
            appliedSources = TreeMap(completedSources)
            appliedConfiguration = fingerprint(completedSources)
            return
        }
        if (acknowledgementUncertain) return
        val baseline = appliedSources
        if (baseline == null) {
            if (appliedConfiguration == null) {
                invalidate()
                return
            }
            targetedChanges[sourceId] = completedSources[sourceId]
            if (appliedConfiguration == fingerprint(completedSources)) {
                recoverAppliedSources(completedSources)
            }
            return
        }
        baseline.setAppliedRow(sourceId, completedSources[sourceId])
        appliedConfiguration = fingerprint(baseline)
    }

    private fun recoverAppliedSources(baseline: Map<Int, String>) {
        val rows = TreeMap(baseline)
        appliedSources = rows
        if (targetedChanges.isNotEmpty()) {
            for ((id, row) in targetedChanges) rows.setAppliedRow(id, row)
            targetedChanges.clear()
            appliedConfiguration = fingerprint(rows)
        }
    }

    private fun MutableMap<Int, String>.setAppliedRow(id: Int, row: String?) {
        if (row == null) remove(id) else put(id, row)
    }

    private fun replaceDownload(sourceId: Int?) {
        // A different row refresh cannot undo the earlier import's changes to the rules.
        val previous = download
        if (previous?.sources != null && sourceId != null && sourceId != previous.sourceId) {
            invalidate()
        } else {
            forgetDownload()
        }
    }

    private fun forgetDownload() {
        download = null
        restoredDownloadWork = null
    }

    @JvmOverloads
    fun observeAutomaticWork(
        workId: String?,
        successful: Boolean,
        configuration: String?,
        downloaded: String? = null,
    ): Boolean {
        // A new screen must not replay historical success over a later manual apply.
        if (!workObserved) {
            workObserved = true
            val restoring = successful && downloaded != null && workId != null && workId == restoredDownloadWork
            restoredDownloadWork = null
            if (!restoring) {
                lastCompletedWork = if (successful) workId else null
                return false
            }
        }
        if (workId == null || workId == lastCompletedWork) return false
        if (download != null) invalidate()
        if (!successful) return false
        lastCompletedWork = workId
        if (configuration == null) {
            invalidate()
            if (downloaded != null) download = Download(downloaded)
        } else {
            applied(configuration)
        }
        return true
    }

    companion object {
        private const val UNCONFIRMED = "unconfirmed"

        /** New tasks have no saved state or worker receipt. Keep only outstanding local guidance. */
        @JvmStatic
        fun fromPendingCheckpoint(checkpoint: String?): SourceApplyState =
            if (checkpoint == UNCONFIRMED) SourceApplyState(null, true) else SourceApplyState(checkpoint, false)

        @JvmStatic
        fun fingerprint(sources: List<HostsSource>): String = fingerprint(snapshot(sources))

        private fun snapshot(sources: List<HostsSource>): Map<Int, String> {
            val rows = TreeMap<Int, String>()
            for (source in sources) {
                val id = source.id
                val url = source.url
                rows[id] = "$id:${source.isEnabled}:${source.isAllowEnabled}:${source.isRedirectEnabled}:" +
                    "${url.length}:$url"
            }
            return rows
        }

        private fun fingerprint(sources: Map<Int, String>): String {
            val digest = try {
                MessageDigest.getInstance("SHA-256")
            } catch (error: NoSuchAlgorithmException) {
                throw IllegalStateException("SHA-256 is required", error)
            }
            for (row in sources.values) digest.update(row.toByteArray(Charsets.UTF_8))
            return buildString(64) {
                for (byte in digest.digest()) {
                    append(Character.forDigit((byte.toInt() ushr 4) and 15, 16))
                    append(Character.forDigit(byte.toInt() and 15, 16))
                }
            }
        }
    }
}
