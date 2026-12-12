package org.adaway.security;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertTrue;

public class SystemReceiverContractTest {

    @Test
    public void packageReplaceReceiverRepairsScheduledWorkFromPreferences() throws IOException {
        String receiver = read("app/src/main/kotlin/org/adaway/broadcast/UpdateReceiver.kt");
        String sourceUpdate = read(
                "app/src/main/kotlin/org/adaway/model/source/SourceUpdateService.kt");
        String apkUpdate = read("app/src/main/kotlin/org/adaway/model/update/ApkUpdateService.kt");
        String filterSetUpdate = read(
                "app/src/main/kotlin/org/adaway/ui/hosts/FilterSetUpdateService.kt");

        assertTrue("Package replace receiver must guard on MY_PACKAGE_REPLACED.",
                receiver.contains("intent?.action == ACTION_MY_PACKAGE_REPLACED"));
        assertTrue("Package replace receiver must repair hosts update work.",
                receiver.contains("SourceUpdateService.syncPreferences(context)"));
        assertTrue("Package replace receiver must repair APK update work.",
                receiver.contains("ApkUpdateService.syncPreferences(context)"));
        assertTrue("Package replace receiver must repair filter-set update work.",
                receiver.contains("FilterSetUpdateService.syncPreferences(context)"));

        assertTrue("Hosts update preference repair must be public for receivers.",
                sourceUpdate.replaceAll("\\s+", " ").contains("@JvmStatic fun syncPreferences(context: Context)"));
        assertTrue("APK update preference repair must be public for receivers.",
                apkUpdate.contains("fun syncPreferences(context: Context)"));
        boolean hasFilterSetSync = filterSetUpdate.contains(
                "fun syncPreferences(context: Context)")
                && filterSetUpdate.contains("FilterSetStore.ensureGlobalDefaults(context)")
                && filterSetUpdate.contains("FilterSetStore.isGlobalScheduleEnabled(context)")
                && filterSetUpdate.contains("enable(context)")
                && filterSetUpdate.contains("disable(context)");
        assertTrue("Filter-set repair must restore defaults before deciding work state.",
                hasFilterSetSync);
    }

    @Test
    public void launcherShortcutsUseLiteralInstalledPackage() throws IOException {
        String build = read("app/build.gradle");
        String shortcuts = read("app/src/main/res/xml/shortcuts.xml");

        Matcher id = Pattern.compile("(?m)^\\s*applicationId\\s*=\\s*'([^']+)'\\s*$").matcher(build);
        assertTrue("Expected explicit installed package.", id.find());
        assertTrue("All static shortcut intents must name the installed package literally.",
                count(shortcuts, "android:targetPackage=\"" + id.group(1) + "\"") == 3);
        assertTrue("Preferences shortcut target must remain explicit.",
                shortcuts.contains("android:targetClass=\"org.adaway.ui.prefs.PrefsActivity\""));
        assertTrue("DNS requests shortcut target must remain explicit.",
                shortcuts.contains("android:targetClass=\"org.adaway.ui.log.LogActivity\""));
        assertTrue("Your lists shortcut target must remain explicit.",
                shortcuts.contains("android:targetClass=\"org.adaway.ui.lists.ListsActivity\""));
    }

    private static int count(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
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
