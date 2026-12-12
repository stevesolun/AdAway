package org.adaway.ui.log

import androidx.annotation.StringRes
import org.adaway.R
import java.util.regex.Pattern

/**
 * Sort orders available for [LogEntry].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class LogEntrySort(@param:StringRes private val label: Int) {
    ALPHABETICAL(R.string.log_sort_alphabetical),
    TOP_LEVEL_DOMAIN(R.string.log_sort_top_level_domain);

    @StringRes
    fun getName(): Int = label

    fun comparator(): Comparator<LogEntry> = when (this) {
        ALPHABETICAL -> naturalOrder()
        TOP_LEVEL_DOMAIN -> Comparator { left, right ->
            // Pattern.split, like Java's String.split, ignores trailing empty labels.
            val a = separator.split(left.getHost())
            val b = separator.split(right.getHost())
            for (offset in 1..minOf(a.size, b.size)) {
                val comparison = a[a.size - offset].compareTo(b[b.size - offset])
                if (comparison != 0) return@Comparator comparison
            }
            a.size.compareTo(b.size)
        }
    }

    private companion object {
        val separator = Pattern.compile("\\.")
    }
}
