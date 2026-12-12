package org.adaway.ui.hosts;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Lightweight wiring guards; behavioral Android tests remain the runtime proof. */
public class FilterListsRecoveryContractTest {
    @Test
    public void recoveryIdsAreRecordedBeforeDisplayCapAndPersistedTogether() throws IOException {
        String worker = source("hosts/FilterListsSubscribeAllWorker.kt");
        String append = section(worker, "private fun appendOutcome(",
                "private fun formatReviewPreview(");
        String cap = "outcomeLedger.size < MAX_OUTCOME_LEDGER_ENTRIES";
        assertBefore(append, "noUrlIds.add(filterListId.toString())", cap);
        assertBefore(append, "unsupportedIds.add(filterListId.toString())", cap);
        String persist = section(worker, "internal fun persistLastRunOutcomes(",
                "internal fun shouldEmitProgressUpdate(");
        assertBefore(persist, "putStringSet(KEY_LAST_RUN_NO_URL_IDS, recorder.copyNoUrlIds())", ".commit()");
        assertBefore(persist, "putStringSet(KEY_LAST_RUN_UNSUPPORTED_IDS, recorder.copyUnsupportedIds())", ".commit()");
        assertBefore(persist, "putString(KEY_LAST_RUN_OUTCOMES, recorder.getOutcomeLedger())", ".commit()");
    }

    @Test
    public void retryAndSelectedCommandsBothRouteLargeScopesToPersistence() throws IOException {
        String fragment = source("discover/DiscoverFilterListsFragment.kt");
        String selected = section(fragment, "private fun subscribeAll(",
                "private fun confirmUnsubscribeAll(");
        String retry = section(fragment, "private fun retryLastRunNoUrlLists(",
                "private fun reviewLastRunUnsupportedLists(");
        assertTrue(selected.contains("selectedIds.size > FilterListsSubscribeAllWorker.MAX_INLINE_SCOPE_IDS"));
        assertTrue(retry.contains("retryIds.size > FilterListsSubscribeAllWorker.MAX_INLINE_SCOPE_IDS"));
        for (String command : new String[]{selected, retry}) {
            assertBefore(command, "prepareBulk(views", "buildPersistedScopeInput(");
        }
        String preparation = section(selected, "private fun prepareBulk(", "override fun onSuccess");
        assertBefore(preparation, "executors.diskIO().execute", "val inputData = buildInput()");
        assertBefore(preparation, "val inputData = buildInput()", ".setInputData(inputData)");
        assertBefore(preparation, "prepareForNewRun(appContext, work.id)", "enqueueUniqueWork(");
        assertBefore(preparation, "catch (_: IOException)", "if (request == null)");
        assertBefore(preparation, "if (request == null)", "enqueueUniqueWork(");
        assertTrue(section(preparation, "if (request == null)", "enqueueUniqueWork(")
                .contains("return@deliver"));
        assertTrue(retry.contains("readLastRunNoUrlIds(prefs)"));
        assertFalse(retry.contains("editor.remove(KEY_URL_PREFIX + id)"));
        String worker = source("hosts/FilterListsSubscribeAllWorker.kt");
        assertTrue(worker.contains("if (it.isEmpty()) !retryMissing else FilterListCompatibility.isUsableDownloadUrl(it)"));
        assertTrue(retry.contains("putBoolean(FilterListsSubscribeAllWorker.INPUT_RETRY_NO_URL, true)"));
    }

