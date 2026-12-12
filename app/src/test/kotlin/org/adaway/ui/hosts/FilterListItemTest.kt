package org.adaway.ui.hosts

import org.adaway.db.entity.HostsSource
import org.adaway.model.source.FilterListCategory
import org.adaway.model.source.FilterListsSourceMetadata
import org.adaway.ui.discover.DirectoryRemoval
import org.adaway.ui.hosts.FilterListItem.SourceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class FilterListItemTest {
    private val source = HostsSource().apply {
        id = 45
        label = "Personal"
        url = "https://personal.test/rules"
    }

    @Test
    fun mismatchedPickerUrlCannotLendDirectoryIdentityToAnEditedSource() {
        val picked = "https://directory.test/hosts"
        FilterListsSourceMetadata.apply(source, 7, intArrayOf(1), picked)
        source.skippedCount = 2
        val edited = SourceItem(source, false)
        assertFalse(DirectoryRemoval.hasConsistentProvenance(source))
        assertEquals(FilterListCategory.CUSTOM, edited.getCategory())
        assertEquals("2 skipped", CategorizedSourcesAdapter.buildSourceProvenanceSummary(edited))

        source.filterListSelectedUrl = null
        assertTrue(DirectoryRemoval.hasConsistentProvenance(source))
        val legacy = SourceItem(source, false)
        assertEquals(FilterListCategory.FILTERLISTS, legacy.getCategory())
        assertTrue(CategorizedSourcesAdapter.buildSourceProvenanceSummary(legacy).contains("DNS-safe"))
        assertEquals(picked, edited.getFilterListSelectedUrl())
        assertEquals(FilterListCategory.CUSTOM, edited.getCategory())

        source.filterListSelectedUrl = "  "
        assertTrue(DirectoryRemoval.hasConsistentProvenance(source))
        source.filterListSelectedUrl = source.url
        assertTrue(DirectoryRemoval.hasConsistentProvenance(source))
        source.url = "https://adaway.org/hosts.txt"
        source.filterListSelectedUrl = picked
        assertEquals(FilterListCategory.ADS, FilterListItem.categoryFor(source))
    }

    @Test
    fun updateRequiresAnEnabledSourceForFirstDownloadAndNewerCopy() {
        fun canUpdate() = SourceItem(source, source.hasNewerOnlineCopy()).canUpdate()
        source.isEnabled = false
        assertFalse(canUpdate())
        source.isEnabled = true
        assertTrue(canUpdate())
        val now = ZonedDateTime.now()
        source.localModificationDate = now
        source.onlineModificationDate = now
        assertFalse(canUpdate())
        source.onlineModificationDate = now.plusHours(1)
        assertTrue(canUpdate())
        source.isEnabled = false
        assertTrue(source.hasNewerOnlineCopy())
        assertFalse(canUpdate())
    }
}
