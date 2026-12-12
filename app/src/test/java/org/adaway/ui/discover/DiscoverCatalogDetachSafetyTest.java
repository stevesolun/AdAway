package org.adaway.ui.discover;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class DiscoverCatalogDetachSafetyTest {
    @Test
    public void backgroundCallbacksDoNotRequireActivityBeforeMainThreadDispatch()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverCatalogFragment.kt");

        assertFalse("Background callbacks must not call requireActivity().runOnUiThread(); "
                        + "a detached fragment throws before the UI guard can run.",
                source.contains("runOnUiThread"));
        assertTrue(source.contains("if (isAdded && binding === views) action()"));
    }

    @Test
    public void throttledRefreshCancelsTheRunnableThatWasActuallyPosted() throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverFilterListsFragment.kt");
        String throttle = section(source, "private fun requestAdapterRefreshThrottled(",
                "private fun updateBulkProgress(");
        String destroy = section(source, "override fun onDestroyView()", "private fun observeSubscriptions(");
        String cancel = "mainHandler.removeCallbacks(sourcesUiRefresh)";
        assertTrue("The handler must cancel and repost the same callback, not a wrapper lambda.",
                throttle.contains(cancel)
                        && throttle.indexOf(cancel) < throttle.indexOf("mainHandler.postDelayed(sourcesUiRefresh, wait)"));
        assertTrue("A queued refresh must not rebind a replacement view.",
                destroy.contains(cancel) && destroy.indexOf(cancel) < destroy.indexOf("binding = null"));
    }

    @Test
    public void unsupportedReviewDialogCallbackChecksFragmentAttachmentBeforeContextAccess()
            throws Exception {
        String source = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/discover/DiscoverFilterListsFragment.kt");
        String review = section(source, "private fun showUnsupportedReviewDialog(",
                "private fun formatSubscribeAllResult(");
        String resolve = section(source, "private fun resolveRowDetails(",
                "private fun openExistingSource(");
        String dispatch = section(source, "private fun runOnMainThreadIfAdded(",
                "internal open class RowVH(");

        assertTrue("DiscoverFilterListsFragment should provide the shared detach-safe "
                        + "main-thread helper.",
                dispatch.contains("AppExecutors.getInstance().mainThread().execute {")
                        && dispatch.contains("if (isAdded && binding === views) action()"));
        assertTrue("Unsupported-list review loads details asynchronously, so its UI callback "
                        + "must verify the fragment is still attached before requireContext().",
                review.contains("resolveRowDetails(summary) { label, url ->")
                        && review.indexOf("resolveRowDetails(summary)") < review.indexOf("requireContext()")
                        && resolve.contains("runOnMainThreadIfAdded(views) {\n"
                                + "                    if (finishRowOpen(request)) onResolved(details.name, url)")
                        && resolve.contains("catch (_: IOException) {\n"
                                + "                runOnMainThreadIfAdded(views) {"));
        assertFalse("Unsupported-list review must not post raw main-thread callbacks that only "
                        + "check binding before touching context/dialog APIs.",
                review.contains("mainThread().execute") || resolve.contains("mainThread().execute"));
    }

    private static String section(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        assertTrue("Missing section " + start, from >= 0 && to > from);
        return source.substring(from, to);
    }

    private static String readRepoFile(String relativePath) throws Exception {
        Path cwd = Paths.get("").toAbsolutePath();
        Path repo = Files.isDirectory(cwd.resolve("app")) ? cwd : cwd.getParent();
        return new String(Files.readAllBytes(repo.resolve(relativePath)), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }
}
