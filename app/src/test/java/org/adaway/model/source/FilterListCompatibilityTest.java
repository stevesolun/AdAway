package org.adaway.model.source;

import org.adaway.R;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FilterListCompatibilityTest {

    @Test
    public void isBulkSafe_acceptsExactDnsSyntaxesOnly() {
        assertTrue(FilterListCompatibility.isBulkSafe(new int[]{1}));
        assertTrue(FilterListCompatibility.isBulkSafe(new int[]{2}));
        assertTrue(FilterListCompatibility.isBulkSafe(new int[]{14}));
        assertTrue(FilterListCompatibility.isBulkSafe(new int[]{1, 2, 14}));
    }

    @Test
    public void isBulkSafe_rejectsUnknownAndBrowserRuleSyntaxes() {
        assertFalse(FilterListCompatibility.isBulkSafe(null));
        assertFalse(FilterListCompatibility.isBulkSafe(new int[0]));
        assertFalse(FilterListCompatibility.isBulkSafe(new int[]{3}));
        assertFalse(FilterListCompatibility.isBulkSafe(new int[]{4}));
        assertFalse(FilterListCompatibility.isBulkSafe(new int[]{6}));
        assertFalse(FilterListCompatibility.isBulkSafe(new int[]{20}));
        assertFalse(FilterListCompatibility.isBulkSafe(new int[]{29}));
        assertFalse(FilterListCompatibility.isBulkSafe(new int[]{1, 3}));
    }

    @Test
    public void isUsableDownloadUrl_acceptsHttpsTextListUrls() {
        assertTrue(FilterListCompatibility.isUsableDownloadUrl("https://adaway.org/hosts.txt"));
        assertTrue(FilterListCompatibility.isUsableDownloadUrl(
                "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts"));
    }

    @Test
    public void directoryDoesNotOfferDownloadsOfArchivesOrWebPagesWithQueries() {
        for (String path : new String[]{"list.ZIP?download=1", "index.html#hosts",
                "list%2Eapk?raw=1", "repo/%62lob/main/list.txt", "hosts.pdf/?raw=1"}) {
            assertFalse(path, FilterListCompatibility.isUsableDownloadUrl("https://example.com/" + path));
        }
    }

    @Test
    public void directoryKeepsRawTextWhenOnlyTheQueryLooksLikeAnArchiveOrWebPage() {
        assertTrue(FilterListCompatibility.isUsableDownloadUrl(
                "https://example.com/hosts.txt?ref=/blob/archive.zip"));
        assertTrue(FilterListCompatibility.isUsableDownloadUrl("https://example.com/hosts.txt#help.htm"));
    }

    @Test
    public void isUsableDownloadUrl_rejectsNonRawOrBinaryUrls() {
        assertFalse(FilterListCompatibility.isUsableDownloadUrl(null));
        assertFalse(FilterListCompatibility.isUsableDownloadUrl("http://example.com/hosts.txt"));
        assertFalse(FilterListCompatibility.isUsableDownloadUrl(
                "https://github.com/example/repo/blob/main/hosts.txt"));
        assertFalse(FilterListCompatibility.isUsableDownloadUrl("https://example.com/list.zip"));
        assertFalse(FilterListCompatibility.isUsableDownloadUrl("https://example.com/readme.html"));
    }

    @Test
    public void capabilitySummaryDisclosesSafeAndSkippedSemantics() {
        assertEquals("DNS-safe: exact hosts and plain domains",
                FilterListCompatibility.rowSummary(new int[]{1, 2}));
        assertEquals(R.string.filter_support_dns,
                FilterListCompatibility.disclosure(new int[]{1, 2}).getDetail());

        assertEquals("Limited support: browser semantics skipped",
                FilterListCompatibility.rowSummary(new int[]{3}));
        assertEquals(R.string.filter_support_domains,
                FilterListCompatibility.disclosure(new int[]{3}).getDetail());

        assertEquals("Limited support: unknown syntax",
                FilterListCompatibility.rowSummary(null));
        assertEquals(R.string.filter_support_unknown,
                FilterListCompatibility.disclosure(null).getDetail());
        assertEquals(FilterListCompatibility.Disclosure.UNKNOWN,
                FilterListCompatibility.disclosure(new int[0]));
    }

    @Test
    public void decodeSyntaxIdsReturnsValidIdsOrNullForUnknownMetadata() {
        assertEquals("1,2,14", FilterListCompatibility.encodeSyntaxIds(
                FilterListCompatibility.decodeSyntaxIds("1, 2,14")));

        assertFalse(FilterListCompatibility.isBulkSafe(
                FilterListCompatibility.decodeSyntaxIds("3")));
        assertEquals("Limited support: unknown syntax",
                FilterListCompatibility.rowSummary(
                        FilterListCompatibility.decodeSyntaxIds("1,,2")));
        assertEquals("Limited support: unknown syntax",
                FilterListCompatibility.rowSummary(
                        FilterListCompatibility.decodeSyntaxIds("not-a-syntax")));
        assertEquals("Limited support: unknown syntax",
                FilterListCompatibility.rowSummary(
                        FilterListCompatibility.decodeSyntaxIds("0")));
    }
}
