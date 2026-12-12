package org.adaway.ui.log

import org.adaway.db.entity.ListType

/**
 * A DNS request and its runtime decision, or null for an unlisted host.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class LogEntry(
    private val host: String,
    private val type: ListType?,
    private val removable: Boolean,
) : Comparable<LogEntry> {
    open fun getHost(): String = host
    open fun getType(): ListType? = type
    open fun isRemovable(): Boolean = removable

    override fun equals(other: Any?): Boolean = other is LogEntry && javaClass == other.javaClass &&
        host == other.host && type == other.type && removable == other.removable

    override fun hashCode(): Int {
        val result = 31 * host.hashCode() + type.hashCode()
        return 31 * result + removable.hashCode()
    }

    override fun compareTo(other: LogEntry): Int = host.compareTo(other.host)
}
