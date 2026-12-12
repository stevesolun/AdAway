package org.adaway.ui.hosts

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.helper.NotificationHelper
import org.adaway.model.source.FilterListCompatibility
import org.adaway.model.source.FilterListsDirectoryApi
import org.adaway.model.source.FilterListsDirectoryApi.ListDetails
import org.adaway.model.source.FilterListsDirectoryApi.ListSummary
import org.adaway.model.source.FilterListsSourceMetadata
import org.adaway.model.source.SourceUpdateService
import org.adaway.ui.discover.RemovalTarget
import org.adaway.ui.home.HomeActivity
import org.adaway.util.AppExecutors
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.floor

/**
 * Background "Subscribe to all" job for FilterLists.
 * Shows a progress notification and posts a completion notification when finished.
 */
open class FilterListsSubscribeAllWorker(context: Context, params: WorkerParameters) :
    Worker(context, params) {
    private var lastEmittedDone = -1

    // WorkManager progress is asynchronous. Only submit increasing counts within a run.
    private fun emitProgress(done: Int, total: Int, currentId: Int, currentName: String?) {
        if (done <= lastEmittedDone) return
        lastEmittedDone = done
        setProgressAsync(
            Data.Builder()
                .putInt(PROGRESS_DONE, done)
                .putInt(PROGRESS_TOTAL, total)
                .putInt(PROGRESS_CURRENT_ID, currentId)
                .putString(PROGRESS_CURRENT_NAME, currentName)
                .build(),
        )
    }

    override fun doWork(): Result {
        val context = applicationContext
        val notificationManager = context.getSystemService(NotificationManager::class.java)
            ?: return Result.failure()
        val dependencies = sDependencies
        val prefs = dependencies.getCachePreferences(context)
        val run = synchronized(RUN_LOCK) {
            val prepared = prefs.getString(KEY_RUN, null)
            // Older requests used an unrelated random generation. For bound requests,
            // a missing active ID means the latest command has already finished.
            if (prefs.getBoolean(KEY_RUN_IS_WORK_ID, false) && prepared != id.toString()) {
                return Result.failure()
            }
            prepared ?: id.toString().also {
                prefs.edit().putString(KEY_RUN, it).apply()
            }
        }
        val pendingUrls = LinkedHashMap<String, String>()
        val recorder = dependencies.createRecorder(context)
        recorder.beforeFlush = {
            synchronized(RUN_LOCK) {
                // A superseded run must not flush inserts or URLs into the next one.
                if (prefs.getString(KEY_RUN, null) != run) null else {
                    publishUrls(prefs, pendingUrls)
                    prefs.getStringSet(KEY_REMOVED_IDS, null).orEmpty()
                }
            }
        }
        val api = dependencies.createDirectoryClient(context)
        var retrying = false

        fun ownsRun() = prefs.getString(KEY_RUN, null) == run

        fun finishCancelled(pool: ExecutorService? = null): Result {
            val output = finalizeCancelledRun(pool, prefs, recorder, run) {
                notificationManager.cancel(NOTIFICATION_ID)
            }
            return Result.failure(output)
        }

        try {
            synchronized(RUN_LOCK) {
                if (!ownsRun()) return Result.failure(recorder.finish(true))
                notificationManager.cancel(RESULT_NOTIFICATION_TAG, NOTIFICATION_ID)
                // Start foreground work before looking up the directory so the UI can show progress.
                setForegroundAsync(
                    ForegroundInfo(
                        NOTIFICATION_ID,
                        buildProgressNotification(context, 0, 0, context.getString(R.string.filterlists_import)),
                        getForegroundServiceType(),
                    ),
                )
            }
            setProgressAsync(
                Data.Builder()
                    .putInt(PROGRESS_DONE, 0)
                    .putInt(PROGRESS_TOTAL, 0)
                    .putInt(PROGRESS_CURRENT_ID, -1)
                    .putString(PROGRESS_CURRENT_NAME, "Preparing\u2026")
                    .build(),
            )

            val input = inputData
            val scopeIds = try {
                readScopeIds(prefs, input)
            } catch (e: IllegalStateException) {
                // Never turn an unavailable explicit selection into the entire directory.
                synchronized(RUN_LOCK) {
                    if (ownsRun() && !isCancellationRequested(prefs)) {
                        notificationManager.notify(
                            RESULT_NOTIFICATION_TAG, NOTIFICATION_ID,
                            baseBuilder(context)
                                .setContentTitle(context.getString(R.string.notification_filterlists_subscribe_all_title))
                                .setContentText("Selection unavailable. Select lists and try again.")
                                .setAutoCancel(true)
                                .build(),
                        )
                    }
                }
                return Result.failure()
            }
            val retryMissing = input.getBoolean(INPUT_RETRY_NO_URL, false)
            if (retryMissing && scopeIds != null) {
                recorder.retainPendingRetryIds(scopeIds)
            }
            fun shouldStop() = isCancellationRequested(prefs) || !ownsRun()
            if (shouldStop()) return finishCancelled()
            val lists = filterListsForScope(
                api.getLists(),
                input.getString(INPUT_QUERY),
                input.getInt(INPUT_TAG_ID, 0),
                input.getInt(INPUT_LANGUAGE_ID, 0),
                input.getBoolean(INPUT_COMPATIBLE_ONLY, false),
                scopeIds,
            )
            val total = lists.size
            var done = 0
            lastEmittedDone = -1
            fun publishProgress(id: Int, name: String?) {
                synchronized(RUN_LOCK) {
                    if (!ownsRun()) return
                    emitProgress(done, total, id, name)
                    notificationManager.notify(NOTIFICATION_ID, buildProgressNotification(context, done, total, name))
                }
            }
            if (shouldStop()) return finishCancelled()
            publishProgress(-1, null)

            fun advanceProgress(id: Int, name: String?) {
                done++
                if (shouldEmitProgressUpdate(done, total)) publishProgress(id, name)
            }

            val pool = Executors.newFixedThreadPool(MAX_PARALLEL_DETAILS)
            val completion = ExecutorCompletionService<Resolved>(pool)
            val resolving = HashMap<Future<Resolved>, ListSummary>()

            // Partition once: a row switch can fill the cache while details are in flight.
            val ready = ArrayList<Pair<ListSummary, String?>>()
            for (summary in lists) {
                if (shouldStop()) return finishCancelled(pool)
                // Preserve negative entries until an explicit retry. Re-resolve nonempty
                // URLs admitted by an older policy, without erasing a newer working mirror.
                val cached = prefs.getString(KEY_URL_PREFIX + summary.id, null)
                    ?.takeIf { if (it.isEmpty()) !retryMissing else FilterListCompatibility.isUsableDownloadUrl(it) }
                if (cached == null && FilterListCompatibility.isBulkSafe(summary.syntaxIds)) {
                    resolving[completion.submit(ResolveCallable(api, summary))] = summary
                } else {
                    ready.add(summary to cached?.takeUnless { it.isEmpty() })
                }
            }

            for ((summary, url) in ready) {
                if (shouldStop()) return finishCancelled(pool)
                recorder.accept(
                    summary.id, summary.name, summary.syntaxIds, summary.tagIds, summary.languageIds, url,
                )
                advanceProgress(summary.id, summary.name)
            }

            // Process uncached details as they complete, keeping the original ID on failure.
            while (resolving.isNotEmpty()) {
                if (shouldStop()) return finishCancelled(pool)
                val future = try {
                    completion.poll(250, TimeUnit.MILLISECONDS) ?: continue
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return finishCancelled(pool)
                }
                val summary = checkNotNull(resolving.remove(future))
                val resolved = try {
                    future.get()
                } catch (e: Exception) {
                    recorder.accept(
                        summary.id, summary.name, summary.syntaxIds, summary.tagIds, summary.languageIds, null,
                    )
                    advanceProgress(-1, "Resolving\u2026")
                    continue
                }
                if (shouldStop()) return finishCancelled(pool)
                val key = KEY_URL_PREFIX + resolved.id
                val concurrentUrl = prefs.getString(key, null)?.takeIf(FilterListCompatibility::isUsableDownloadUrl)
                if (concurrentUrl == null) pendingUrls[key] = resolved.url.orEmpty()

                recorder.accept(
                    resolved.id, resolved.name, resolved.syntaxIds,
                    resolved.tagIds, resolved.languageIds, concurrentUrl ?: resolved.url,
                )
                advanceProgress(resolved.id, resolved.name)
            }

            pool.shutdownNow()
            // Room takes RUN_LOCK inside the transaction. Never wait for Room while holding it.
            recorder.flush()
            synchronized(RUN_LOCK) {
                if (!shouldStop()) {
                    persistLastRunOutcomes(prefs, recorder, false)
                    // The UI can signal cancellation even while the ledger is going to disk.
                    if (!isCancellationRequested(prefs)) {
                        notificationManager.notify(
                            RESULT_NOTIFICATION_TAG, NOTIFICATION_ID,
                            buildDoneNotification(
                                context, recorder.getSubscribed(), recorder.getAlready(),
                                recorder.getSkippedNoUrl(), recorder.getSkippedUnsupported(), recorder.getConflicts(),
                            ),
                        )
                        if (recorder.getSubscribed() > 0) dependencies.enqueueUpdateNow(context)
                        return Result.success(recorder.finish(false))
                    }
                }
            }
            return finishCancelled()
        } catch (e: IOException) {
            // Cancel either removes an already-posted alert or wins before the retry check.
            synchronized(RUN_LOCK) {
                if (ownsRun() && !explicitlyCancelled(prefs)) {
                    if (!isStopped) {
                        notificationManager.notify(
                            RESULT_NOTIFICATION_TAG, NOTIFICATION_ID, buildErrorNotification(context),
                        )
                    }
                    retrying = true
                    return Result.retry()
                }
            }
            return finishCancelled()
        } finally {
            synchronized(RUN_LOCK) {
                // Retain choices for a retry or a system interruption, not for idle browsing.
                if (!retrying && ownsRun() && (!isStopped || explicitlyCancelled(prefs))) {
                    prefs.edit().remove(KEY_RUN).remove(KEY_REMOVED_IDS).apply()
                }
            }
        }
    }

    private fun isCancellationRequested(prefs: SharedPreferences): Boolean =
        isStopped || explicitlyCancelled(prefs)

    private fun explicitlyCancelled(prefs: SharedPreferences): Boolean =
        cancelPending || prefs.getBoolean(KEY_CANCEL_REQUESTED, false)

    internal interface DirectoryClient {
        @Throws(IOException::class)
        fun getLists(): List<ListSummary>

        @Throws(IOException::class)
        fun getListDetails(id: Int): ListDetails
    }

    internal interface Dependencies {
        fun createRecorder(context: Context): SubscribeAllRecorder

        fun createDirectoryClient(context: Context): DirectoryClient

        fun getCachePreferences(context: Context): SharedPreferences

        fun enqueueUpdateNow(context: Context)
    }

    internal enum class CandidateOutcome {
        SUBSCRIBED,
        ALREADY,
        SKIPPED_CONFLICT,
        SKIPPED_NO_URL,
        SKIPPED_UNSUPPORTED,
    }

    internal class SubscribeAllRecorder private constructor(
        private val database: AppDatabase,
        initial: List<HostsSource>,
    ) {
        // Never re-add an ID that was owned at the start of this run, even if the directory
        // moved it and the user removed the original while the detail request was in flight.
        private val reservedIds = initial.mapNotNullTo(hashSetOf()) { row ->
            row.filterListId?.takeIf { RemovalTarget(row).fromDirectory }
        }
        private val existingUrls = initial.mapTo(hashSetOf()) { it.url }
        // Runs in the same transaction as the ownership check. Null means superseded.
        var beforeFlush: () -> Set<String>? = { emptySet() }
        private val pendingInsert = ArrayList<HostsSource>(BATCH_DB)
        private class Decision(
            val id: Int,
            val name: String?,
            val url: String?,
            var outcome: CandidateOutcome,
            val source: HostsSource?,
        )
        private val batch = ArrayList<Decision>(BATCH_DB)
        private val outcomeLedger = ArrayList<String>()
        private val reviewPreview = ArrayList<String>(MAX_REVIEW_PREVIEW_ENTRIES)
        private val noUrlIds = HashSet<String>()
        private val unsupportedIds = HashSet<String>()
        private var outcomeCount = 0
        private var reviewCount = 0
        private var subscribed = 0
        private var already = 0
        private var conflicts = 0
        private var skippedNoUrl = 0
        private var skippedUnsupported = 0

        fun retainPendingRetryIds(ids: IntArray) {
            // Cancellation must not erase failures that this retry has not reached yet.
            for (id in ids) {
                if (id > 0) noUrlIds.add(id.toString())
            }
        }

        fun accept(name: String?, syntaxIds: IntArray?, url: String?): CandidateOutcome =
            accept(0, name, syntaxIds, url)

        fun accept(filterListId: Int, name: String?, syntaxIds: IntArray?, url: String?): CandidateOutcome =
            accept(filterListId, name, syntaxIds, null, null, url)

        fun accept(
            filterListId: Int,
            name: String?,
            syntaxIds: IntArray?,
            tagIds: IntArray?,
            languageIds: IntArray?,
            url: String?,
        ): CandidateOutcome {
            val outcome = if (filterListId in reservedIds) {
                CandidateOutcome.ALREADY
            } else {
                applyCandidate(existingUrls, pendingInsert, filterListId, name, syntaxIds, tagIds, languageIds, url)
            }
            val source = if (outcome == CandidateOutcome.SUBSCRIBED) pendingInsert.last() else null
            source?.filterListId?.let(reservedIds::add)
            batch.add(Decision(filterListId, name, url, outcome, source))
            if (batch.size >= BATCH_DB) flush()
            return outcome
        }

        fun recordSkippedNoUrl() {
            skippedNoUrl++
            appendOutcome(CandidateOutcome.SKIPPED_NO_URL, 0, null, null)
        }

        fun flush() {
            if (batch.any { it.source != null || (it.id > 0 && it.outcome != CandidateOutcome.SKIPPED_UNSUPPORTED) }) {
                database.runInTransaction {
                    val removed = beforeFlush()
                    val dao = database.hostsSourceDao()
                    val current = RemovalTarget.matching(database, batch.map { it.id to it.source?.url })
                    val owned = current.mapNotNullTo(hashSetOf()) { row -> row.listId?.takeIf { row.fromDirectory } }
                    val urls = current.mapTo(hashSetOf()) { it.url }
                    pendingInsert.clear()
                    for (item in batch) {
                        if (item.outcome == CandidateOutcome.SKIPPED_UNSUPPORTED) continue
                        val row = item.source
                        when {
                            // A switch may also have succeeded after a failed detail lookup.
                            item.id in owned -> item.outcome = CandidateOutcome.ALREADY
                            removed == null || item.id.toString() in removed ||
                                (item.id > 0 && item.outcome == CandidateOutcome.ALREADY) ||
                                (row != null && row.url in urls) -> item.outcome = CandidateOutcome.SKIPPED_CONFLICT
                            row != null -> {
                                pendingInsert.add(row)
                                row.filterListId?.let(owned::add)
                                urls.add(row.url)
                            }
                        }
                    }
                    if (pendingInsert.isNotEmpty()) dao.insertAll(pendingInsert)
                }
            }
            // Keep ledger order, but count additions only after the checked batch committed.
            for (item in batch) record(item.outcome, item.id, item.name, item.url)
            pendingInsert.clear()
            batch.clear()
        }

        fun finish(cancelled: Boolean): Data = buildOutputData(
            subscribed, already, skippedNoUrl, skippedUnsupported, conflicts, cancelled, reviewCount, getReviewPreview(),
        )

        fun getSubscribed(): Int = subscribed

        fun getAlready(): Int = already

        fun getConflicts(): Int = conflicts

        fun getSkippedNoUrl(): Int = skippedNoUrl

        fun getSkippedUnsupported(): Int = skippedUnsupported

        fun getOutcomeCount(): Int = outcomeCount + batch.size

        fun getReviewCount(): Int = reviewCount

        fun getOutcomeLedger(): String = outcomeLedger.joinToString("\n")

        fun getReviewPreview(): String = reviewPreview.joinToString("; ")

        fun copyNoUrlIds(): Set<String> = HashSet(noUrlIds)

        fun copyUnsupportedIds(): Set<String> = HashSet(unsupportedIds)

        private fun record(outcome: CandidateOutcome, filterListId: Int, name: String?, url: String?) {
            noUrlIds.remove(filterListId.toString())
            unsupportedIds.remove(filterListId.toString())
            when (outcome) {
                CandidateOutcome.SUBSCRIBED -> subscribed++
                CandidateOutcome.ALREADY -> already++
                CandidateOutcome.SKIPPED_CONFLICT -> conflicts++
                CandidateOutcome.SKIPPED_NO_URL -> skippedNoUrl++
                CandidateOutcome.SKIPPED_UNSUPPORTED -> skippedUnsupported++
            }
            appendOutcome(outcome, filterListId, name, url)
        }

        private fun appendOutcome(outcome: CandidateOutcome, filterListId: Int, name: String?, url: String?) {
            outcomeCount++
            if (filterListId > 0) {
                if (outcome == CandidateOutcome.SKIPPED_NO_URL) {
                    noUrlIds.add(filterListId.toString())
                } else if (outcome == CandidateOutcome.SKIPPED_UNSUPPORTED) {
                    unsupportedIds.add(filterListId.toString())
                }
            }
            if (outcome != CandidateOutcome.SUBSCRIBED && outcome != CandidateOutcome.ALREADY) {
                reviewCount++
                if (reviewPreview.size < MAX_REVIEW_PREVIEW_ENTRIES) {
                    reviewPreview.add(formatReviewPreview(outcome, filterListId, name))
                }
            }
            if (outcomeLedger.size < MAX_OUTCOME_LEDGER_ENTRIES) {
                outcomeLedger.add(formatOutcomeLedgerLine(outcome, filterListId, name, url))
            }
        }

        private fun formatReviewPreview(outcome: CandidateOutcome, filterListId: Int, name: String?): String {
            val label = describeList(filterListId, name)
            return when (outcome) {
                CandidateOutcome.SKIPPED_NO_URL -> "No URL: $label"
                CandidateOutcome.SKIPPED_UNSUPPORTED -> "Unsupported: $label"
                CandidateOutcome.SKIPPED_CONFLICT -> "Source changed or URL in use: $label"
                else -> "$outcome: $label"
            }
        }

        private fun formatOutcomeLedgerLine(
            outcome: CandidateOutcome,
            filterListId: Int,
            name: String?,
            url: String?,
        ): String = outcome.name + "\t" + filterListId + "\t" + sanitizeField(name) + "\t" + sanitizeField(url)

        private fun describeList(filterListId: Int, name: String?): String {
            val cleaned = sanitizeField(name)
            if (cleaned.isNotEmpty()) return cleaned
            return if (filterListId > 0) "list $filterListId" else "unknown list"
        }

        private fun sanitizeField(value: String?): String =
            value.orEmpty().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim { it <= ' ' }

        companion object {
            @JvmStatic
            fun create(database: AppDatabase): SubscribeAllRecorder =
                SubscribeAllRecorder(database, database.hostsSourceDao().getAll())
        }
    }

    private class RealDependencies : Dependencies {
        override fun createRecorder(context: Context): SubscribeAllRecorder =
            SubscribeAllRecorder.create(AppDatabase.getInstance(context))

        override fun createDirectoryClient(context: Context): DirectoryClient {
            val app = context.applicationContext as AdAwayApplication
            return RealDirectoryClient(FilterListsDirectoryApi(app.getSourceModel().getHttpClientForUi()))
        }

        override fun getCachePreferences(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        override fun enqueueUpdateNow(context: Context) {
            SourceUpdateService.enqueueUpdateNow(context)
        }
    }

    private class RealDirectoryClient(private val api: FilterListsDirectoryApi) : DirectoryClient {
        @Throws(IOException::class)
        override fun getLists(): List<ListSummary> = api.getLists()

        @Throws(IOException::class)
        override fun getListDetails(id: Int): ListDetails = api.getListDetails(id)
    }

    private class Resolved(
        @JvmField val id: Int,
        @JvmField val name: String?,
        @JvmField val syntaxIds: IntArray?,
        @JvmField val tagIds: IntArray?,
        @JvmField val languageIds: IntArray?,
        @JvmField val url: String?,
    )

    private class ResolveCallable(
        private val api: DirectoryClient,
        private val summary: ListSummary,
    ) : Callable<Resolved> {
        override fun call(): Resolved {
            val url = try {
                api.getListDetails(summary.id).pickBestDownloadUrl()
            } catch (ignored: IOException) {
                null
            }
            return Resolved(summary.id, summary.name, summary.syntaxIds, summary.tagIds, summary.languageIds, url)
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "filterlists_subscribe_all"

        private const val NOTIFICATION_ID = 42
        // WorkManager removes the untagged foreground notification when an attempt ends.
        internal const val RESULT_NOTIFICATION_TAG = "filterlists-result"
        private val RUN_LOCK = Any()

        @Volatile
        private var cancelPending = false

        private const val PREFS = "filterlists_cache"
        private const val KEY_URL_PREFIX = "listUrl_"
        private const val KEY_CANCEL_REQUESTED = "subscribeAllCancelRequested"
        private const val KEY_RUN = "subscribeAllRun"
        private const val KEY_RUN_IS_WORK_ID = "subscribeAllRunIsWorkId"
        private const val KEY_REMOVED_IDS = "subscribeAllRemovedIds"
        private const val MAX_PARALLEL_DETAILS = 8
        private const val BATCH_DB = 200
        private const val PROGRESS_EVERY = 25
        private const val MAX_OUTCOME_LEDGER_ENTRIES = 500
        private const val MAX_REVIEW_PREVIEW_ENTRIES = 3
        const val MAX_INLINE_SCOPE_IDS = 500
        private const val KEY_SCOPE_TOKEN = "subscribeAllScopeToken"
        private const val KEY_SCOPE_IDS = "subscribeAllScopeIds"

        const val PROGRESS_DONE = "done"
        const val PROGRESS_TOTAL = "total"
        const val PROGRESS_CURRENT_ID = "currentId"
        const val PROGRESS_CURRENT_NAME = "currentName"
        const val OUTPUT_SUBSCRIBED = "subscribed"
        const val OUTPUT_ALREADY = "already"
        const val OUTPUT_CONFLICTS = "conflicts"
        const val OUTPUT_SKIPPED_NO_URL = "skippedNoUrl"
        const val OUTPUT_SKIPPED_UNSUPPORTED = "skippedUnsupported"
        const val OUTPUT_CANCELLED = "cancelled"
        const val OUTPUT_REVIEW_COUNT = "reviewCount"
        const val OUTPUT_REVIEW_PREVIEW = "reviewPreview"
        const val INPUT_QUERY = "query"
        const val INPUT_TAG_ID = "tagId"
        const val INPUT_LANGUAGE_ID = "languageId"
        const val INPUT_COMPATIBLE_ONLY = "compatibleOnly"
        const val INPUT_LIST_IDS = "listIds"
        const val INPUT_SCOPE_TOKEN = "scopeToken"
        const val INPUT_RETRY_NO_URL = "retryNoUrl"
        const val KEY_LAST_RUN_NO_URL_IDS = "lastRunNoUrlIds"
        const val KEY_LAST_RUN_UNSUPPORTED_IDS = "lastRunUnsupportedIds"
        const val KEY_LAST_RUN_OUTCOMES = "lastRunOutcomes"
        const val KEY_LAST_RUN_OUTCOME_COUNT = "lastRunOutcomeCount"
        const val KEY_LAST_RUN_REVIEW_COUNT = "lastRunReviewCount"
        const val KEY_LAST_RUN_REVIEW_PREVIEW = "lastRunReviewPreview"
        const val KEY_LAST_RUN_CANCELLED = "lastRunCancelled"
        const val KEY_LAST_RUN_FINISHED_AT = "lastRunFinishedAt"

        private val REAL_DEPENDENCIES: Dependencies = RealDependencies()

        @Volatile
        private var sDependencies: Dependencies = REAL_DEPENDENCIES

        @JvmStatic
        @JvmName("setDependenciesForTest")
        internal fun setDependenciesForTest(dependencies: Dependencies?) {
            sDependencies = dependencies ?: REAL_DEPENDENCIES
        }

        @JvmStatic
        @JvmName("resetDependenciesForTest")
        internal fun resetDependenciesForTest() {
            sDependencies = REAL_DEPENDENCIES
        }

        @JvmStatic
        fun prepareForNewRun(context: Context): Boolean = setCancellationRequested(context, false)

        @JvmStatic
        fun prepareForNewRun(context: Context, id: UUID): Boolean = setCancellationRequested(context, false, id)

        @JvmStatic
        fun requestCancel(context: Context): Boolean = setCancellationRequested(context, true)

        internal fun requestCancelAsync(context: Context) {
            // Signal immediately without making the UI wait for Room or a preference commit.
            cancelPending = true
            AppExecutors.getInstance().diskIO().execute {
                synchronized(RUN_LOCK) {
                    if (cancelPending) {
                        requestCancel(context)
                        cancelPending = false
                    }
                }
            }
        }

        internal fun cacheResolvedUrl(prefs: SharedPreferences, id: Int, url: String) {
            synchronized(RUN_LOCK) {
                prefs.edit().putString(KEY_URL_PREFIX + id, url).apply()
            }
        }

        // Called under RUN_LOCK, shared with single-switch writes. A successful lookup
        // may have landed while the remaining details in this batch were in flight.
        private fun publishUrls(prefs: SharedPreferences, pending: MutableMap<String, String>) {
            if (pending.isEmpty()) return
            val editor = prefs.edit()
            for ((key, url) in pending) {
                if (!FilterListCompatibility.isUsableDownloadUrl(prefs.getString(key, null))) editor.putString(key, url)
            }
            editor.apply()
            pending.clear()
        }

        // A retry of the same work keeps the removals. Only a new user command clears them.
        @JvmStatic
        @JvmName("recordRemovals")
        internal fun recordRemovals(context: Context, targets: Set<RemovalTarget>) {
            val prefs = sDependencies.getCachePreferences(context.applicationContext)
            synchronized(RUN_LOCK) {
                if (!prefs.contains(KEY_RUN)) return
                val ids = HashSet(prefs.getStringSet(KEY_REMOVED_IDS, null).orEmpty())
                targets.mapNotNullTo(ids) { it.listId?.toString() }
                check(prefs.edit().putStringSet(KEY_REMOVED_IDS, ids).commit()) {
                    "Unable to persist directory removals"
                }
            }
        }

        private fun setCancellationRequested(context: Context, cancelled: Boolean, id: UUID? = null): Boolean =
            synchronized(RUN_LOCK) {
                // A queued cancellation of the previous run must not stop its replacement.
                if (!cancelled) cancelPending = false
                val saved = sDependencies.getCachePreferences(context.applicationContext)
                    .edit()
                    .putBoolean(KEY_CANCEL_REQUESTED, cancelled)
                    .apply {
                        if (!cancelled) {
                            putString(KEY_RUN, (id ?: UUID.randomUUID()).toString())
                            putBoolean(KEY_RUN_IS_WORK_ID, id != null)
                            remove(KEY_REMOVED_IDS)
                        }
                    }
                    .commit()
                val manager = context.getSystemService(NotificationManager::class.java)
                if (saved) manager?.cancel(RESULT_NOTIFICATION_TAG, NOTIFICATION_ID)
                saved
            }

        @JvmStatic
        @JvmName("finalizeCancelledRun")
        internal fun finalizeCancelledRun(
            pool: ExecutorService?,
            prefs: SharedPreferences,
            recorder: SubscribeAllRecorder,
            cancelNotification: Runnable,
        ): Data = finalizeCancelledRun(pool, prefs, recorder, prefs.getString(KEY_RUN, null), cancelNotification)

        private fun finalizeCancelledRun(
            pool: ExecutorService?,
            prefs: SharedPreferences,
            recorder: SubscribeAllRecorder,
            run: String?,
            cancelNotification: Runnable,
        ): Data {
            pool?.shutdownNow()
            recorder.flush()
            synchronized(RUN_LOCK) {
                if (prefs.getString(KEY_RUN, null) == run) {
                    persistLastRunOutcomes(prefs, recorder, true)
                    cancelNotification.run()
                }
            }
            return recorder.finish(true)
        }

        private fun getForegroundServiceType(): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }

        private fun buildOutputData(
            subscribed: Int,
            already: Int,
            skippedNoUrl: Int,
            skippedIncompatible: Int,
            conflicts: Int,
            cancelled: Boolean,
            reviewCount: Int,
            reviewPreview: String,
        ): Data = Data.Builder()
            .putInt(OUTPUT_SUBSCRIBED, subscribed)
            .putInt(OUTPUT_ALREADY, already)
            .putInt(OUTPUT_CONFLICTS, conflicts)
            .putInt(OUTPUT_SKIPPED_NO_URL, skippedNoUrl)
            .putInt(OUTPUT_SKIPPED_UNSUPPORTED, skippedIncompatible)
            .putBoolean(OUTPUT_CANCELLED, cancelled)
            .putInt(OUTPUT_REVIEW_COUNT, reviewCount)
            .putString(OUTPUT_REVIEW_PREVIEW, reviewPreview)
            .build()

        @JvmStatic
        @JvmName("persistLastRunOutcomes")
        internal fun persistLastRunOutcomes(
            prefs: SharedPreferences,
            recorder: SubscribeAllRecorder,
            cancelled: Boolean,
        ) {
            prefs.edit()
                .putString(KEY_LAST_RUN_OUTCOMES, recorder.getOutcomeLedger())
                .putStringSet(KEY_LAST_RUN_NO_URL_IDS, recorder.copyNoUrlIds())
                .putStringSet(KEY_LAST_RUN_UNSUPPORTED_IDS, recorder.copyUnsupportedIds())
                .putInt(KEY_LAST_RUN_OUTCOME_COUNT, recorder.getOutcomeCount())
                .putInt(KEY_LAST_RUN_REVIEW_COUNT, recorder.getReviewCount())
                .putString(KEY_LAST_RUN_REVIEW_PREVIEW, recorder.getReviewPreview())
                .putBoolean(KEY_LAST_RUN_CANCELLED, cancelled)
                .putLong(KEY_LAST_RUN_FINISHED_AT, System.currentTimeMillis())
                .commit()
        }

        @JvmStatic
        @JvmName("shouldEmitProgressUpdate")
        internal fun shouldEmitProgressUpdate(done: Int, total: Int): Boolean =
            done == 1 || done % PROGRESS_EVERY == 0 || done == total

        @JvmStatic
        @JvmOverloads
        fun buildScopeInput(
            query: String?,
            tagId: Int,
            languageId: Int,
            compatibleOnly: Boolean,
            listIds: IntArray? = null,
        ): Data {
            require(listIds == null || listIds.size <= MAX_INLINE_SCOPE_IDS) {
                "Large selections require a persisted scope"
            }
            val builder = Data.Builder()
                .putString(INPUT_QUERY, normalizeQuery(query))
                .putInt(INPUT_TAG_ID, tagId.coerceAtLeast(0))
                .putInt(INPUT_LANGUAGE_ID, languageId.coerceAtLeast(0))
                .putBoolean(INPUT_COMPATIBLE_ONLY, compatibleOnly)
            if (listIds != null) {
                builder.putIntArray(INPUT_LIST_IDS, listIds)
            }
            return builder.build()
        }

        /**
         * The unique REPLACE job owns one durable snapshot, not an accumulating history of scopes.
         * A fresh token replaces the previous snapshot; readers must match it exactly. Retaining the
         * latest snapshot also covers WorkManager retries/stops and cancellation before worker startup.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun buildPersistedScopeInput(context: Context, compatibleOnly: Boolean, listIds: IntArray): Data =
            persistScopeInput(sDependencies.getCachePreferences(context.applicationContext), compatibleOnly, listIds)

        @JvmStatic
        @JvmName("persistScopeInput")
        @Throws(IOException::class)
        @Synchronized
        internal fun persistScopeInput(prefs: SharedPreferences, compatibleOnly: Boolean, listIds: IntArray): Data {
            val ids = HashSet<String>()
            for (id in listIds) {
                require(id > 0) { "Invalid list ID: $id" }
                ids.add(id.toString())
            }
            val token = UUID.randomUUID().toString()
            if (!prefs.edit().putString(KEY_SCOPE_TOKEN, token).putStringSet(KEY_SCOPE_IDS, ids).commit()) {
                throw IOException("Unable to persist subscription scope")
            }
            return Data.Builder()
                .putString(INPUT_SCOPE_TOKEN, token)
                .putBoolean(INPUT_COMPATIBLE_ONLY, compatibleOnly)
                .build()
        }

        @JvmStatic
        @JvmName("readScopeIds")
        @Synchronized
        internal fun readScopeIds(prefs: SharedPreferences, input: Data): IntArray? {
            val token = input.getString(INPUT_SCOPE_TOKEN) ?: return input.getIntArray(INPUT_LIST_IDS)
            if (token != prefs.getString(KEY_SCOPE_TOKEN, null) || !prefs.contains(KEY_SCOPE_IDS)) {
                throw IllegalStateException("Subscription scope is no longer available")
            }
            return readStoredIds(prefs, KEY_SCOPE_IDS)
        }

        @JvmStatic
        fun readStoredIds(prefs: SharedPreferences, key: String): IntArray {
            val stored = checkNotNull(prefs.getStringSet(key, HashSet()))
            val ids = IntArray(stored.size)
            var index = 0
            try {
                for (value in stored) {
                    val id = Integer.parseInt(value)
                    if (id <= 0) throw NumberFormatException("Non-positive list ID")
                    ids[index++] = id
                }
            } catch (e: NumberFormatException) {
                throw IllegalStateException("Invalid stored subscription IDs", e)
            }
            ids.sort()
            return ids
        }

        @JvmStatic
        @JvmName("filterListsForScope")
        @JvmOverloads
        internal fun filterListsForScope(
            lists: List<ListSummary>,
            query: String?,
            tagId: Int,
            languageId: Int,
            compatibleOnly: Boolean,
            listIds: IntArray? = null,
        ): List<ListSummary> {
            val normalizedQuery = normalizeQuery(query)
            val scopeIds = listIds?.toHashSet()
            return lists.filter { matchesScope(it, normalizedQuery, tagId, languageId, compatibleOnly, scopeIds) }
        }

        private fun matchesScope(
            summary: ListSummary,
            query: String,
            tagId: Int,
            languageId: Int,
            compatibleOnly: Boolean,
            listIds: Set<Int>?,
        ): Boolean {
            if (listIds != null) {
                return summary.id in listIds &&
                    (!compatibleOnly || FilterListCompatibility.isBulkSafe(summary.syntaxIds))
            }
            if (query.isNotEmpty()) {
                val name = summary.name.orEmpty().lowercase(Locale.ROOT)
                val description = summary.description.orEmpty().lowercase(Locale.ROOT)
                if (query !in name && query !in description) return false
            }
            if (tagId != 0 && summary.tagIds?.contains(tagId) != true) return false
            if (languageId != 0 && summary.languageIds?.contains(languageId) != true) return false
            return !compatibleOnly || FilterListCompatibility.isBulkSafe(summary.syntaxIds)
        }

        private fun normalizeQuery(query: String?): String =
            query.orEmpty().lowercase(Locale.ROOT).trim { it <= ' ' }

        @JvmStatic
        @JvmName("applyCandidate")
        internal fun applyCandidate(
            existingUrls: MutableSet<String>,
            pendingInsert: MutableList<HostsSource>,
            name: String?,
            syntaxIds: IntArray?,
            url: String?,
        ): CandidateOutcome = applyCandidate(existingUrls, pendingInsert, 0, name, syntaxIds, url)

        @JvmStatic
        @JvmName("applyCandidate")
        internal fun applyCandidate(
            existingUrls: MutableSet<String>,
            pendingInsert: MutableList<HostsSource>,
            filterListId: Int,
            name: String?,
            syntaxIds: IntArray?,
            url: String?,
        ): CandidateOutcome =
            applyCandidate(existingUrls, pendingInsert, filterListId, name, syntaxIds, null, null, url)

        @JvmStatic
        @JvmName("applyCandidate")
        internal fun applyCandidate(
            existingUrls: MutableSet<String>,
            pendingInsert: MutableList<HostsSource>,
            filterListId: Int,
            name: String?,
            syntaxIds: IntArray?,
            tagIds: IntArray?,
            languageIds: IntArray?,
            url: String?,
        ): CandidateOutcome {
            if (!FilterListCompatibility.isBulkSafe(syntaxIds)) return CandidateOutcome.SKIPPED_UNSUPPORTED
            if (url == null || !FilterListCompatibility.isUsableDownloadUrl(url)) return CandidateOutcome.SKIPPED_NO_URL

            val cleanUrl = url.trim { it <= ' ' }
            if (cleanUrl in existingUrls) {
                return if (filterListId > 0) CandidateOutcome.SKIPPED_CONFLICT else CandidateOutcome.ALREADY
            }

            val source = HostsSource()
            source.setLabel(name ?: cleanUrl)
            source.setUrl(cleanUrl)
            source.setEnabled(true)
            source.setAllowEnabled(false)
            source.setRedirectEnabled(false)
            FilterListsSourceMetadata.apply(source, filterListId, name, syntaxIds, tagIds, languageIds, cleanUrl)
            pendingInsert.add(source)
            existingUrls.add(cleanUrl)
            return CandidateOutcome.SUBSCRIBED
        }

        private fun baseBuilder(context: Context): NotificationCompat.Builder {
            val intent = Intent(context, HomeActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            val pendingIntent = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(context, NotificationHelper.FILTERLISTS_NOTIFICATION_CHANNEL)
                .setSmallIcon(R.drawable.logo)
                .setContentIntent(pendingIntent)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
        }

        private fun buildProgressNotification(
            context: Context,
            done: Int,
            total: Int,
            currentName: String?,
        ): Notification {
            val percent = if (total > 0) floor(done * 100.0 / total).toInt() else 0
            val title = context.getString(R.string.notification_filterlists_subscribe_all_title)
            var text = if (total > 0) "$done/$total ($percent%)" else "Preparing\u2026"
            if (!currentName.isNullOrEmpty()) text += " \u2022 $currentName"
            return baseBuilder(context)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setProgress(total.coerceAtLeast(0), done.coerceAtLeast(0), total <= 0)
                .build()
        }

        private fun buildDoneNotification(
            context: Context,
            subscribed: Int,
            already: Int,
            skippedNoUrl: Int,
            skippedIncompatible: Int,
            conflicts: Int,
        ): Notification {
            val title = context.getString(R.string.notification_filterlists_subscribe_all_done_title)
            val summaryText = "Added $subscribed | Already $already | No URL $skippedNoUrl" +
                " | Unsupported $skippedIncompatible" + if (conflicts > 0) " | Conflicts $conflicts" else ""
            return baseBuilder(context)
                .setContentTitle(title)
                .setContentText(summaryText)
                .setOngoing(false)
                .setAutoCancel(true)
                .build()
        }

        private fun buildErrorNotification(context: Context): Notification =
            baseBuilder(context)
                .setContentTitle(context.getString(R.string.notification_filterlists_subscribe_all_title))
                .setContentText("Network error. Will retry.")
                .setOngoing(false)
                .setAutoCancel(true)
                .build()
    }
}
