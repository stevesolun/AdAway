package org.adaway.ui.hosts

/** Relationship between an active profile's baseline URLs and currently enabled sources. */
enum class FilterProfileState {
    NONE,
    EXACT,
    EXTENDED,
    PARTIAL;

    companion object {
        @JvmStatic
        fun resolve(profileUrls: Set<String>?, enabledUrls: Set<String>?): FilterProfileState =
            when {
                profileUrls.isNullOrEmpty() -> NONE
                enabledUrls.isNullOrEmpty() -> PARTIAL
                enabledUrls == profileUrls -> EXACT
                enabledUrls.containsAll(profileUrls) -> EXTENDED
                else -> PARTIAL
            }
    }
}
