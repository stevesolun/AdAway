package org.adaway.ui.adblocking;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class ApplyConfigurationSnackbarContractTest {
    @Test
    public void applyFeedbackDistinguishesPendingInstallingSuccessAndFailure()
            throws Exception {
        String strings = readRepoFile("app/src/main/res/values/strings.xml");
        String snackbar = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/adblocking/ApplyConfigurationSnackbar.kt").replaceAll("\\s+", " ");
        String sources = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesFragment.kt").replaceAll("\\s+", " ");

        assertTrue("Configuration apply feedback must include distinct success copy.",
                strings.contains("notification_configuration_changed") &&
                        strings.contains("notification_configuration_installing") &&
                        strings.contains("notification_configuration_applied") &&
                        strings.contains("notification_configuration_failed"));
        assertTrue("Successful source-toggle apply must show the applied confirmation.",
                snackbar.contains("fun showApplied() = showCompletion(R.string.notification_configuration_applied)") &&
                        snackbar.contains("ApplyOutcome.APPLIED -> showApplied()"));
        assertTrue("A recreated Sources view must render the retained apply status.",
                sources.contains("mViewModel.getApplyStatus().observe(lifecycleOwner) { " +
                        "applySnackbar.refreshSourceState() }"));
        assertTrue("An outstanding selection takes priority over a completed apply.",
                snackbar.contains("if (model.getApplyState().isPending()) { notifyUpdateAvailable() } else { " +
                        "dismissNotifySnackbar() if (changed && status == ApplyStatus.SUCCEEDED) showApplied()"));
        assertTrue("Busy and failed source updates must offer the original retry.",
                snackbar.contains("status == ApplyStatus.BUSY || status == ApplyStatus.FAILED") &&
                        snackbar.contains("showUnapplied(status == ApplyStatus.BUSY, model::retry)"));
        assertFalse("The fragment must not report success with pending-apply copy.",
                sources.contains("R.string.notification_configuration_changed"));
        int cancelled = snackbar.indexOf("if (!source.checkAndRetrieveHostsSources()) return ApplyOutcome.FAILED");
        assertTrue("Stopped synchronization must exit before applying protection.",
                cancelled >= 0 && snackbar.indexOf("model.apply()") > cancelled);
    }

    private static String readRepoFile(String relativePath) throws Exception {
        return new String(Files.readAllBytes(resolveRepoFile(relativePath)), StandardCharsets.UTF_8);
    }

    private static Path resolveRepoFile(String relativePath) {
        Path cwd = Paths.get("").toAbsolutePath();
        Path direct = cwd.resolve(relativePath);
        if (Files.exists(direct)) {
            return direct;
        }
        Path parent = cwd.getParent();
        while (parent != null) {
            Path candidate = parent.resolve(relativePath);
            if (Files.exists(candidate)) {
                return candidate;
            }
            parent = parent.getParent();
        }
        return direct;
    }
}
