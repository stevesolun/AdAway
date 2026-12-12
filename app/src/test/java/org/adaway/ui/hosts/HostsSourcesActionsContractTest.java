package org.adaway.ui.hosts;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class HostsSourcesActionsContractTest {
    @Test
    public void updateAllMenuPathUpdatesSourcesThenAppliesProtection()
            throws Exception {
        String menu = readRepoFile("app/src/main/res/menu/hosts_sources_menu.xml");
        String strings = readRepoFile("app/src/main/res/values/strings.xml");
        String fragment = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesFragment.kt").replaceAll("\\s+", " ");
        String viewModel = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/hosts/HostsSourcesViewModel.kt").replaceAll("\\s+", " ");
        String snackbar = readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/adblocking/ApplyConfigurationSnackbar.kt").replaceAll("\\s+", " ");

        assertTrue("Sources menu must expose update-all through a stable action id.",
                menu.contains("android:id=\"@+id/action_hosts_update_all\"") &&
                        menu.contains("android:title=\"@string/menu_update_all\""));
        assertTrue("Update-all copy must disclose that protection is applied.",
                strings.contains("<string name=\"menu_update_all\">" +
                        "Update all and apply protection</string>") &&
                        strings.contains("sources_apply_installing"));
        assertTrue("Sources menu handler must route update-all through updateAllSources().",
                fragment.contains("R.id.action_hosts_update_all -> updateAllSources()"));
        int retrieve = viewModel.indexOf("if (sourceId == null) { " +
                "importedConfiguration = sourceModel.retrieveHostsSourcesWithReceipt() } else {");
        int receipt = viewModel.indexOf("imported = importedConfiguration != null", retrieve);
        int defined = viewModel.indexOf("shouldApply = imported && method != AdBlockMethod.UNDEFINED", receipt);
        int apply = viewModel.indexOf("if (shouldApply) {", defined);
        assertTrue("Update all must run the all-sources branch, not a stale single-source path.",
                fragment.contains("override fun updateAllSources() { runUpdateSources(null) }") &&
                        (fragment.contains("mViewModel.updateSources(source?.getId())") ||
                                fragment.contains("mViewModel.updateSources(source?.id)")) &&
                        retrieve >= 0 && receipt > retrieve && defined > receipt && apply > defined &&
                        viewModel.indexOf("adBlockModel.apply()", apply) > apply);
        assertTrue("A receipt must match both the imported scope and the current selection.",
                viewModel.contains("importedConfiguration == expectedConfiguration && " +
                        "configuration == SourceApplyState.fingerprint(hostsSourceDao.getAll())") &&
                        viewModel.contains("snapshot != null && revision == mConfigurationRevision"));
        assertTrue("Update all must show source-specific running feedback.",
                snackbar.contains("if (status == ApplyStatus.RUNNING) { if (changed) showLoading()") &&
                        snackbar.contains("if (sourceViewModel != null) " +
                                "waitSnackbar.setText(R.string.sources_apply_installing)"));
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
