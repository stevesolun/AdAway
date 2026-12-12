package org.adaway.model.adblocking

/**
 * Ad blocking methods and their persisted preference codes.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class AdBlockMethod(private val code: Int) {
    UNDEFINED(0),
    ROOT(1),
    VPN(2);

    fun toCode(): Int = code

    companion object {
        @JvmStatic
        fun fromCode(code: Int): AdBlockMethod = entries.firstOrNull { it.code == code } ?: UNDEFINED
    }
}
