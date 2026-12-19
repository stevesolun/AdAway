package org.adaway.model.source

import android.content.Context
import android.content.Context.CONNECTIVITY_SERVICE
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED
import androidx.annotation.StringRes
import androidx.annotation.UiThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.sqlite.db.SupportSQLiteDatabase
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.dao.RULE_WRITE_BATCH
import org.adaway.db.dao.drainRuleBatches
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.SourceType.FILE
import org.adaway.db.entity.SourceType.URL
import org.adaway.helper.PreferenceHelper
import org.adaway.model.OperationStatus
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.error.HostError.DOWNLOAD_FAILED
import org.adaway.model.error.HostError.NO_CONNECTION
import org.adaway.model.error.HostError.NOT_ENOUGH_SPACE
import org.adaway.model.error.HostError.UPDATE_IN_PROGRESS
import org.adaway.model.error.HostErrorException
import org.adaway.model.git.GitHostsSource
import org.adaway.util.AppExecutors
import org.adaway.util.SourceHttpPolicy
import timber.log.Timber
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection.HTTP_NOT_MODIFIED
import java.net.HttpURLConnection.HTTP_OK
import java.net.MalformedURLException
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
import java.time.format.DateTimeParseException
import java.util.Collections
import java.util.concurrent.CompletionService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongConsumer
import java.util.function.Supplier
import kotlin.math.exp

