package org.adaway.ui.adware

/**
 * An installed application detected by the adware scanner, for use with SimpleAdapter.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AdwareInstall(applicationName: String, packageName: String) :
    HashMap<String, String>(2), Comparable<AdwareInstall> {
    init {
        put(APPLICATION_NAME_KEY, applicationName)
        put(PACKAGE_NAME_KEY, packageName)
    }

    override fun compareTo(other: AdwareInstall): Int {
        val byName = getValue(APPLICATION_NAME_KEY).compareTo(other.getValue(APPLICATION_NAME_KEY))
        if (byName != 0) return byName
        return getValue(PACKAGE_NAME_KEY).compareTo(other.getValue(PACKAGE_NAME_KEY))
    }

    companion object {
        const val APPLICATION_NAME_KEY = "app_name"
        const val PACKAGE_NAME_KEY = "package_name"
    }
}
