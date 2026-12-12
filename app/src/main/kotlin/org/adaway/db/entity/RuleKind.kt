package org.adaway.db.entity

/** Describes how a rule's host value should be matched at runtime. */
enum class RuleKind(val value: Int) {
    EXACT(0),
    SUFFIX(1);

    @JvmSynthetic
    @JvmName("getValueCompat")
    fun getValue(): Int = value

    companion object {
        @JvmStatic
        fun fromValue(value: Int): RuleKind = entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Invalid value for rule kind: $value")
    }
}