/**
 * Manages hosts source checks, staged imports and publication of the active rules.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class SourceModel internal constructor(
    private val context: Context,
    private val database: AppDatabase,
    private val vpnMode: BooleanSupplier
) {
    internal constructor(context: Context, database: AppDatabase) :
        this(context, database, BooleanSupplier { PreferenceHelper.getAdBlockMethod(context) == VPN })

    constructor(context: Context) : this(context, AppDatabase.getInstance(context))

    private val hostsSourceDao = database.hostsSourceDao()
    private val hostListItemDao = database.hostsListItemDao()
    private val hostEntryDao: HostEntryDao = database.hostEntryDao()

    // WorkManager can create this model off the main thread. Do not call setValue here.
    private val state = MutableLiveData<OperationStatus?>(null)
    private var statusOwner: StatusPublisher? = null
    private val updateStatus = StatusPublisher()
    private val progress = MutableLiveData<Progress>().apply { postValue(Progress.idle()) }
    private val multiPhaseProgress = MutableLiveData<MultiPhaseProgress>().apply {
        postValue(MultiPhaseProgress.idle())
    }
    private val filterOperationState = MutableLiveData<FilterOperationState>().apply {
        postValue(FilterOperationState.idle())
    }
    private val progressBuilder = MultiPhaseProgressBuilder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val updateAvailable = MutableLiveData<Boolean>().apply { postValue(false) }
    private val manualUpdateCheck: SourceUpdateCheck

    private var filterOperationStartedElapsedMs = 0L
    private var lastFilterOperationEmitElapsedMs = 0L
    private var lastFilterOperationPercent = -1
    private var lastFilterOperationActive = false
    private val terminalIdleToken = AtomicInteger()

    private var cachedHttpClient: OkHttpClient? = null
    private var cachedHeadClient: OkHttpClient? = null
    private var currentDownloadPool: ExecutorService? = null
    private var currentParsePool: ExecutorService? = null
    private val activeDownloads = ConcurrentHashMap.newKeySet<Call>()
    private val updateInProgress = AtomicBoolean()
    private val runtimeCacheRefreshQueued = AtomicBoolean()

    init {
        val executors = AppExecutors.getInstance()
        manualUpdateCheck = SourceUpdateCheck(::checkForUpdate, executors.networkIO(), executors.mainThread())
        SourceUpdateService.syncPreferences(context)
    }

    open fun getState(): LiveData<OperationStatus?> = state

    open fun getProgress(): LiveData<Progress> = progress

    open fun getMultiPhaseProgress(): LiveData<MultiPhaseProgress> = multiPhaseProgress

    open fun getFilterOperationState(): LiveData<FilterOperationState> = filterOperationState

    open fun isUpdateAvailable(): LiveData<Boolean> = updateAvailable

    open fun getMetadataCheckMessage(): LiveData<Int?> = manualUpdateCheck.getMessage()

    @UiThread
    open fun dismissMetadataCheck() {
        manualUpdateCheck.dismiss()
    }

    @UiThread
    open fun checkForSourceUpdates() {
        manualUpdateCheck.start()
    }

    @Synchronized
    open fun requestPause() {
        if (!canControlCurrentUpdate()) return
        progressBuilder.setPaused(true)
        postMultiPhaseProgress(progressBuilder.build(), true)
    }

    @Synchronized
    open fun requestResume() {
        if (!canControlCurrentUpdate()) return
        progressBuilder.setPaused(false)
        postMultiPhaseProgress(progressBuilder.build(), true)
    }

    @Synchronized
    open fun requestStop() {
        if (!canControlCurrentUpdate()) return
        progressBuilder.setStopped(true)
        progressBuilder.setPaused(false)
        postMultiPhaseProgress(progressBuilder.build(), true)
    }

    open fun setSchedulerTaskName(name: String?) {
        progressBuilder.setSchedulerTaskName(name)
    }

    private fun canControlCurrentUpdate(): Boolean =
        updateInProgress.get() && !progressBuilder.isStopped() &&
            !progressBuilder.isFinalizing() && !progressBuilder.isComplete()

    @Throws(HostErrorException::class)
    private fun beginUpdateOperation(operationName: String) {
        synchronized(state) {
            if (!updateInProgress.compareAndSet(false, true)) {
                Timber.w("Update already in progress - ignoring %s", operationName)
                throw HostErrorException(UPDATE_IN_PROGRESS)
            }
            // A probe can have committed its observations but not yet published the result.
            statusOwner?.clear()
        }
    }

    /** Run an edit and its runtime sync on a worker. Enqueue follow-up downloads only after return. */
    @Throws(HostErrorException::class)
    open fun <T> runSourceMutation(mutation: Supplier<T>): T {
        beginUpdateOperation("source mutation")
        try {
            return mutation.get()
        } finally {
            finishUpdateOperation()
        }
    }

    @Synchronized
    private fun finishUpdateOperation() {
        currentDownloadPool = null
        currentParsePool = null
        updateStatus.clear()
        updateInProgress.set(false)
    }

    /** Probe one bounded page without taking a user operation lock or publishing full-check state. */
    open fun checkStartupBatch(afterId: Int, mayCheck: BooleanSupplier): Int {
        if (updateInProgress.get() || !mayCheck.asBoolean) return afterId
        val limit = 8
        var batch = hostsSourceDao.getEnabledAfter(afterId, limit)
        if (batch.isEmpty() && afterId != 0) batch = hostsSourceDao.getEnabledAfter(0, limit)
        val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(8)
        var cursor = afterId
        for (source in batch) {
            if (SystemClock.elapsedRealtime() >= deadline || updateInProgress.get() || !mayCheck.asBoolean) break
            cursor = source.getId()
            val observed = try {
                getHostsSourceLastUpdate(source)
            } catch (e: RuntimeException) {
                Timber.i("Skipping unavailable startup source %d: %s", cursor, e.javaClass.simpleName)
                continue
            }
            if (updateInProgress.get() || !mayCheck.asBoolean) break
            // A user's check, import or edit may have finished while the probe was in flight.
            if (observed != null) {
                val published = hostsSourceDao.publishStartupMetadata(
                    cursor, source.getUrl(), source.getEntityTag(), source.getLocalModificationDate(),
                    source.getOnlineModificationDate(), observed
                )
                if (published == 0) break
            }
        }
        return cursor
    }

    @Throws(HostErrorException::class)
    open fun checkForUpdate(): Boolean {
        val check = StatusPublisher()
        try {
            return checkForUpdate(check)
        } catch (e: Exception) {
            check.clear()
            throw e
        }
    }

    private fun checkForUpdate(check: StatusPublisher): Boolean {
        synchronized(state) {
            if (updateInProgress.get()) throw HostErrorException(UPDATE_IN_PROGRESS)
            check.publish(R.string.status_check)
        }
        val sources = hostsSourceDao.getEnabled()
        if (sources.isEmpty()) {
            synchronized(state) {
                check.requireCurrent()
                check.clear()
                updateAvailable.postValue(false)
            }
            return false
        }
        if (sources.any { it.getType() == URL } && isDeviceOffline()) {
            throw HostErrorException(NO_CONNECTION)
        }

        val observations = sources.map { source ->
            synchronized(state) {
                check.requireCurrent()
                check.publish(R.string.status_check_source, sourceLabel(source))
            }
            try {
                getHostsSourceLastUpdate(source)
            } catch (e: RuntimeException) {
                // A provider may put the full URI in its cause.
                throw IllegalStateException("Source ${source.id} metadata check failed: ${e.javaClass.simpleName}")
            }
        }

        // Never hold a database transaction across network or document-provider calls.
        // A completed import or edit invalidates the whole check, including its UI result.
        var available = false
        database.runInTransaction(Runnable {
            val current = hostsSourceDao.getEnabled()
            check.requireCurrent()
            if (updateInProgress.get() || current.size != sources.size ||
                sources.indices.any { !sameCheckTarget(sources[it], current[it]) }
            ) throw HostErrorException(UPDATE_IN_PROGRESS)

            for (index in sources.indices) {
                val source = current[index]
                val observed = reconcileCheckDate(sources[index], source, observations[index])
                if (recordObservation(source, observed)) available = true
            }
        })
        Timber.d("Update check result: %s.", available)
        synchronized(state) {
            check.requireCurrent()
            check.publish(if (available) R.string.status_update_available else R.string.status_no_update_found)
            updateAvailable.postValue(available)
        }
        return available
    }

    private fun sameCheckTarget(before: HostsSource, after: HostsSource): Boolean =
        before.id == after.id && before.url == after.url && before.entityTag == after.entityTag &&
            before.localModificationDate == after.localModificationDate &&
            before.isRedirectEnabled == after.isRedirectEnabled && before.isAllowEnabled == after.isAllowEnabled

    private fun sameCheckInput(before: HostsSource, after: HostsSource): Boolean =
        sameCheckTarget(before, after) && before.onlineModificationDate == after.onlineModificationDate

    private fun reconcileCheckDate(before: HostsSource, current: HostsSource, observed: ZonedDateTime?): ZonedDateTime? {
        val earlier = before.onlineModificationDate
        val online = current.onlineModificationDate
        if (earlier == online) return observed
        // Startup may have learned a newer remote date while the manual HEAD was in flight.
        // Merge only that forward change. Imports still require an exact snapshot.
        if (current.getType() != URL || online == null || (earlier != null && !online.isAfter(earlier))) {
            throw HostErrorException(UPDATE_IN_PROGRESS)
        }
        return if (observed != null && observed.isAfter(online)) observed else online
    }

    private fun recordObservation(source: HostsSource, observed: ZonedDateTime?): Boolean {
        var local = source.localModificationDate
        var online = observed
        if (source.getType() == URL) {
            online = recordRemoteObservation(source, online) { date ->
                hostsSourceDao.updateOnlineModificationDate(source.getId(), date)
            }
        } else if (source.getType() == FILE && local != null && local.isAfter(ZonedDateTime.now()) &&
            (online == null || local.isAfter(online))
        ) {
            // Repair legacy SAF milliseconds stored as seconds, but retain matching future dates.
            local = null
            hostsSourceDao.updateModificationDates(source.getId(), null, online)
        } else {
            hostsSourceDao.updateOnlineModificationDate(source.getId(), online)
        }

        // A never-fetched source is due even if the server provides no Last-Modified.
        return when {
            local == null -> true
            online == null -> local.isBefore(ZonedDateTime.now().minusWeeks(1))
            else -> online.isAfter(local)
        }
    }

    @Suppress("DEPRECATION")
    private fun isDeviceOffline(): Boolean {
        val manager = context.getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager?
        if (manager == null) {
            Timber.w("ConnectivityManager is null, assuming offline")
            return true
        }
        val netInfo = manager.activeNetworkInfo
        val offline = netInfo?.isConnectedOrConnecting != true
        if (offline) Timber.w("Device is offline")
        return offline
    }

    private fun getHostsSourceLastUpdate(source: HostsSource): ZonedDateTime? = when (source.getType()) {
        URL -> getUrlLastUpdate(source)
        FILE -> getFileLastUpdate(Uri.parse(source.getUrl()))
        else -> null
    }

    private fun getUrlLastUpdate(source: HostsSource): ZonedDateTime? {
        val url = FilterListCatalog.downloadUrl(context, source)
        Timber.v("Checking last update for source %d.", source.id)
        if (GitHostsSource.isHostedOnGit(url)) {
            return try {
                GitHostsSource.getSource(url).getLastUpdate()
            } catch (_: MalformedURLException) {
                Timber.w("Failed to get Git last commit for source %d.", source.id)
                null
            }
        }

        return try {
            val request = getRequestFor(source, context).head().build()
            getHeadClient().newCall(request).execute().use { response ->
                val modified = response.header(LAST_MODIFIED_HEADER)
                when {
                    modified != null -> ZonedDateTime.parse(modified, RFC_1123_DATE_TIME)
                    response.code == HTTP_NOT_MODIFIED -> source.getOnlineModificationDate()
                    else -> null
                }
            }
        } catch (e: Exception) {
            if (e !is IOException && e !is DateTimeParseException && e !is IllegalArgumentException) throw e
            Timber.w("Failed to check source %d: %s", source.id, e.javaClass.simpleName)
            null
        }
    }

    private fun getFileLastUpdate(fileUri: Uri): ZonedDateTime? {
        try {
            context.contentResolver.query(fileUri, null, null, null, null).use { cursor ->
                if (cursor == null || !cursor.moveToFirst()) {
                    Timber.w("The content resolver could not find the source.")
                    return null
                }
                val index = cursor.getColumnIndex(COLUMN_LAST_MODIFIED)
                if (index == -1) {
                    Timber.w("The content resolver does not support the last modified column.")
                    return null
                }
                if (cursor.isNull(index)) return null
                return Instant.ofEpochMilli(cursor.getLong(index)).atZone(ZoneOffset.UTC)
            }
        } catch (_: SecurityException) {
            Timber.i("The SAF permission was removed.")
            return null
        }
    }

    @Throws(HostErrorException::class)
    open fun retrieveHostsSources(): Boolean = checkAndRetrieveHostsSources()

    @Throws(HostErrorException::class)
    open fun checkAndRetrieveHostsSources(): Boolean = retrieveHostsSourcesWithReceipt() != null

    /** The fingerprint is of the selection actually imported. A stopped update has no receipt. */
    @Throws(HostErrorException::class)
    open fun retrieveHostsSourcesWithReceipt(): String? {
        beginUpdateOperation("checkAndRetrieveHostsSources")
        terminalIdleToken.incrementAndGet()
        try {
            val checkRevision = manualUpdateCheck.getMessageRevision()
            val writableDb = database.openHelper.writableDatabase
            return withImportPragmas(writableDb) {
                runFullUpdate(writableDb, checkRevision)
            }
        } catch (e: Exception) {
            progressBuilder.reset()
            postMultiPhaseProgress(MultiPhaseProgress.idle(), true)
            if (e is SQLiteException) {
                throw HostErrorException(if (e is SQLiteFullException) NOT_ENOUGH_SPACE else DOWNLOAD_FAILED, e)
            }
            throw e
        } finally {
            finishUpdateOperation()
        }
    }

    @Throws(HostErrorException::class)
    private fun runFullUpdate(writableDb: SupportSQLiteDatabase, checkRevision: Long): String? {
        progressBuilder.reset()
        resetFilterOperationPublisher()
        val activeGen = ensureAndGetActiveGeneration(writableDb)
        val importGeneration = activeGen + 1

        val all = hostsSourceDao.getAll()
        val importedConfiguration = SourceApplyState.fingerprint(all)
        val enabledUrlSources = ArrayList<HostsSource>()
        val enabledFileSources = ArrayList<HostsSource>()
        val disabledSourceIds = ArrayList<Int>()
        for (source in all) {
            if (!source.isEnabled()) {
                disabledSourceIds.add(source.getId())
                continue
            }
            when (source.getType()) {
                URL -> enabledUrlSources.add(source)
                FILE -> enabledFileSources.add(source)
                else -> Timber.w("Hosts source type is not supported.")
            }
        }

        if (enabledUrlSources.isNotEmpty() && isDeviceOffline()) {
            throw HostErrorException(NO_CONNECTION)
        }
        val totalSources = enabledUrlSources.size + enabledFileSources.size
        if (totalSources == 0) {
            if (disabledSourceIds.isNotEmpty()) {
                finalizeNoChange(importGeneration, disabledSourceIds, emptyList(), emptyList(), true, importedConfiguration)
            }
            updateAvailable.postValue(false)
            postProgress(0, 0, null, 10000, 100)
            postMultiPhaseProgress(MultiPhaseProgress.idle())
            return importedConfiguration
        }

        // A 304 or failure still counts as a completed parse slot for the whole selection.
        progressBuilder.setTotalToCheck(totalSources)
        progressBuilder.setTotalToParse(totalSources)
        updateStatus.publish(R.string.status_check)
        postMultiPhaseProgress(progressBuilder.build())

        val now = ZonedDateTime.now()
        val sqlDeduper = SqlUpdateDeduper(writableDb, stageForRoot = !vpnMode.asBoolean)
        try {
            val update = FullUpdate(importGeneration, sqlDeduper, now, importedConfiguration)
            update.importFiles(enabledFileSources)
            if (!progressBuilder.isStopped() && enabledUrlSources.isNotEmpty()) {
                update.importUrls(enabledUrlSources)
            }
            if (!update.publish(writableDb, disabledSourceIds, totalSources)) return null
            if (update.failedCount.get() == 0 && enabledUrlSources.isNotEmpty()) {
                manualUpdateCheck.retireOfflineResult(checkRevision)
            }
            return importedConfiguration
        } catch (e: Exception) {
            if (e !is RuntimeException && e !is SelectionChanged) throw e
            // Source writers commit staging separately. A failure can also occur *after* activation.
            try {
                database.runInTransaction(Runnable {
                    if (hostEntryDao.getActiveGeneration() != importGeneration) {
                        cleanupGeneration(writableDb, importGeneration)
                    }
                })
            } catch (cleanup: RuntimeException) {
                e.addSuppressed(cleanup)
            }
            throw e
        } finally {
            dropImportTables(sqlDeduper)
        }
    }

    private fun dropImportTables(sqlDeduper: SqlUpdateDeduper) {
        try {
            sqlDeduper.drop()
        } catch (e: SQLiteException) {
            // The next deduper drops both tables on open. Do not mask a receipt or an earlier failure.
            Timber.w("Could not drop import tables: %s", e.javaClass.simpleName)
        }
    }

    private class BatchAborted : RuntimeException()

    /**
     * One generation owns one SQL deduper. Files finish first, then downloads overlap a single
     * import writer. The coordinator and writer both record results; only the coordinator publishes.
     */
    private inner class FullUpdate(
        private val importGeneration: Int,
        private val sqlDeduper: SqlUpdateDeduper,
        private val now: ZonedDateTime,
        private val importedConfiguration: String
    ) {
        private val sourceCommits = Collections.synchronizedList(ArrayList<SourceCommit>())
        private val sourceFailures = Collections.synchronizedList(ArrayList<SourceFailure>())
        private val deferredCarryForwardSources = Collections.synchronizedList(ArrayList<HostsSource>())
        private val failedCarryForwardSources = Collections.synchronizedList(ArrayList<HostsSource>())
        val failedCount = AtomicInteger()
        private val changedSourceCount = AtomicInteger()
        private var upToDateCount = 0
        private var generationUnsafe = false

        // The loader calls back inside its source transaction. Roll back before waiting so a
        // paused update never holds SQLite's writer. Reopen only this input on resume.
        private fun parseWithControls(parse: (LongConsumer) -> Int): Int? {
            val previousSources = progressBuilder.getParsedHostCount()
            while (awaitResume()) {
                var accepted = previousSources
                val onBatchInserted = LongConsumer { count ->
                    synchronized(this@SourceModel) {
                        if (progressBuilder.isStopped() || progressBuilder.isPaused()) throw BatchAborted()
                        // The single writer may replay a prefix already counted before a pause.
                        accepted += count
                        val delta = accepted - progressBuilder.getParsedHostCount()
                        if (delta > 0) {
                            progressBuilder.addParsedHosts(delta)
                            postMultiPhaseProgress(progressBuilder.build())
                        }
                    }
                }
                try {
                    return parse(onBatchInserted)
                } catch (e: Exception) {
                    if (Thread.currentThread().isInterrupted) stopOnInterrupt()
                    if (progressBuilder.isStopped()) return null
                    // SourceLoader wraps the writer's exception. A fast resume may already
                    // have cleared the pause flag, but this attempt still rolled back.
                    if (generateSequence<Throwable>(e) { it.cause }.none { it is BatchAborted }) throw e
                }
            }
            return null
        }

        fun importFiles(sources: List<HostsSource>) {
            for (source in sources) {
                if (!awaitResume()) break

                progressBuilder.setCurrentLabel(sourceLabel(source))
                progressBuilder.incrementChecked()
                progressBuilder.incrementTotalToDownload()
                postMultiPhaseProgress(progressBuilder.build())
                try {
                    val skipped = parseWithControls { onBatchInserted ->
                        readSourceFile(source, importGeneration, sqlDeduper, onBatchInserted)
                    } ?: break
                    recordChange(source, null, getHostsSourceLastUpdate(source), skipped)
                } catch (e: Exception) {
                    if (e !is IOException && e !is RuntimeException) throw e
                    if (Thread.currentThread().isInterrupted) stopOnInterrupt()
                    if (progressBuilder.isStopped()) break
                    Timber.w("Failed to retrieve source %d: %s", source.id, e.javaClass.simpleName)
                    recordFailure(source, e)
                }
                progressBuilder.incrementDownloaded()
                progressBuilder.incrementParsed()
                postMultiPhaseProgress(progressBuilder.build())
            }
        }

        private fun recordChange(source: HostsSource, entityTag: String?, observed: ZonedDateTime?, skipped: Int) {
            val online = observed ?: now
            val local = if (online.isAfter(now)) online else now
            sourceCommits.add(SourceCommit.changed(source.getId(), entityTag, local, online, importGeneration, skipped))
            changedSourceCount.incrementAndGet()
        }

        private fun recordFailure(source: HostsSource, error: Exception) {
            failedCarryForwardSources.add(source)
            sourceFailures.add(SourceFailure.of(source.getId(), sourceError(source, error)))
            failedCount.incrementAndGet()
        }

        /** One conditional GET per URL. Keep ownership of unconsumed files on stop or failure. */
        fun importUrls(sources: List<HostsSource>) {
            val downloads = Collections.synchronizedList(ArrayList<DownloadResult>())
            try {
                val downloadPool: ExecutorService
                val parsePool: ExecutorService
                synchronized(this@SourceModel) {
                    downloadPool = newWorkerPool(minOf(12, sources.size), "AdAway-Download")
                    currentDownloadPool = downloadPool
                    parsePool = newWorkerPool(IMPORT_WRITER_PARALLELISM, "AdAway-Parse")
                    currentParsePool = parsePool
                }

                Timber.d(
                    "Pipeline start: cores=%d, heap=%dMB, sources=%d, importWriters=%d",
                    CPU_CORES, Runtime.getRuntime().maxMemory() / (1024 * 1024),
                    sources.size, IMPORT_WRITER_PARALLELISM
                )
                val started = SystemClock.elapsedRealtime()
                val downloadCompletion = ExecutorCompletionService<DownloadResult>(downloadPool)
                val parseCompletion = ExecutorCompletionService<Unit>(parsePool)
                for (source in sources) {
                    progressBuilder.incrementTotalToDownload()
                    downloadCompletion.submit { download(source, downloads) }
                }
                val parsed = processCompletions(sources.size, downloadCompletion, parseCompletion)
                Timber.i(
                    "Pipeline complete in %ds: %d sources (%d up-to-date, %d updated, %d failed), " +
                        "%d accepted host rows",
                    (SystemClock.elapsedRealtime() - started) / 1000, sources.size,
                    upToDateCount, parsed, failedCount.get(), progressBuilder.getParsedHostCount()
                )
                if (upToDateCount == sources.size && failedCount.get() == 0) {
                    updateStatus.publish(R.string.status_no_update_found)
                }
            } finally {
                // No writer may outlive its scratch tables, and no download may race file cleanup.
                stopPipelineWorkers()
                for (download in downloads) download.cleanup()
            }
        }

        private fun download(source: HostsSource, downloads: MutableList<DownloadResult>): DownloadResult {
            try {
                if (!awaitResume()) return DownloadResult.failed(source)
                progressBuilder.setCurrentLabel(sourceLabel(source))
                if (progressBuilder.isStopped()) return DownloadResult.failed(source)
                val result = downloadToTempFile(source, null)
                if (result.tmpFile != null) downloads.add(result)
                return result
            } catch (e: Exception) {
                Timber.w("Download worker failed for source %d: %s", source.id, e.javaClass.simpleName)
                return DownloadResult.failed(source, sourceError(source, e))
            }
        }

        /** Only this thread consumes futures. Count each once, even if get() fails. */
        private fun processCompletions(
            total: Int,
            downloadCompletion: CompletionService<DownloadResult>,
            parseCompletion: CompletionService<Unit>
        ): Int {
            var downloadsCompleted = 0
            var parsesSubmitted = 0
            var parsesCompleted = 0
            while (!progressBuilder.isStopped()) {
                try {
                    val download = if (downloadsCompleted < total) {
                        downloadCompletion.poll(50, TimeUnit.MILLISECONDS)
                    } else null
                    if (download != null) {
                        downloadsCompleted++
                        progressBuilder.incrementChecked()
                        progressBuilder.incrementDownloaded()
                        try {
                            val result = download.get()
                            if (progressBuilder.isStopped()) break
                            if (handleDownload(result)) {
                                parseCompletion.submit { parseDownload(result) }
                                parsesSubmitted++
                            }
                        } catch (e: InterruptedException) {
                            throw e
                        } catch (e: Exception) {
                            // An exceptional future has no reliable source to carry forward.
                            Timber.w("Download task failed: %s", e.javaClass.simpleName)
                            generationUnsafe = true
                            failedCount.incrementAndGet()
                        }
                        postMultiPhaseProgress(progressBuilder.build())
                    }

                    val parse = if (parsesCompleted < parsesSubmitted) {
                        parseCompletion.poll(50, TimeUnit.MILLISECONDS)
                    } else null
                    if (parse != null) {
                        parsesCompleted++
                        try {
                            parse.get()
                        } catch (e: InterruptedException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.w("Parse task failed: %s", e.javaClass.simpleName)
                            generationUnsafe = true
                        }
                    }
                    if (downloadsCompleted == total && parsesCompleted == parsesSubmitted) break
                    if (download == null && parse == null) Thread.sleep(10)
                } catch (e: InterruptedException) {
                    stopOnInterrupt()
                }
            }
            return parsesCompleted
        }

        /** Returns true only when a downloaded body needs the import writer. */
        private fun handleDownload(result: DownloadResult): Boolean {
            when {
                result.notModified -> {
                    sourceCommits.add(SourceCommit.unchanged(result.source.getId()))
                    deferredCarryForwardSources.add(result.source)
                    upToDateCount++
                    Timber.d("Source %d is up-to-date (304)", result.source.id)
                }
                result.success -> {
                    Timber.d("Source %d needs parsing (200 OK)", result.source.id)
                    return true
                }
                else -> {
                    failedCount.incrementAndGet()
                    Timber.d("Source %d download failed", result.source.id)
                    val message = result.errorMessage ?: "Download failed"
                    sourceFailures.add(SourceFailure.of(result.source.getId(), message))
                    failedCarryForwardSources.add(result.source)
                }
            }
            progressBuilder.incrementParsed()
            return false
        }

        private fun parseDownload(result: DownloadResult) {
            try {
                val skipped = parseWithControls { onBatchInserted ->
                    result.openReader().use { reader ->
                        parseSourceInputStream(result.source, reader, importGeneration, sqlDeduper, onBatchInserted)
                    }
                } ?: return
                recordChange(result.source, result.entityTag, result.onlineModificationDate, skipped)
            } catch (e: Exception) {
                if (progressBuilder.isStopped()) return
                Timber.w("Failed to parse source %d: %s", result.source.id, e.javaClass.simpleName)
                recordFailure(result.source, e)
            } finally {
                result.cleanup()
                if (!progressBuilder.isStopped()) {
                    val parsed = progressBuilder.incrementParsed()
                    val snapshot = progressBuilder.build()
                    Timber.d("Parse complete: %d/%d (%.1f%%)", parsed, snapshot.totalToParse, snapshot.getParsePercentDouble())
                    postMultiPhaseProgress(snapshot)
                }
            }
        }

        private fun awaitResume(finalizing: Boolean = false): Boolean {
            while (true) {
                synchronized(this@SourceModel) {
                    if (Thread.currentThread().isInterrupted) stopOnInterrupt()
                    if (progressBuilder.isStopped()) return false
                    if (!progressBuilder.isPaused()) {
                        // A last-source pause must win or be rejected by the control gate.
                        if (finalizing) progressBuilder.setFinalizing(true)
                        return true
                    }
                }
                try {
                    Thread.sleep(100)
                } catch (_: InterruptedException) {
                    stopOnInterrupt()
                    return false
                }
            }
        }

        private fun stopOnInterrupt() {
            Thread.currentThread().interrupt()
            progressBuilder.setStopped(true)
        }

        @Throws(HostErrorException::class)
        fun publish(writableDb: SupportSQLiteDatabase, disabledSourceIds: List<Int>, totalSources: Int): Boolean {
            val totalFailed = failedCount.get()
            awaitResume(finalizing = true)
            if (progressBuilder.isStopped()) {
                cleanupGeneration(writableDb, importGeneration)
                progressBuilder.setFinalizing(false)
                progressBuilder.setComplete(false)
                postMultiPhaseProgress(progressBuilder.build(), true)
                postIdleAfterTerminal()
                return false
            }

            progressBuilder.setCurrentLabel(null)
            val finalProgress = progressBuilder.build()
            postMultiPhaseProgress(finalProgress, true)
            if (!generationUnsafe && totalFailed == 0 && changedSourceCount.get() == 0 && upToDateCount == totalSources) {
                // No body changed. Do not copy millions of rows or move the active generation.
                val runtimeRebuildRequired = disabledSourceIds.isNotEmpty()
                val started = SystemClock.elapsedRealtime()
                val timings = finalizeNoChange(
                    importGeneration, disabledSourceIds, sourceCommits, sourceFailures, runtimeRebuildRequired,
                    importedConfiguration
                )
                Timber.i(
                    "Pipeline no-change fast path: %d sources up-to-date in %dms (runtimeRebuild=%b, syncMs=%d).",
                    totalSources, SystemClock.elapsedRealtime() - started, runtimeRebuildRequired, timings.syncMs
                )
            } else {
                carryForwardAndActivate(writableDb, disabledSourceIds, totalFailed)
                Timber.i(
                    "Pipeline update complete: %d sources checked, %d downloaded, %d failed",
                    finalProgress.checkedCount, finalProgress.downloadedCount, totalFailed
                )
            }
            updateAvailable.postValue(false)
            postProgress(totalSources, totalSources, null, 10000, 100)
            synchronized(this@SourceModel) {
                progressBuilder.setFinalizing(false)
                progressBuilder.setComplete(true)
            }
            postMultiPhaseProgress(progressBuilder.build(), true)
            postIdleAfterTerminal()
            return true
        }

        @Throws(HostErrorException::class)
        private fun carryForwardAndActivate(
            writableDb: SupportSQLiteDatabase,
            disabledSourceIds: List<Int>,
            totalFailed: Int
        ) {
            val carryForwardStartedMs = SystemClock.elapsedRealtime()
            val noSuccess = changedSourceCount.get() == 0 && upToDateCount == 0
            if (noSuccess && totalFailed > 0) generationUnsafe = true
            // Failed imports need all their old rows, independent of the deduper's seen table.
            for (source in failedCarryForwardSources) {
                if (generationUnsafe) break
                try {
                    if (!carryForwardPreviousGeneration(source, importGeneration)) {
                        generationUnsafe = true
                    }
                } catch (e: SQLiteException) {
                    recordCarryForwardFailure(source, e)
                }
            }
            for (source in deferredCarryForwardSources) {
                if (generationUnsafe) break
                try {
                    if (!carryForwardPreviousGeneration(source, importGeneration, sqlDeduper)) {
                        generationUnsafe = true
                    }
                } catch (e: SQLiteException) {
                    recordCarryForwardFailure(source, e)
                }
            }
            val carryForwardMs = SystemClock.elapsedRealtime() - carryForwardStartedMs

            if (generationUnsafe) {
                abortUnsafeGeneration(writableDb, importGeneration, sourceFailures)
                throw HostErrorException(DOWNLOAD_FAILED)
            }

            val finalizeTimings = finalizeActivatedGeneration(
                importGeneration, disabledSourceIds, sourceCommits, sourceFailures, importedConfiguration
            )
            Timber.i(
                "Pipeline finalize perf: deferredCarryForwardSources=%d carryForwardMs=%d cleanupMs=%d syncMs=%d",
                deferredCarryForwardSources.size + failedCarryForwardSources.size,
                carryForwardMs, finalizeTimings.cleanupMs, finalizeTimings.syncMs
            )
        }

        private fun recordCarryForwardFailure(source: HostsSource, error: SQLiteException) {
            Timber.w("Failed to carry forward source %d: %s", source.id, error.javaClass.simpleName)
            sourceFailures.add(SourceFailure.of(source.getId(), sourceError(source, error)))
            generationUnsafe = true
        }
    }

    private fun newWorkerPool(size: Int, name: String): ExecutorService =
        Executors.newFixedThreadPool(size) { task ->
            Thread(task, name).apply { priority = Thread.NORM_PRIORITY }
        }

    private fun stopPipelineWorkers() {
        val downloadPool: ExecutorService?
        val parsePool: ExecutorService?
        synchronized(this) {
            downloadPool = currentDownloadPool
            parsePool = currentParsePool
        }
        downloadPool?.shutdownNow()
        parsePool?.shutdownNow()
        for (call in activeDownloads) call.cancel()

        // Wait even when cancelled. Restore the caller's interrupt only after the last writer exits.
        var interrupted = Thread.interrupted()
        for (pool in arrayOf(downloadPool, parsePool)) {
            if (pool == null) continue
            while (!pool.isTerminated) {
                try {
                    pool.awaitTermination(1, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun ensureAndGetActiveGeneration(db: SupportSQLiteDatabase): Int {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `hosts_meta` (`id` INTEGER NOT NULL, " +
                "`active_generation` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL("INSERT OR IGNORE INTO `hosts_meta` (`id`, `active_generation`) VALUES (0, 0)")
        return db.query("SELECT `active_generation` FROM `hosts_meta` WHERE `id` = 0 LIMIT 1").use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    private fun setActiveGeneration(db: SupportSQLiteDatabase, generation: Int) {
        db.execSQL("UPDATE `hosts_meta` SET `active_generation` = $generation WHERE `id` = 0")
    }

    private fun cleanupNonActiveGenerations(db: SupportSQLiteDatabase, activeGeneration: Int) {
        // Enumerate once so each batch can seek by generation instead of rescanning the active rules.
        val obsolete = db.query(
            "SELECT generation FROM hosts_lists WHERE generation != ? AND source_id != 1 " +
                "UNION SELECT generation FROM root_host_entries_stage WHERE generation != ? AND source_id != 1",
            arrayOf(activeGeneration, activeGeneration)
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getInt(0)) } }
        for (generation in obsolete) cleanupGeneration(db, generation)
    }

    private fun cleanupGeneration(db: SupportSQLiteDatabase, generation: Int) {
        SqlUpdateDeduper.clearGeneration(db, generation)
    }

    private class SelectionChanged : HostErrorException(UPDATE_IN_PROGRESS)

    // The UI can commit a selection while the network workers run. A receipt check after
    // publication would be too late to preserve newly re-enabled rows and their validators.
    private fun requireCurrentSelection(expected: String) {
        if (SourceApplyState.fingerprint(hostsSourceDao.getAll()) != expected) throw SelectionChanged()
    }

    private fun finalizeActivatedGeneration(
        importGeneration: Int,
        disabledSourceIds: List<Int>,
        sourceCommits: List<SourceCommit>,
        sourceFailures: List<SourceFailure>,
        importedConfiguration: String
    ): FinalizeTimings {
        updateStatus.publish(R.string.status_sync_database)
        var cleanupMs = 0L
        database.runInTransaction(Runnable {
            val db = database.openHelper.writableDatabase
            requireCurrentSelection(importedConfiguration)
            applyDisabledSourceFinalization(disabledSourceIds)
            applySourceFailures(sourceFailures)
            applySourceCommits(sourceCommits)
            setActiveGeneration(db, importGeneration)
            val cleanupStartedMs = SystemClock.elapsedRealtime()
            cleanupNonActiveGenerations(db, importGeneration)
            cleanupMs = SystemClock.elapsedRealtime() - cleanupStartedMs
            hostEntryDao.invalidateRootExportMaterializedCache()
        })
        invalidateVpnRulesCache()
        scheduleRuntimeCacheRefresh()
        return FinalizeTimings(cleanupMs, 0L)
    }

    private fun finalizeNoChange(
        importGeneration: Int,
        disabledSourceIds: List<Int>,
        sourceCommits: List<SourceCommit>,
        sourceFailures: List<SourceFailure>,
        runtimeRebuildRequired: Boolean,
        importedConfiguration: String
    ): FinalizeTimings {
        updateStatus.publish(R.string.status_sync_database)
        database.runInTransaction(Runnable {
            val db = database.openHelper.writableDatabase
            requireCurrentSelection(importedConfiguration)
            cleanupGeneration(db, importGeneration)
            applyDisabledSourceFinalization(disabledSourceIds)
            applySourceFailures(sourceFailures)
            applySourceCommits(sourceCommits)
            if (runtimeRebuildRequired) {
                hostEntryDao.invalidateRootExportMaterializedCache()
            }
        })
        if (runtimeRebuildRequired) {
            invalidateVpnRulesCache()
            scheduleRuntimeCacheRefresh()
        }
        return FinalizeTimings(0L, 0L)
    }

    private fun abortUnsafeGeneration(
        db: SupportSQLiteDatabase,
        importGeneration: Int,
        sourceFailures: List<SourceFailure>
    ) {
        database.runInTransaction(Runnable {
            cleanupGeneration(db, importGeneration)
            applySourceFailures(sourceFailures)
        })
    }

    private fun applyDisabledSourceFinalization(disabledSourceIds: List<Int>) {
        val db = database.openHelper.writableDatabase
        for (sourceId in disabledSourceIds) {
            hostListItemDao.clearSourceHosts(sourceId)
            SqlUpdateDeduper.clearRootExportStage(db, sourceId)
            hostsSourceDao.clearProperties(sourceId)
        }
    }

    private fun applySourceCommits(commits: List<SourceCommit>) {
        for (commit in commits) {
            if (commit.replaceEntityTag || commit.entityTag != null) {
                hostsSourceDao.updateEntityTag(commit.sourceId, commit.entityTag)
            }
            if (commit.localModificationDate != null && commit.onlineModificationDate != null) {
                hostsSourceDao.updateModificationDates(
                    commit.sourceId, commit.localModificationDate, commit.onlineModificationDate
                )
            }
            if (commit.sizeGeneration >= 0) {
                hostsSourceDao.updateSizeForGeneration(commit.sourceId, commit.sizeGeneration)
            }
            commit.skippedCount?.let { hostsSourceDao.updateSkippedCount(commit.sourceId, it) }
            hostsSourceDao.clearDownloadError(commit.sourceId)
        }
    }

    private fun applySourceFailures(failures: List<SourceFailure>) {
        for (failure in failures) {
            hostsSourceDao.updateDownloadError(failure.sourceId, failure.errorMessage)
        }
    }

    private fun requireCurrentTarget(expected: HostsSource) {
        val current = hostsSourceDao.getById(expected.id).orElse(null)
        if (current == null || current.isEnabled != expected.isEnabled ||
            current.lastDownloadError != expected.lastDownloadError || !sameCheckInput(expected, current)
        ) throw SelectionChanged()
    }

    private fun finalizeStagedSourceGenerations(updates: List<TargetedSourceUpdate>) {
        if (updates.isEmpty()) return
        updateStatus.publish(R.string.status_sync_database)
        var runtimeRebuildRequired = false
        database.runInTransaction(Runnable {
            // Validate only requested rows, before replacing any cached body or accepting a 304.
            for (update in updates) requireCurrentTarget(update.source)
            val disabledSourceIds = ArrayList<Int>()
            val commits = ArrayList<SourceCommit>()
            for (update in updates) {
                if (update.clearSource) {
                    disabledSourceIds.add(update.sourceId)
                }
                if (update.hasStagedGeneration()) {
                    promoteStagedSourceGeneration(
                        update.sourceId, update.activeGeneration, update.stagingGeneration
                    )
                }
                if (update.sourceCommit != null) commits.add(update.sourceCommit)
                if (update.requiresRuntimeRebuild) runtimeRebuildRequired = true
            }
            applyDisabledSourceFinalization(disabledSourceIds)
            applySourceCommits(commits)
            if (runtimeRebuildRequired) {
                hostEntryDao.invalidateRootExportMaterializedCache()
            }
        })
        if (runtimeRebuildRequired) {
            invalidateVpnRulesCache()
            scheduleRuntimeCacheRefresh()
        }
    }

    private fun cleanupStagedSourceGenerations(updates: List<TargetedSourceUpdate>) {
        if (updates.isEmpty()) return
        database.runInTransaction(Runnable {
            val db = database.openHelper.writableDatabase
            for (update in updates) {
                if (update.hasStagedGeneration()) {
                    hostListItemDao.clearSourceHostsForGeneration(update.sourceId, update.stagingGeneration)
                    SqlUpdateDeduper.clearRootExportStage(db, update.sourceId, update.stagingGeneration)
                }
            }
        })
    }

    private class FinalizeTimings(val cleanupMs: Long, val syncMs: Long)

    /** Only successful results reach this list. A changed body can explicitly clear an old ETag. */
    private class SourceCommit private constructor(
        val sourceId: Int,
        val entityTag: String?,
        val localModificationDate: ZonedDateTime?,
        val onlineModificationDate: ZonedDateTime?,
        val sizeGeneration: Int,
        val replaceEntityTag: Boolean,
        val skippedCount: Int? = null
    ) {
        companion object {
            @JvmStatic
            fun changed(
                sourceId: Int,
                entityTag: String?,
                localModificationDate: ZonedDateTime,
                onlineModificationDate: ZonedDateTime,
                sizeGeneration: Int,
                skippedCount: Int
            ) = SourceCommit(
                sourceId, entityTag, localModificationDate, onlineModificationDate, sizeGeneration,
                replaceEntityTag = true, skippedCount = skippedCount
            )

            // A 304 clears stale errors without renewing the date of the last body fetch.
            @JvmStatic
            fun unchanged(sourceId: Int) = SourceCommit(sourceId, null, null, null, -1, false)

            @JvmStatic
            fun unchanged(
                sourceId: Int,
                entityTag: String?,
                localModificationDate: ZonedDateTime,
                onlineModificationDate: ZonedDateTime,
                sizeGeneration: Int
            ) = SourceCommit(
                sourceId, entityTag, localModificationDate, onlineModificationDate, sizeGeneration,
                replaceEntityTag = false
            )
        }
    }

    private class SourceFailure private constructor(val sourceId: Int, val errorMessage: String) {
        companion object {
            fun of(sourceId: Int, errorMessage: String) = SourceFailure(sourceId, errorMessage)
        }
    }

    private class TargetedSourceUpdate private constructor(
        val source: HostsSource,
        val activeGeneration: Int = -1,
        val stagingGeneration: Int = -1,
        val sourceCommit: SourceCommit? = null,
        val requiresRuntimeRebuild: Boolean = true,
        val clearSource: Boolean = false
    ) {
        val sourceId: Int get() = source.id

        fun hasStagedGeneration(): Boolean = stagingGeneration >= 0

        companion object {
            @JvmStatic
            fun changed(
                source: HostsSource, activeGeneration: Int, stagingGeneration: Int, sourceCommit: SourceCommit
            ) = TargetedSourceUpdate(source, activeGeneration, stagingGeneration, sourceCommit)

            @JvmStatic
            fun disabled(source: HostsSource) = TargetedSourceUpdate(source, clearSource = true)

            @JvmStatic
            fun metadataOnly(source: HostsSource, sourceCommit: SourceCommit) = TargetedSourceUpdate(
                source, sourceCommit = sourceCommit, requiresRuntimeRebuild = false
            )
        }
    }

    private fun carryForwardPreviousGeneration(source: HostsSource, importGeneration: Int): Boolean =
        carryForwardPreviousGeneration(source, importGeneration, null)

    private fun carryForwardPreviousGeneration(
        source: HostsSource,
        importGeneration: Int,
        sqlDeduper: SqlUpdateDeduper?
    ): Boolean {
        val oldGeneration = importGeneration - 1
        if (oldGeneration < 0) return false
        val activeRows = hostListItemDao.countSourceHostsForGeneration(source.getId(), oldGeneration)
        // A successfully fetched, empty list is different from a list that never synced.
        if (activeRows <= 0 && source.getLocalModificationDate() == null) {
            Timber.w("Cannot carry forward source %d: no previous active rows.", source.id)
            return false
        }
        if (sqlDeduper != null) {
            sqlDeduper.copyUnseenSourceGeneration(source.getId(), oldGeneration, importGeneration)
            val copiedRows = hostListItemDao.countSourceHostsForGeneration(source.getId(), importGeneration)
            if (activeRows <= 0 || copiedRows != 0) return true
            Timber.w("Falling back to direct carry-forward for source %d.", source.id)
        }

        hostListItemDao.copySourceGenerationReplacingTarget(source.getId(), oldGeneration, importGeneration)
        copyRootExportStageFromHostsListsReplacingTarget(source.getId(), importGeneration)
        return true
    }

    private fun promoteStagedSourceGeneration(sourceId: Int, activeGeneration: Int, stagingGeneration: Int) {
        hostListItemDao.replaceSourceGeneration(sourceId, stagingGeneration, activeGeneration)
        val db = database.openHelper.writableDatabase
        SqlUpdateDeduper.clearRootExportStage(db, sourceId, activeGeneration)
        db.compileStatement(
            "UPDATE root_host_entries_stage SET generation = ? WHERE id IN " +
                "(SELECT id FROM root_host_entries_stage WHERE source_id = ? AND generation = ? LIMIT $RULE_WRITE_BATCH)"
        ).use { statement ->
            statement.bindLong(1, activeGeneration.toLong())
            statement.bindLong(2, sourceId.toLong())
            statement.bindLong(3, stagingGeneration.toLong())
            drainRuleBatches { statement.executeUpdateDelete() }
        }
    }

    private fun copyRootExportStageFromHostsListsReplacingTarget(sourceId: Int, generation: Int) {
        val db = database.openHelper.writableDatabase
        SqlUpdateDeduper.clearRootExportStage(db, sourceId, generation)
        if (!vpnMode.asBoolean) SqlUpdateDeduper.stageRootExportCandidates(db, sourceId, generation)
    }

    /** Reduce fsync frequency only for the import window, including scratch-table setup and teardown. */
    private inline fun <T> withImportPragmas(db: SupportSQLiteDatabase, block: () -> T): T {
        try {
            db.execSQL("PRAGMA synchronous=NORMAL")
        } catch (t: Throwable) {
            Timber.w(t, "Failed to apply import pragmas")
        }
        try {
            return block()
        } finally {
            try {
                db.execSQL("PRAGMA synchronous=FULL")
            } catch (t: Throwable) {
                Timber.w(t, "Failed to restore import pragmas")
            }
        }
    }

    /** Refresh one source or clear its cache if disabled. Queued refreshes use [retrieveHostsSourceWithReceipt]. */
    @Throws(HostErrorException::class)
    open fun retrieveHostsSource(sourceId: Int) {
        retrieveTarget(sourceId, enabledOnly = false)
    }

    /** Return no receipt if the target is disabled or its download inputs changed before publication. */
    @Throws(HostErrorException::class)
    open fun retrieveHostsSourceWithReceipt(sourceId: Int): String? =
        retrieveTarget(sourceId, enabledOnly = true)

    private fun retrieveTarget(sourceId: Int, enabledOnly: Boolean): String? {
        beginUpdateOperation("retrieveHostsSource")
        try {
            val source = findTargetSource(sourceId) ?: return null
            if (!source.isEnabled) {
                if (!enabledOnly) {
                    finalizeStagedSourceGenerations(listOf(TargetedSourceUpdate.disabled(source)))
                    updateAvailable.postValue(false)
                    postProgress(1, 1, sourceLabel(source), 10000, 100)
                }
                return null
            }
            val receipt = SourceApplyState.fingerprint(listOf(source))
            retrieveHostsSource(source, true)
            // A synchronous cache refresh can outlast the selection that was just published.
            if (enabledOnly) {
                val current = findTargetSource(sourceId) ?: return null
                if (SourceApplyState.fingerprint(listOf(current)) != receipt) return null
            }
            return receipt
        } catch (_: SelectionChanged) {
            updateStatus.clear()
            progress.postValue(Progress.idle())
            return null
        } finally {
            finishUpdateOperation()
        }
    }

    /** Skip already-disabled IDs. A change to a staged target aborts the batch for retry. */
    @Throws(HostErrorException::class)
    open fun retrieveHostsSources(sourceIds: List<Int>) {
        if (sourceIds.isEmpty()) return
        val uniqueSourceIds = LinkedHashSet(sourceIds)
        val finalizationUpdates = ArrayList<TargetedSourceUpdate>()
        var runtimeRebuildRequired = false
        beginUpdateOperation("retrieveHostsSources(list)")
        try {
            for (sourceId in uniqueSourceIds) {
                val source = findTargetSource(sourceId) ?: continue
                if (!source.isEnabled) continue
                val update = retrieveHostsSource(source, false) ?: continue
                if (update.requiresRuntimeRebuild) runtimeRebuildRequired = true
                finalizationUpdates.add(update)
            }
            if (finalizationUpdates.isEmpty()) return
            finalizeStagedSourceGenerations(finalizationUpdates)
            updateAvailable.postValue(false)
            postProgress(uniqueSourceIds.size, uniqueSourceIds.size, null, 10000, 100)
        } catch (e: Exception) {
            if (e !is HostErrorException && e !is RuntimeException) throw e
            cleanupStagedSourceGenerations(finalizationUpdates)
            if (e is SelectionChanged) {
                updateStatus.clear()
                progress.postValue(Progress.idle())
            } else if (runtimeRebuildRequired) {
                syncHostEntries()
            }
            throw e
        } finally {
            finishUpdateOperation()
        }
    }

    private fun findTargetSource(sourceId: Int): HostsSource? {
        val source = hostsSourceDao.getById(sourceId).orElse(null) ?: return null
        if (source.getId() == HostsSource.USER_SOURCE_ID) return null
        if (source.isEnabled() && source.getType() != URL && source.getType() != FILE) {
            Timber.w("Hosts source type is not supported.")
            return null
        }
        return source
    }

    @Throws(HostErrorException::class)
    private fun retrieveHostsSource(source: HostsSource, syncAfter: Boolean): TargetedSourceUpdate? {
        val sourceId = source.getId()
        postProgress(0, 1, sourceLabel(source), 0, 0)
        if (source.getType() == URL && isDeviceOffline()) throw HostErrorException(NO_CONNECTION)

        val now = ZonedDateTime.now()
        val writableDb = database.openHelper.writableDatabase
        var runtimeRebuiltWithPromotion = false
        var stagedUpdate: TargetedSourceUpdate? = null
        withImportPragmas(writableDb) {
            val activeGeneration = ensureAndGetActiveGeneration(writableDb)
            val stagingGeneration = activeGeneration + 1
            val sqlDeduper = SqlUpdateDeduper(writableDb, stageForRoot = !vpnMode.asBoolean)
            try {
                val download = when (source.getType()) {
                    URL -> downloadToTempFile(source) { label, withinFraction ->
                        val withinPercent = (withinFraction * 100.0).toInt()
                        val basisPoints = (withinFraction.coerceIn(0.0, 0.999) * 10000.0).toInt()
                        postProgress(0, 1, label, basisPoints, withinPercent)
                    }
                    FILE -> null
                    else -> {
                        Timber.w("Hosts source type is not supported.")
                        return null
                    }
                }
                try {
                    if (download != null && !download.success) {
                        throw DownloadFailure(download.errorMessage ?: "Download failed")
                    }
                    val update = if (download?.notModified == true) {
                        // A 304 acknowledges success but cannot renew the date of the last body fetch.
                        TargetedSourceUpdate.metadataOnly(source, SourceCommit.unchanged(sourceId))
                    } else {
                        // Avoid parsing a large body already superseded during the request.
                        if (download != null) requireCurrentTarget(source)
                        val commit = stageTargetBody(
                            source, download, activeGeneration, stagingGeneration, sqlDeduper, now
                        )
                        TargetedSourceUpdate.changed(source, activeGeneration, stagingGeneration, commit)
                    }
                    if (syncAfter) {
                        finalizeStagedSourceGenerations(listOf(update))
                        runtimeRebuiltWithPromotion = update.requiresRuntimeRebuild
                    } else {
                        stagedUpdate = update
                    }
                } finally {
                    download?.cleanup()
                }
            } catch (e: Exception) {
                if (e !is IOException && e !is RuntimeException && e !is SelectionChanged) throw e
                hostListItemDao.clearSourceHostsForGeneration(sourceId, stagingGeneration)
                SqlUpdateDeduper.clearRootExportStage(writableDb, sourceId, stagingGeneration)
                if (e is SelectionChanged) throw e
                database.runInTransaction(Runnable {
                    requireCurrentTarget(source)
                    hostsSourceDao.updateDownloadError(sourceId, sourceError(source, e))
                })
                Timber.w("Failed to retrieve source %d: %s", sourceId, e.javaClass.simpleName)
                throw HostErrorException(DOWNLOAD_FAILED)
            } finally {
                dropImportTables(sqlDeduper)
            }
        }
        if (syncAfter) {
            // A changed source already invalidated the caches as part of promotion.
            if (!runtimeRebuiltWithPromotion) syncHostEntries()
            updateAvailable.postValue(false)
        }
        postProgress(1, 1, sourceLabel(source), 10000, 100)
        return stagedUpdate
    }

    /** Read a local provider or the completed GET into staging. Sizes refer to the promoted rows. */
    @Throws(IOException::class)
    private fun stageTargetBody(
        source: HostsSource,
        download: DownloadResult?,
        activeGeneration: Int,
        stagingGeneration: Int,
        sqlDeduper: SqlUpdateDeduper,
        now: ZonedDateTime
    ): SourceCommit {
        val skipped: Int
        val observed = if (download == null) {
            skipped = readSourceFile(source, stagingGeneration, sqlDeduper)
            getHostsSourceLastUpdate(source)
        } else {
            skipped = download.openReader().use { reader ->
                parseSourceInputStream(source, reader, stagingGeneration, sqlDeduper)
            }
            download.onlineModificationDate
        }
        val online = observed ?: now
        val local = if (online.isAfter(now)) online else now
        return SourceCommit.changed(source.getId(), download?.entityTag, local, online, activeGeneration, skipped)
    }

    /** Synchronize runtime entries after source edits or user-rule changes. */
    open fun syncHostEntries() {
        // The caller already committed. Do not keep serving the old LRU during a rebuild.
        invalidateVpnRulesCache()
        val sync = StatusPublisher()
        sync.publish(R.string.status_sync_database)
        try {
            rebuildRuntimeCaches()
        } finally {
            sync.clear()
        }
    }

    // Room shares this DAO across models. Only cache builders compete for its scratch tables;
    // publication can still invalidate an in-flight build without waiting on this monitor.
    private fun rebuildRuntimeCaches() = synchronized(hostEntryDao) {
        val db = database.openHelper.writableDatabase
        withImportPragmas(db) {
            if (vpnMode.asBoolean) hostEntryDao.rebuildVpnRuntime(db)
            else hostEntryDao.rebuildFromActiveGeneration(db)
        }
    }

    private fun invalidateVpnRulesCache() {
        (context.applicationContext as? AdAwayApplication)?.invalidateVpnRulesCache()
    }

    /** Active hosts_lists rows are authoritative. A cache failure cannot roll back a publish. */
    private fun scheduleRuntimeCacheRefresh() {
        if (!runtimeCacheRefreshQueued.compareAndSet(false, true)) return
        try {
            AppExecutors.getInstance().diskIO().execute {
                // diskIO is serial. Coalesce requests until we start, then allow one trailing pass.
                runtimeCacheRefreshQueued.set(false)
                val startedMs = SystemClock.elapsedRealtime()
                try {
                    rebuildRuntimeCaches()
                    Timber.i("Runtime cache refresh completed in %dms", SystemClock.elapsedRealtime() - startedMs)
                } catch (e: RuntimeException) {
                    Timber.w(e, "Runtime cache refresh failed; active hosts_lists truth remains authoritative.")
                }
            }
        } catch (e: RuntimeException) {
            runtimeCacheRefreshQueued.set(false)
            throw e
        }
    }

    @Synchronized
    private fun getHttpClient(): OkHttpClient {
        cachedHttpClient?.let { return it }
        val dispatcher = Dispatcher().apply {
            maxRequests = DOWNLOAD_PARALLELISM * 2
            maxRequestsPerHost = DOWNLOAD_PARALLELISM
        }
        cachedHttpClient = SourceHttpPolicy.newClientBuilder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(DOWNLOAD_PARALLELISM * 2, 5, TimeUnit.MINUTES))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .cache(Cache(File(context.cacheDir, "okhttp"), CACHE_SIZE))
            .build()
        return checkNotNull(cachedHttpClient)
    }

    /** Metadata-only requests have shorter deadlines and their own connection pool. */
    @Synchronized
    private fun getHeadClient(): OkHttpClient {
        cachedHeadClient?.let { return it }
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 8
        }
        cachedHeadClient = SourceHttpPolicy.newClientBuilder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(64, 1, TimeUnit.MINUTES))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
        return checkNotNull(cachedHeadClient)
    }

    /** Share the cached client with the FilterLists.com directory importer. */
    open fun getHttpClientForUi(): OkHttpClient = getHttpClient()

    private fun interface DownloadProgress {
        fun onProgress(label: String, withinFraction: Double)
    }

    private fun downloadToTempFile(source: HostsSource, progress: DownloadProgress?): DownloadResult {
        updateStatus.publish(R.string.status_download_source, sourceLabel(source))
        val request = getRequestFor(source, context).build()
        val call = getHttpClient().newCall(request)
        var tmp: File? = null
        activeDownloads.add(call)
        try {
            executeDownload(call).use { response ->
                if (response.code == HTTP_NOT_MODIFIED) {
                    if (request.header(IF_NONE_MATCH_HEADER) == null &&
                        request.header(IF_MODIFIED_SINCE_HEADER) == null
                    ) {
                        return DownloadResult.failed(source, "Unexpected HTTP 304 without a validator")
                    }
                    return DownloadResult.notModified(source)
                }
                if (response.code != HTTP_OK) {
                    return DownloadResult.failed(source, "HTTP " + response.code)
                }
                val body: ResponseBody? = response.body
                if (body == null) return DownloadResult.failed(source, "Empty response body")

                val entityTag = response.header(ENTITY_TAG_HEADER)
                val lastModified = response.header(LAST_MODIFIED_HEADER)?.let {
                    try {
                        ZonedDateTime.parse(it, RFC_1123_DATE_TIME)
                    } catch (_: DateTimeParseException) {
                        null
                    }
                }
                val file = File.createTempFile("adaway-src-", ".txt", context.cacheDir)
                tmp = file
                copyDownload(body, file, source, progress)
                return DownloadResult.success(source, file, entityTag, lastModified)
            }
        } catch (e: Exception) {
            if (e !is IOException && e !is RuntimeException) throw e
            Timber.w("Download failed for source %d: %s", source.id, e.javaClass.simpleName)
            tmp?.delete()
            return DownloadResult.failed(source, sourceError(source, e))
        } finally {
            activeDownloads.remove(call)
        }
    }

    @Throws(IOException::class)
    private fun executeDownload(call: Call): Response {
        if (Thread.currentThread().isInterrupted) {
            call.cancel()
            throw IOException("Hosts source download interrupted")
        }
        return call.execute()
    }

    /** Enforce the size limit for both declared and streamed (including decoded) content. */
    @Throws(IOException::class)
    private fun copyDownload(body: ResponseBody, file: File, source: HostsSource, progress: DownloadProgress?) {
        val contentLength = body.contentLength()
        if (contentLength > MAX_SOURCE_BYTES) {
            throw DownloadFailure("Hosts source exceeds $MAX_SOURCE_BYTES bytes")
        }
        var totalRead = 0L
        body.byteStream().use { input ->
            FileOutputStream(file).use { output ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (Thread.currentThread().isInterrupted) {
                        throw IOException("Hosts source download interrupted")
                    }
                    if (totalRead > MAX_SOURCE_BYTES - read) {
                        throw DownloadFailure("Hosts source exceeds $MAX_SOURCE_BYTES bytes")
                    }
                    output.write(buffer, 0, read)
                    totalRead += read
                    if (progress != null) {
                        val fraction = if (contentLength > 0L) {
                            totalRead.toDouble() / contentLength
                        } else {
                            1.0 - exp(-totalRead / 750_000.0)
                        }
                        progress.onProgress(sourceLabel(source), fraction.coerceIn(0.0, 0.999))
                    }
                }
                output.flush()
            }
        }
    }

    // Labels can be URLs. Provider and HTTP exception messages can contain the entire request.
    private fun sourceLabel(source: HostsSource) = "#${source.id}"

    private class DownloadFailure(val reason: String) : IOException(reason)

    private fun sourceError(source: HostsSource, error: Throwable): String = when {
        error is DownloadFailure -> error.reason
        error is SourceLoader.UnsupportedRulesException -> error.message ?: "Unsupported rules"
        error is SecurityException && source.getType() == FILE &&
            error.message.orEmpty().startsWith(PROVIDER_DENIAL) && error.message.orEmpty().endsWith(DOCUMENT_GRANT) ->
            // Preserve only the picker-grant denial recognized by CategorizedSourcesAdapter.
            PROVIDER_DENIAL + "[redacted]" + DOCUMENT_GRANT
        error is SQLiteException -> "Database update failed"
        source.getType() == FILE -> "Could not read hosts file"
        else -> "Download failed"
    }

    private class DownloadResult private constructor(
        val source: HostsSource,
        val success: Boolean,
        val notModified: Boolean = false,
        val tmpFile: File? = null,
        val entityTag: String? = null,
        val onlineModificationDate: ZonedDateTime? = null,
        val errorMessage: String? = null
    ) {
        @Throws(IOException::class)
        fun openReader(): BufferedReader {
            val file = tmpFile ?: throw IOException("No temp file")
            return BufferedReader(InputStreamReader(FileInputStream(file)))
        }

        fun cleanup() {
            tmpFile?.delete()
        }

        companion object {
            fun notModified(source: HostsSource) = DownloadResult(
                source, success = true, notModified = true, onlineModificationDate = source.getOnlineModificationDate()
            )

            fun failed(source: HostsSource, errorMessage: String? = null) =
                DownloadResult(source, success = false, errorMessage = errorMessage)

            fun success(source: HostsSource, tmpFile: File, entityTag: String?, onlineModificationDate: ZonedDateTime?) =
                DownloadResult(
                    source, success = true, tmpFile = tmpFile, entityTag = entityTag,
                    onlineModificationDate = onlineModificationDate
                )
        }
    }

    @Throws(IOException::class)
    private fun readSourceFile(
        hostsSource: HostsSource, generation: Int, sqlDeduper: SqlUpdateDeduper,
        onBatchInserted: LongConsumer? = null
    ): Int {
        updateStatus.publish(R.string.status_read_source, sourceLabel(hostsSource))
        val input = context.contentResolver.openInputStream(Uri.parse(hostsSource.getUrl()))
            ?: throw IOException("Content provider returned no stream")
        return input.use {
            BufferedReader(InputStreamReader(it)).use { reader ->
                parseSourceInputStream(hostsSource, reader, generation, sqlDeduper, onBatchInserted)
            }
        }
    }

    private fun parseSourceInputStream(
        hostsSource: HostsSource, reader: BufferedReader, generation: Int, sqlDeduper: SqlUpdateDeduper,
        onBatchInserted: LongConsumer? = null
    ): Int {
        updateStatus.publish(R.string.status_parse_source, sourceLabel(hostsSource))
        val started = SystemClock.elapsedRealtime()
        val db = database.openHelper.writableDatabase
        val skippedCount = SourceLoader(hostsSource, generation).parse(
            reader,
            hostListItemDao,
            db,
            onBatchInserted,
            sqlDeduper
        )
        Timber.i("Parsed source %d in %ds", hostsSource.id, (SystemClock.elapsedRealtime() - started) / 1000)
        return skippedCount
    }

    open fun enableAllSources(): Boolean {
        var updated = false
        for (source in hostsSourceDao.getAll()) {
            if (!source.isEnabled()) {
                hostsSourceDao.toggleEnabled(source)
                updated = true
            }
        }
        return updated
    }

    // The writer is exclusive, but standalone rebuilds and metadata checks can overlap it.
    // Track ownership at enqueue time: LiveData.value may still describe an earlier post.
    private inner class StatusPublisher {
        fun requireCurrent() = synchronized(state) {
            if (statusOwner !== this) throw HostErrorException(UPDATE_IN_PROGRESS)
        }

        fun publish(@StringRes stateResId: Int, vararg details: Any?) = synchronized(state) {
            statusOwner = this
            state.postValue(OperationStatus(stateResId, *details))
        }

        fun clear() = synchronized(state) {
            if (statusOwner === this) {
                statusOwner = null
                state.postValue(null)
            }
        }
    }

    private fun postProgress(done: Int, total: Int, currentLabel: String?, basisPoints: Int, currentSourcePercent: Int) {
        if (done == total && basisPoints == 10000) updateStatus.clear()
        progress.postValue(Progress(done, total, currentLabel, basisPoints, currentSourcePercent))
    }

    private fun postMultiPhaseProgress(mp: MultiPhaseProgress, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!shouldPublishFilterOperation(mp, now, force)) return

        if (mp.isStopped || mp.totalToCheck == 0) updateStatus.clear()
        progress.postValue(mp.toLegacyProgress())
        val operationState = FilterOperationState.fromMultiPhaseProgress(mp, filterOperationStartedElapsedMs, now)
        mainHandler.post {
            multiPhaseProgress.value = mp
            filterOperationState.value = operationState
        }
    }

    private fun postIdleAfterTerminal() {
        val token = terminalIdleToken.get()
        mainHandler.postDelayed({
            // Only a newer full update owns this display. Cleanup or another edit may
            // still hold the writer, and a targeted download owns only the legacy bar.
            if (terminalIdleToken.get() != token) return@postDelayed
            if (!updateInProgress.get()) progress.value = Progress.idle()
            multiPhaseProgress.value = MultiPhaseProgress.idle()
            filterOperationState.value = FilterOperationState.idle()
        }, 750L)
    }

    @Synchronized
    private fun resetFilterOperationPublisher() {
        filterOperationStartedElapsedMs = 0L
        lastFilterOperationEmitElapsedMs = 0L
        lastFilterOperationPercent = -1
        lastFilterOperationActive = false
    }

    @Synchronized
    private fun shouldPublishFilterOperation(progress: MultiPhaseProgress, nowElapsedMs: Long, force: Boolean): Boolean {
        val active = progress.totalToCheck > 0
        if (active && !lastFilterOperationActive) filterOperationStartedElapsedMs = nowElapsedMs
        val percent = if (active) progress.getOverallPercent() else 0
        val shouldPublish = force || active != lastFilterOperationActive ||
            percent != lastFilterOperationPercent || !active || progress.isPaused ||
            progress.isStopped || progress.isFinalizing || progress.isComplete ||
            nowElapsedMs - lastFilterOperationEmitElapsedMs >= FILTER_OPERATION_PROGRESS_THROTTLE_MS
        if (!shouldPublish) return false

        lastFilterOperationActive = active
        lastFilterOperationPercent = percent
        lastFilterOperationEmitElapsedMs = nowElapsedMs
        if (!active) filterOperationStartedElapsedMs = 0L
        return true
    }

    /** Legacy single-bar progress. Java observers read the fields directly. */
    class Progress(
        done: Int,
        total: Int,
        @JvmField val currentLabel: String?,
        basisPoints: Int,
        currentSourcePercent: Int
    ) {
        @JvmField val done = done.coerceAtLeast(0)
        @JvmField val total = total.coerceAtLeast(0)
        @JvmField val basisPoints = basisPoints.coerceIn(0, 10000)
        @JvmField val currentSourcePercent = currentSourcePercent.coerceIn(0, 100)

        fun isActive(): Boolean = total > 0 && basisPoints < 10000

        companion object {
            @JvmStatic
            fun idle() = Progress(0, 0, null, 0, 0)
        }
    }

    /** Whole percentages are high-water marks; the weighted double uses the raw phase counts. */
    class MultiPhaseProgress(
        @JvmField val checkedCount: Int,
        @JvmField val totalToCheck: Int,
        @JvmField val downloadedCount: Int,
        @JvmField val totalToDownload: Int,
        @JvmField val downloadQueued: Int,
        @JvmField val parsedCount: Int,
        @JvmField val totalToParse: Int,
        @JvmField val parseQueued: Int,
        @JvmField val parsedHostCount: Long,
        @JvmField val schedulerTaskName: String?,
        @JvmField val isPaused: Boolean,
        @JvmField val isStopped: Boolean,
        @JvmField val isFinalizing: Boolean,
        @JvmField val isComplete: Boolean,
        @JvmField val currentLabel: String?,
        @JvmField val monotonicCheckPercent: Int,
        @JvmField val monotonicDownloadPercent: Int,
        @JvmField val monotonicParsePercent: Int,
        @JvmField val monotonicOverallPercent: Int
    ) {
        fun isActive(): Boolean = totalToCheck > 0 && (
            isStopped || isFinalizing || isComplete ||
                getCheckPercent() < 100 || getDownloadPercent() < 100 || getParsePercent() < 100
            )

        fun getCheckPercent(): Int = monotonicCheckPercent

        fun getCheckPercentDouble(): Double = monotonicCheckPercent.toDouble()

        fun getDownloadPercent(): Int = monotonicDownloadPercent

        fun getDownloadPercentDouble(): Double =
            if (totalToDownload > 0) minOf(100.0, downloadedCount * 100.0 / totalToDownload) else 0.0

        fun getParsePercent(): Int = monotonicParsePercent

        fun getParsePercentDouble(): Double = when {
            totalToParse > 0 -> minOf(100.0, parsedCount * 100.0 / totalToParse)
            totalToDownload > 0 && downloadedCount >= totalToDownload -> 100.0
            else -> 0.0
        }

        fun getOverallPercent(): Int = monotonicOverallPercent

        fun getOverallPercentDouble(): Double {
            val check = if (totalToCheck > 0) minOf(100.0, checkedCount * 100.0 / totalToCheck) else 0.0
            return minOf(100.0, check * 0.30 + getDownloadPercentDouble() * 0.40 + getParsePercentDouble() * 0.30)
        }

        fun toLegacyProgress(): Progress {
            if (totalToCheck <= 0) return Progress.idle()
            val basisPoints = checkedCount * 10000 / totalToCheck
            return Progress(checkedCount, totalToCheck, currentLabel, basisPoints, getDownloadPercent())
        }

        companion object {
            @JvmStatic
            fun idle() = MultiPhaseProgress(
                0, 0, 0, 0, 0, 0, 0, 0, 0L, null, false, false, false, false, null, 0, 0, 0, 0
            )
        }
    }

    /** Counters are shared by the coordinator, download workers and the import writer. */
    class MultiPhaseProgressBuilder {
        private val checkedCount = AtomicInteger()
        private val totalToCheck = AtomicInteger()
        private val downloadedCount = AtomicInteger()
        private val totalToDownload = AtomicInteger()
        private val downloadQueued = AtomicInteger()
        private val parsedCount = AtomicInteger()
        private val totalToParse = AtomicInteger()
        private val parseQueued = AtomicInteger()
        private val parsedHostCount = AtomicLong()
        private val maxCheckPercent = AtomicInteger()
        private val maxDownloadPercent = AtomicInteger()
        private val maxParsePercent = AtomicInteger()
        private val maxOverallPercent = AtomicInteger()

        @Volatile private var schedulerTaskName: String? = null
        @Volatile private var isPaused = false
        @Volatile private var isStopped = false
        @Volatile private var isFinalizing = false
        @Volatile private var isComplete = false
        @Volatile private var currentLabel: String? = null

        fun setTotalToCheck(total: Int) = totalToCheck.set(total)

        fun incrementChecked(): Int = checkedCount.incrementAndGet()

        fun incrementTotalToDownload() {
            totalToDownload.incrementAndGet()
            downloadQueued.incrementAndGet()
        }

        fun incrementDownloaded(): Int {
            downloadQueued.decrementAndGet()
            return downloadedCount.incrementAndGet()
        }

        fun setTotalToParse(total: Int) {
            totalToParse.accumulateAndGet(total, ::maxOf)
            parseQueued.set(totalToParse.get() - parsedCount.get())
        }

        fun incrementTotalToParse() {
            totalToParse.incrementAndGet()
            parseQueued.incrementAndGet()
        }

        fun incrementParsed(): Int {
            parseQueued.decrementAndGet()
            return parsedCount.incrementAndGet()
        }

        fun addParsedHosts(count: Long) {
            parsedHostCount.addAndGet(count)
        }

        fun getParsedHostCount(): Long = parsedHostCount.get()

        fun setSchedulerTaskName(name: String?) {
            schedulerTaskName = name
        }

        fun setPaused(paused: Boolean) {
            isPaused = paused
        }

        fun setStopped(stopped: Boolean) {
            isStopped = stopped
        }

        fun setFinalizing(finalizing: Boolean) {
            isFinalizing = finalizing
        }

        fun setComplete(complete: Boolean) {
            isComplete = complete
        }

        fun setCurrentLabel(label: String?) {
            currentLabel = label
        }

        fun isPaused(): Boolean = isPaused
        fun isStopped(): Boolean = isStopped
        fun isFinalizing(): Boolean = isFinalizing
        fun isComplete(): Boolean = isComplete

        fun build(): MultiPhaseProgress {
            val checks = totalToCheck.get()
            val downloads = totalToDownload.get()
            val parses = totalToParse.get()
            val checked = checkedCount.get()
            val downloaded = downloadedCount.get()
            val parsed = parsedCount.get()
            val check = if (checks > 0) minOf(100, checked * 100 / checks) else 0
            val download = if (downloads > 0) minOf(100, downloaded * 100 / downloads) else 0
            val parse = when {
                parses > 0 -> minOf(100, parsed * 100 / parses)
                downloads > 0 && downloaded >= downloads -> 100
                else -> 0
            }
            val overall = minOf(100.0, check * 0.30 + download * 0.40 + parse * 0.30).toInt()

            // Totals can grow after work has started. Never move the displayed bars backwards.
            maxCheckPercent.accumulateAndGet(check, ::maxOf)
            maxDownloadPercent.accumulateAndGet(download, ::maxOf)
            maxParsePercent.accumulateAndGet(parse, ::maxOf)
            maxOverallPercent.accumulateAndGet(overall, ::maxOf)
            return MultiPhaseProgress(
                checked, checks,
                downloaded, downloads, downloadQueued.get(),
                parsed, parses, parseQueued.get(), parsedHostCount.get(),
                schedulerTaskName, isPaused, isStopped, isFinalizing, isComplete, currentLabel,
                maxCheckPercent.get(), maxDownloadPercent.get(), maxParsePercent.get(), maxOverallPercent.get()
            )
        }

        fun reset() {
            checkedCount.set(0)
            totalToCheck.set(0)
            downloadedCount.set(0)
            totalToDownload.set(0)
            downloadQueued.set(0)
            parsedCount.set(0)
            totalToParse.set(0)
            parseQueued.set(0)
            parsedHostCount.set(0L)
            maxCheckPercent.set(0)
            maxDownloadPercent.set(0)
            maxParsePercent.set(0)
            maxOverallPercent.set(0)
            schedulerTaskName = null
            isPaused = false
            isStopped = false
            isFinalizing = false
            isComplete = false
            currentLabel = null
        }
    }

    companion object {
        private const val FILTER_OPERATION_PROGRESS_THROTTLE_MS = 250L
        private const val CACHE_SIZE = 250L * 1024 * 1024
        private val CPU_CORES = Runtime.getRuntime().availableProcessors()
        private val DOWNLOAD_PARALLELISM = (CPU_CORES * 4).coerceIn(12, 32)

        // SourceLoader can parse lines concurrently, but only one may write to SQLite at a time.
        const val PARSER_THREADS_PER_SOURCE = 2
        private const val IMPORT_WRITER_PARALLELISM = 1
        const val MAX_SOURCE_BYTES = 512L * 1024 * 1024

        private const val LAST_MODIFIED_HEADER = "Last-Modified"
        private const val IF_NONE_MATCH_HEADER = "If-None-Match"
        private const val IF_MODIFIED_SINCE_HEADER = "If-Modified-Since"
        private const val ENTITY_TAG_HEADER = "ETag"
        private const val PROVIDER_DENIAL = "Permission Denial: opening provider "
        private const val DOCUMENT_GRANT = " requires that you obtain access using ACTION_OPEN_DOCUMENT or related APIs"

        @JvmStatic
        fun recordRemoteObservation(
            source: HostsSource,
            observed: ZonedDateTime?,
            save: Consumer<ZonedDateTime>
        ): ZonedDateTime? {
            if (observed != null) {
                save.accept(observed)
                return observed
            }
            // Preserve a known pending update; otherwise leave the weekly fallback in charge.
            return if (source.hasNewerOnlineCopy()) source.getOnlineModificationDate() else null
        }

        @JvmStatic
        @JvmOverloads
        fun getRequestFor(source: HostsSource, context: Context? = null): Request.Builder {
            val url = FilterListCatalog.downloadUrl(context, source)
            val request = Request.Builder().url(url)
            // Never forward an old origin's validators or trust cached redirect IPs (ATK-10).
            if (FilterListCatalog.hasMoved(source.url) || source.isRedirectEnabled()) {
                return request.cacheControl(CacheControl.FORCE_NETWORK)
            }

            // A date learned by a metadata check cannot validate a body we have not fetched.
            val local: ZonedDateTime? = source.getLocalModificationDate()
            if (local == null || local.isBefore(ZonedDateTime.now().minusDays(7)) ||
                source.hasNewerOnlineCopy() || source.getLastDownloadError() != null
            ) {
                return request.cacheControl(CacheControl.FORCE_NETWORK)
            }
            source.getEntityTag()?.let { request.header(IF_NONE_MATCH_HEADER, it) }
            source.getOnlineModificationDate()?.let {
                request.header(IF_MODIFIED_SINCE_HEADER, it.format(RFC_1123_DATE_TIME))
            }
            return request
        }
    }
}
