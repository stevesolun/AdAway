package org.adaway.security;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

public class CrashSurfaceHardeningTest {

    @Test
    public void bootReceiverRequestsUserRecoveryWithoutStartingAnActivityOrVpn() throws IOException {
        String source = read("app/src/main/kotlin/org/adaway/broadcast/BootRestoreController.kt");
        int permissionBranch = source.indexOf("if (prepareIntent != null)");
        int requestNotification = source.indexOf("vpnGateway.requestPermissionNotification(context)",
                permissionBranch);
        int returnAfterPermissionRequest = source.indexOf("return", requestNotification);
        int startVpnService = source.indexOf("vpnGateway.start(context)",
                returnAfterPermissionRequest);

        assertTrue("Missing consent must offer user-initiated recovery.",
                permissionBranch >= 0 && requestNotification > permissionBranch);
        assertFalse("Boot recovery must not launch a background permission Activity.",
                source.contains("startActivity("));
        assertTrue("Boot restore must not start the VPN service until VPN permission is granted.",
                requestNotification < returnAfterPermissionRequest
                        && returnAfterPermissionRequest < startVpnService);
    }

    @Test
    public void apkDownloadReceiverContainsInstallerIntentExceptionGuards() throws IOException {
        String source = read("app/src/main/kotlin/org/adaway/model/update/ApkDownloadReceiver.kt");

        assertTrue("Updater must check installer/settings handlers before startActivity.",
                source.contains("resolveActivity(context.packageManager)"));
        assertTrue("Updater must contain missing Activity handlers.",
                source.contains("ActivityNotFoundException"));
        assertTrue("Updater must contain installer permission/security failures.",
                source.contains("SecurityException"));
    }

    @Test
    public void updateViewModelGuardsUnavailableDownloadCursorAndColumns() throws IOException {
        String source = read("app/src/main/kotlin/org/adaway/ui/update/UpdateViewModel.kt");

        assertTrue("Progress tracking must handle a missing DownloadManager service.",
                source.contains("downloadManager == null"));
        assertTrue("Progress tracking must handle a null query cursor.",
                source.contains("cursor == null"));
        assertTrue("Progress tracking must reject missing status columns.",
                source.contains("statusColumnIndex < 0"));
        assertTrue("Progress tracking must reject missing progress columns.",
                source.contains("totalSizeColumnIndex < 0")
                        && source.contains("bytesDownloadedColumnIndex < 0"));
    }

    @Test
    public void quickSettingsTileToleratesMissingTileHandle() throws IOException {
        String source = read("app/src/main/kotlin/org/adaway/tile/AdBlockingTileService.kt");

        assertTrue("Quick Settings tile updates must tolerate getQsTile() returning null.",
                source.contains("val tile = qsTile ?: return") &&
                        source.contains("tile.updateTile()") &&
                        source.indexOf("val tile = qsTile ?: return")
                                < source.indexOf("tile.state ="));
    }

    @Test
    public void moreGithubHelpLinkToleratesMissingExternalActivity() throws IOException {
        String source = read("app/src/main/kotlin/org/adaway/ui/more/MoreFragment.kt");

        assertTrue("More GitHub/Help row must use a crash-safe external link helper.",
                source.contains("openExternalUri(Uri.parse(GITHUB_URL))"));
        assertTrue("External links must check for an available Activity before launch.",
                source.contains("resolveActivity(requireContext().packageManager)"));
        assertTrue("External links must catch missing or blocked Activity launches.",
                source.contains("catch (exception: ActivityNotFoundException)") &&
                        source.contains("catch (exception: SecurityException)"));
        assertTrue("More GitHub/Help row must not directly start an unguarded ACTION_VIEW.",
                !source.contains("startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_URL)))"));
    }

    private static String read(String relativePath) throws IOException {
        Path path = repoDir().resolve(relativePath);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static Path repoDir() {
        Path cwd = Paths.get("").toAbsolutePath();
        if (Files.isDirectory(cwd.resolve("src/main"))) {
            Path parent = cwd.getParent();
            return parent != null && cwd.getFileName().toString().equals("app") ? parent : cwd;
        }
        return cwd;
    }
}
