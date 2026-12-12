package org.adaway.model.root

/**
 * Access mode for a remounted partition.
 *
 * @property option The corresponding command-line option.
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class MountType(val option: String) {
    /** Mount as read only. */
    READ_ONLY("ro"),

    /** Mount as read/write. */
    READ_WRITE("rw")
}
