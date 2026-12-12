package org.adaway.ui.prefs.exclusion

import android.graphics.drawable.Drawable

/**
 * An installed user application that can be excluded from the VPN.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class UserApp internal constructor(
    name: CharSequence,
    @JvmField val packageName: CharSequence,
    @JvmField val icon: Drawable?,
    @JvmField var excluded: Boolean,
) : Comparable<UserApp> {
    @JvmField val name: String = name.toString()

    override fun compareTo(other: UserApp): Int = name.compareTo(other.name)
}
