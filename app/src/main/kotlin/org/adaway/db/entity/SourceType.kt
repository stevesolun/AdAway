package org.adaway.db.entity

/**
 * The type of a [HostsSource].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class SourceType {
    /** Online source downloaded from a URL. */
    URL,

    /** File retrieved using the Storage Access Framework. */
    FILE,

    /** Unhandled source type. */
    UNSUPPORTED
}
