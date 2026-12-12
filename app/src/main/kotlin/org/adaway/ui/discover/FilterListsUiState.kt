package org.adaway.ui.discover

internal object FilterListsUiState {
    const val EMPTY_HIDDEN = 0
    const val LOAD_FAILED = 1
    const val NO_LISTS = 2
    const val NO_MATCHES = 3
    const val LOADING = 4

    @JvmStatic
    fun resolve(
        loading: Boolean,
        loadFailed: Boolean,
        totalCount: Int,
        filteredCount: Int,
        hasActiveFilters: Boolean,
    ): Int = when {
        totalCount <= 0 && loading -> LOADING
        totalCount <= 0 && loadFailed -> LOAD_FAILED
        totalCount <= 0 -> NO_LISTS
        filteredCount <= 0 && hasActiveFilters -> NO_MATCHES
        else -> EMPTY_HIDDEN
    }
}
