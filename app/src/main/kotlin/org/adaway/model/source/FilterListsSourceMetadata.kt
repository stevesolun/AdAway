package org.adaway.model.source

import org.adaway.db.entity.HostsSource

/** Applies durable FilterLists.com provenance to source rows. */
object FilterListsSourceMetadata {
    @JvmStatic
    fun apply(source: HostsSource, filterListId: Int, syntaxIds: IntArray?, selectedUrl: String?) {
        apply(source, filterListId, null, syntaxIds, null, null, selectedUrl)
    }

    @JvmStatic
    fun apply(
        source: HostsSource,
        filterListId: Int,
        name: String?,
        syntaxIds: IntArray?,
        tagIds: IntArray?,
        languageIds: IntArray?,
        selectedUrl: String?,
    ) {
        source.filterListId = filterListId.takeIf { it > 0 }
        source.filterListSyntaxIds = FilterListCompatibility.encodeSyntaxIds(syntaxIds)
        source.filterListCompatibility = FilterListCompatibility.describe(syntaxIds)
        source.filterListCompatibilityScore = FilterListCompatibility.score(syntaxIds)
        source.filterListSelectedUrl = selectedUrl
        source.filterListName = name
        source.filterListTagIds = FilterListCompatibility.encodeSyntaxIds(tagIds)
        source.filterListLanguageIds = FilterListCompatibility.encodeSyntaxIds(languageIds)
    }

    @JvmStatic
    fun copy(from: HostsSource, to: HostsSource) {
        to.filterListId = from.filterListId
        to.filterListSyntaxIds = from.filterListSyntaxIds
        to.filterListCompatibility = from.filterListCompatibility
        to.filterListCompatibilityScore = from.filterListCompatibilityScore
        to.filterListSelectedUrl = from.filterListSelectedUrl
        to.filterListName = from.filterListName
        to.filterListTagIds = from.filterListTagIds
        to.filterListLanguageIds = from.filterListLanguageIds
    }
}
