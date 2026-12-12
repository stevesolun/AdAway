package org.adaway.ui.lists.type

internal object ListsUiState {
    const val HIDDEN = 0
    const val LOAD_FAILED = 1
    const val NO_RULES = 2
    const val NO_MATCHES = 3
    const val LOADING = 4

    @JvmStatic
    fun resolve(loading: Boolean, loadFailed: Boolean, itemCount: Int, searching: Boolean): Int =
        when {
            loading -> if (itemCount > 0) HIDDEN else LOADING
            loadFailed -> LOAD_FAILED
            itemCount > 0 -> HIDDEN
            searching -> NO_MATCHES
            else -> NO_RULES
        }
}
