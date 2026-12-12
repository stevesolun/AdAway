package org.adaway.ui.hosts

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import org.adaway.model.source.FilterListCategory

/** Activity-scoped display choices, independent of enabled sources and saved filter sets. */
open class SourceCategoryViewState(private val state: SavedStateHandle) : ViewModel() {
    open fun isExpanded(category: FilterListCategory): Boolean =
        state.get<Boolean>(category.name) ?: when (category) {
            FilterListCategory.ADS, FilterListCategory.MALWARE,
            FilterListCategory.FILTERLISTS, FilterListCategory.CUSTOM -> true
            else -> false
        }

    open fun setExpanded(category: FilterListCategory, expanded: Boolean) {
        state[category.name] = expanded
    }
}
