package org.adaway.model.source

import org.adaway.model.source.FilterListsDirectoryApi.ListDetails
import org.adaway.model.source.FilterListsDirectoryApi.ViewUrl
import org.json.JSONException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FilterListsParsingTest {
    @Test
    fun storedSyntaxIdsIgnoreTrailingDelimitersButRejectInternalGapsAndOverflow() {
        assertArrayEquals(intArrayOf(1, 14), FilterListCompatibility.decodeSyntaxIds("1, 14,,"))
        for (invalid in listOf(",", "1,,14", "1, ", "1,2147483648", "1,-2")) {
            assertNull(invalid, FilterListCompatibility.decodeSyntaxIds(invalid))
        }
    }

    @Test
    fun missingMetadataAndMalformedSyntaxIdsNeverGrantBulkCompatibility() {
        val lists = FilterListsDirectoryApi.parseListsJson(
            """[{"id":1},{"id":2,"description":null,"syntaxIds":[1,"invalid"]}]"""
        )
        assertArrayEquals(intArrayOf(), lists[0].syntaxIds)
        assertArrayEquals(intArrayOf(), lists[0].tagIds)
        assertArrayEquals(intArrayOf(), lists[0].languageIds)
        assertArrayEquals(intArrayOf(1, 0), lists[1].syntaxIds)
        for (list in lists) {
            assertNull(list.description)
            assertFalse(FilterListCompatibility.isBulkSafe(list.syntaxIds))
        }
    }

    @Test
    fun malformedListReportsEndpointAndRetainsJsonCause() {
        val error = assertThrows(IOException::class.java) {
            FilterListsDirectoryApi.parseListsJson("""[{"name":"missing id"}]""")
        }
        assertEquals("Failed to parse FilterLists /lists JSON", error.message)
        assertTrue(error.cause is JSONException)
    }

    @Test
    fun firstUsableUrlWinsTiesAfterRejectingPrivateAndMissingTargets() {
        val urls = listOf(
            ViewUrl(0, 30, null),
            ViewUrl(0, 20, "https://[::1]/hosts"),
            ViewUrl(0, 10, " https://one.example/hosts "),
            ViewUrl(0, 10, "https://two.example/hosts"),
        )
        val details = ListDetails(42, "Hosts", null, intArrayOf(1), urls)
        assertEquals("https://one.example/hosts", details.pickBestDownloadUrl())
    }
}