    @Test
    public void scopeInputContainsOnlyTokenAndMissingSnapshotFailsClosed() throws IOException {
        String worker = source("hosts/FilterListsSubscribeAllWorker.kt");
        String persist = section(worker.replaceAll("\\s+", " "),
                "@JvmStatic @JvmName(\"persistScopeInput\") @Throws(IOException::class) "
                        + "@Synchronized internal fun persistScopeInput(",
                "@JvmStatic @JvmName(\"readScopeIds\") @Synchronized internal fun readScopeIds(");
        assertTrue(persist.contains("UUID.randomUUID().toString()"));
        assertTrue(persist.contains("putStringSet(KEY_SCOPE_IDS, ids)"));
        assertBefore(persist, ".commit()", "putString(INPUT_SCOPE_TOKEN, token)");
        assertTrue(persist.contains("throw IOException("));
        assertFalse(persist.contains("putIntArray("));
        String read = section(worker, "internal fun readScopeIds(", "fun readStoredIds(");
        assertTrue(read.contains("input.getString(INPUT_SCOPE_TOKEN) ?: return input.getIntArray(INPUT_LIST_IDS)"));
        assertTrue(read.contains("token != prefs.getString(KEY_SCOPE_TOKEN, null) || !prefs.contains(KEY_SCOPE_IDS)"));
        assertBefore(read, "throw IllegalStateException(", "return readStoredIds(prefs, KEY_SCOPE_IDS)");
        String work = section(worker, "override fun doWork()", "private fun isCancellationRequested(");
        String beforeFetch = section(work, "readScopeIds(prefs, input)", "api.getLists()");
        assertBefore(beforeFetch, "catch (e: IllegalStateException)", "return Result.failure()");
    }

    @Test
    public void unsupportedChooserIsUncappedButTextSummaryRetainsMoreMarker() throws IOException {
        String fragment = source("discover/DiscoverFilterListsFragment.kt");
        String choices = section(fragment, "private fun showUnsupportedChoicesDialog(",
                "private fun findSummariesByIds(");
        assertFalse(choices.contains("MAX_LAST_RUN_DIALOG_ROWS"));
        assertTrue(choices.contains("Array<CharSequence>(summaries.size)"));
        assertTrue(choices.contains("showUnsupportedReviewDialog(summaries[which])"));
        String summary = section(fragment, "fun formatLastRunReviewMessage(",
                "private fun formatOutcomeLine(");
        assertTrue(summary.contains("take(MAX_LAST_RUN_DIALOG_ROWS)"));
        assertTrue(summary.contains("append(\" more\")"));
    }

    @Test
    public void cancellationUsesSameRecoveryPersistenceAndFutureFailuresKeepId() throws IOException {
        String worker = source("hosts/FilterListsSubscribeAllWorker.kt");
        String cancellation = section(worker, "internal fun finalizeCancelledRun(",
                "private fun getForegroundServiceType(");
        assertBefore(cancellation, "recorder.flush()", "persistLastRunOutcomes(prefs, recorder, true)");
        String work = section(worker, "override fun doWork()", "private fun isCancellationRequested(");
        assertBefore(work, "resolving.remove(future)", "future.get()");
        String failed = section(work, "catch (e: Exception)", "advanceProgress(-1,");
        assertTrue(failed.replaceAll("\\s+", "").contains(
                "recorder.accept(summary.id,summary.name,summary.syntaxIds,summary.tagIds,summary.languageIds,null,"));
        String retry = section(work, "val retryMissing =", "api.getLists()");
        assertBefore(retry, "recorder.retainPendingRetryIds(scopeIds)", "if (shouldStop())");
        assertTrue(retry.contains("isCancellationRequested(prefs) || !ownsRun()"));
        assertFalse(work.contains("recorder.recordSkippedNoUrl()"));
    }

    private static void assertBefore(String source, String first, String second) {
        int index = source.indexOf(first);
        assertTrue("Expected " + first + " before " + second, index >= 0 && index < source.indexOf(second));
    }

    private static String section(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("Missing section: " + start, from >= 0 && to > from);
        return source.substring(from, to);
    }

    private static String source(String path) throws IOException {
        Path root = Paths.get("").toAbsolutePath();
        if (Files.isDirectory(root.resolve("app"))) root = root.resolve("app");
        return new String(Files.readAllBytes(root.resolve("src/main/kotlin/org/adaway/ui/" + path)),
                StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
