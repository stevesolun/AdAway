package org.adaway.db.entity

/**
 * The list type of a [HostListItem].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class ListType(val value: Int) {
    BLOCKED(0),
    ALLOWED(1),
    REDIRECTED(2);

    @JvmSynthetic
    @JvmName("getValueCompat")
    fun getValue(): Int = value

    companion object {
        @JvmStatic
        fun fromValue(value: Int): ListType = entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Invalid value for list type: $value")
    }
}
