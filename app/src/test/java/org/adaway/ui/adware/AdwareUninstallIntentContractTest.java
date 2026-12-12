/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.ui.adware;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class AdwareUninstallIntentContractTest {
    @Test
    public void adwareInstallStoresDetectedPackageSeparatelyFromDisplayName() {
        AdwareInstall install = new AdwareInstall("Display name", "com.example.adware");

        assertEquals("Display name", install.get(AdwareInstall.APPLICATION_NAME_KEY));
        assertEquals("com.example.adware", install.get(AdwareInstall.PACKAGE_NAME_KEY));
    }

    @Test
    public void rowClickLaunchesPackageDeleteIntentForDetectedPackage()
            throws Exception {
        String fragment = readRepoFile("app/src/main/kotlin/org/adaway/ui/adware/AdwareFragment.kt");

        int clickHandler = fragment.indexOf("list.setOnItemClickListener");
        int getClickedInstall = fragment.indexOf(
                "val install = parent.getItemAtPosition(position) as? AdwareInstall ?: return@setOnItemClickListener",
                clickHandler);
        int uninstallCall = fragment.indexOf("uninstallAdware(install)", getClickedInstall);
        assertTrue("Adware list row clicks must uninstall the selected detected package.",
                clickHandler >= 0 && clickHandler < getClickedInstall &&
                        getClickedInstall < uninstallCall);

        String uninstallBlock = methodBlock(fragment, "uninstallAdware");
        int packageName = uninstallBlock.indexOf("val packageName = install[AdwareInstall.PACKAGE_NAME_KEY] ?: return");
        int deleteIntent = uninstallBlock.indexOf("val intent = Intent(Intent.ACTION_DELETE)", packageName);
        int packageUri = uninstallBlock.indexOf(
                "intent.data = Uri.fromParts(\"package\", packageName, null)", deleteIntent);
        int startActivity = uninstallBlock.indexOf("startActivity(intent)", packageUri);

        assertTrue("Uninstall must use Android's package delete action.",
                deleteIntent >= 0);
        assertTrue("Uninstall URI must be built from the detected package name key.",
                packageName >= 0 && packageName < deleteIntent && deleteIntent < packageUri
                        && packageUri < startActivity);
        assertTrue("A missing or forbidden installer must not crash the scanner.",
                uninstallBlock.contains("catch (_: ActivityNotFoundException)")
                        && uninstallBlock.contains("catch (_: SecurityException)"));
        assertFalse("Uninstall must not build a destructive package URI from display text.",
                uninstallBlock.contains("APPLICATION_NAME_KEY"));
    }

    private static String methodBlock(String source, String methodName) {
        int start = source.indexOf("private fun " + methodName + "(");
        if (start < 0) {
            throw new AssertionError("Missing method: " + methodName);
        }
        int end = source.indexOf("\n    }\n}", start);
        if (end < 0) {
            end = source.length();
        }
        return source.substring(start, end);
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
