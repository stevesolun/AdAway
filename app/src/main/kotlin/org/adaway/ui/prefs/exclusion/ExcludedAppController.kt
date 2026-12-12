package org.adaway.ui.prefs.exclusion

/**
 * Controls which installed user applications are excluded from the VPN.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
interface ExcludedAppController {
    fun getUserApplications(): Array<UserApp>

    fun excludeApplications(vararg applications: UserApp)

    fun includeApplications(vararg applications: UserApp)
}
