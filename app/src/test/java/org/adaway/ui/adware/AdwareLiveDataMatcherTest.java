package org.adaway.ui.adware;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

public class AdwareLiveDataMatcherTest {
    @Test
    public void matcherScansEveryInstalledComponentType() throws Exception {
        String source = readAdwareLiveData();

        assertTrue("Package queries must request activities, receivers and services.",
                source.contains("val flags = PackageManager.GET_ACTIVITIES or "
                        + "PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES")
                        && source.contains("inspect: (String, Int) -> PackageInfo = pm::getPackageInfo")
                        && source.contains("val info = inspect(app.packageName, flags)")
                        && source.contains("if (!isAdware(info)) continue"));
        assertTrue("A matching activity, receiver or service must suffice independently.",
                source.contains("checkComponent(info.activities) || checkComponent(info.receivers) "
                        + "|| checkComponent(info.services)"));
    }

    @Test
    public void signaturePrefixesStayWellFormedForPrefixMatching() throws Exception {
        String[] prefixes = adPackagePrefixes();
        Set<String> uniquePrefixes = new HashSet<>();

        assertTrue("Adware matcher must keep at least one signature prefix.", prefixes.length > 0);
        for (String prefix : prefixes) {
            assertFalse("Adware signature prefix must not be blank.", prefix.trim().isEmpty());
            assertEquals("Adware signature prefix must not contain trim-sensitive whitespace.",
                    prefix, prefix.trim());
            assertTrue("Adware signature prefix must be a package-prefix ending in '.': " + prefix,
                    prefix.endsWith("."));
            assertTrue("Adware signature prefix must not start with '.': " + prefix,
                    !prefix.startsWith("."));
            assertTrue("Adware signature prefixes must be unique: " + prefix,
                    uniquePrefixes.add(prefix));
        }

        assertContains(prefixes, "com.airpush.");
        assertContains(prefixes, "com.Leadbolt.");
        assertContains(prefixes, "com.tapjoy.");
    }

    @Test
    public void matcherUsesComponentPrefixBoundary() throws Exception {
        String source = readAdwareLiveData();

        assertTrue("Adware matcher must compare component names against signature prefixes.",
                source.contains("componentName.startsWith(adPackagePrefix)"));
        assertFalse("Adware matcher must not flag arbitrary component-name substrings.",
                source.contains("componentName.contains(adPackagePrefix)"));
    }

    @Test
    public void scannerCopyDisclosesStaticSignatureFreshnessLimit() throws Exception {
        String strings = readRepoFile("app/src/main/res/values/strings.xml");
        String layout = readRepoFile("app/src/main/res/layout/adware_fragment.xml");

        assertTrue("Adware scanner copy must disclose that signatures are static.",
                strings.contains("Detection uses a static list of known adware " +
                        "component prefixes"));
        assertTrue("Adware scanner copy must warn that newer SDKs may be missed.",
                strings.contains("It may miss newer SDKs"));
        assertTrue("Adware scanner copy must define release-review ownership.",
                strings.contains("review these signatures before each release"));
        assertTrue("Adware scanner layout must render the static-signature notice.",
                layout.contains("android:id=\"@+id/adware_signature_notice\"") &&
                        layout.contains("android:text=\"@string/adware_signature_notice\""));
    }

    private static void assertContains(String[] values, String expected) {
        for (String value : values) {
            if (expected.equals(value)) {
                return;
            }
        }
        assertTrue("Expected adware signatures to include " + expected, false);
    }

    private static String[] adPackagePrefixes() throws Exception {
        Field field = AdwareLiveData.class.getDeclaredField("AD_PACKAGE_PREFIXES");
        field.setAccessible(true);
        return (String[]) field.get(null);
    }

    private static String readAdwareLiveData() throws Exception {
        return readRepoFile("app/src/main/kotlin/org/adaway/ui/adware/AdwareLiveData.kt");
    }

    private static String readRepoFile(String relativePath) throws Exception {
        byte[] bytes = Files.readAllBytes(resolveRepoFile(relativePath));
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static Path resolveRepoFile(String relativePath) {
        Path cwd = Paths.get("").toAbsolutePath();
        Path repo = Files.isDirectory(cwd.resolve("app")) ? cwd : cwd.getParent();
        return repo.resolve(relativePath);
    }
}
