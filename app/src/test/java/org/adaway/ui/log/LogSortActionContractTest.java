/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.ui.log;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class LogSortActionContractTest {
    @Test
    public void sortMenuActionRoutesToViewModelToggleAndResortsCurrentRows()
            throws Exception {
        String menu = readRepoFile("app/src/main/res/menu/log_menu.xml");
        String activity = readRepoFile("app/src/main/kotlin/org/adaway/ui/log/LogActivity.kt")
                .replaceAll("\\s+", " ");
        String viewModel = readRepoFile("app/src/main/kotlin/org/adaway/ui/log/LogViewModel.kt")
                .replaceAll("\\s+", " ");

        assertTrue("DNS log menu must expose sort through the stable sort action id.",
                menu.contains("android:id=\"@+id/sort\"") &&
                        menu.contains("android:title=\"@string/tcpdump_menu_sort\""));
        assertTrue("DNS log Activity must inflate the menu that contains the sort action.",
                activity.contains("menuInflater.inflate(R.menu.log_menu, menu)"));

        assertTrue("Sort menu selection must call the ViewModel sort toggle and consume the event.",
                activity.contains("fun onOptionsItemSelected(item: MenuItem): Boolean { "
                        + "when (item.itemId) { R.id.sort -> model.toggleSort() "
                        + "R.id.delete -> model.clearLogs() "
                        + "else -> return super.onOptionsItemSelected(item) } return true }"));

        assertTrue("Sort toggle must alternate between alphabetical and top-level-domain ordering.",
                viewModel.contains("fun toggleSort() { val next = if (sort == LogEntrySort.ALPHABETICAL) "
                        + "{ LogEntrySort.TOP_LEVEL_DOMAIN } else { LogEntrySort.ALPHABETICAL } "
                        + "sortDnsRequests(next) }"));

        assertTrue("Sort action must re-sort the current rows and publish the sorted list.",
                viewModel.contains("private fun sortDnsRequests(sort: LogEntrySort) { "
                        + "this.sort = sort val entries = logEntries.value if (entries != null) { "
                        + "val sortedEntries = ArrayList(entries) sortedEntries.sortWith(sort.comparator()) "
                        + "logEntries.value = sortedEntries }"));
    }

    private static String readRepoFile(String relativePath) throws Exception {
        return new String(Files.readAllBytes(resolveRepoFile(relativePath)), StandardCharsets.UTF_8)
                .replace("\r\n", "\n")
                .replace('\r', '\n');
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
