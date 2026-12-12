package org.adaway.ui.hosts

/** Impact of applying a saved filter profile to the currently available sources. */
class FilterProfileDiff private constructor(
    private val enable: Set<String>,
    private val disable: Set<String>,
    private val keepEnabled: Set<String>,
    private val missing: Set<String>,
) {
    @JvmName("hasSameImpact")
    internal fun hasSameImpact(other: FilterProfileDiff): Boolean =
        enable == other.enable && disable == other.disable &&
            keepEnabled == other.keepEnabled && missing == other.missing

    fun getEnableCount(): Int = enable.size

    fun getDisableCount(): Int = disable.size

    fun getUnchangedCount(): Int = keepEnabled.size

    fun getKeepEnabledCount(): Int = keepEnabled.size

    fun getMissingCount(): Int = missing.size

    fun isEmptyProfile(): Boolean = enable.isEmpty() && keepEnabled.isEmpty() && missing.isEmpty()

    fun isMissingOnlyProfile(): Boolean =
        missing.isNotEmpty() && enable.isEmpty() && keepEnabled.isEmpty()

    fun hasChanges(): Boolean = enable.isNotEmpty() || disable.isNotEmpty()

    fun weakensProtection(): Boolean = disable.isNotEmpty()

    fun disablesAllEnabledSources(): Boolean =
        disable.isNotEmpty() && enable.isEmpty() && keepEnabled.isEmpty()

    companion object {
        @JvmStatic
        fun resolve(
            currentEnabledUrls: Set<String>?,
            targetProfileUrls: Set<String>?,
            availableUrls: Set<String>?,
        ): FilterProfileDiff {
            val current = HashSet(currentEnabledUrls.orEmpty())
            val target = HashSet(targetProfileUrls.orEmpty())
            val available = HashSet(availableUrls.orEmpty())
            val enable = HashSet<String>()
            val disable = HashSet<String>()
            val keepEnabled = HashSet<String>()
            for (url in available) {
                val enabled = url in current
                val targetEnabled = url in target
                when {
                    !enabled && targetEnabled -> enable.add(url)
                    enabled && !targetEnabled -> disable.add(url)
                    enabled -> keepEnabled.add(url)
                }
            }

            val missing = HashSet(target)
            missing.removeAll(available)
            return FilterProfileDiff(enable, disable, keepEnabled, missing)
        }
    }
}
