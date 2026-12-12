package org.adaway.ui.lists

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import org.adaway.ui.lists.ListsActivity.Companion.ALLOWED_HOSTS_TAB
import org.adaway.ui.lists.ListsActivity.Companion.BLOCKED_HOSTS_TAB
import org.adaway.ui.lists.ListsActivity.Companion.REDIRECTED_HOSTS_TAB
import org.adaway.ui.lists.type.AbstractListFragment
import org.adaway.ui.lists.type.AllowedHostsFragment
import org.adaway.ui.lists.type.BlockedHostsFragment
import org.adaway.ui.lists.type.RedirectedHostsFragment

/**
 * [FragmentStateAdapter] for the three host list tabs.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal open class ListsFragmentPagerAdapter(activity: FragmentActivity) :
    FragmentStateAdapter(activity) {
    private val fragmentManager = activity.supportFragmentManager

    override fun createFragment(position: Int): Fragment = when (position) {
        BLOCKED_HOSTS_TAB -> BlockedHostsFragment()
        ALLOWED_HOSTS_TAB -> AllowedHostsFragment()
        REDIRECTED_HOSTS_TAB -> RedirectedHostsFragment()
        else -> error("Position $position is not supported.")
    }

    override fun getItemCount(): Int = 3

    open fun ensureActionModeCanceled() {
        for (fragment in fragmentManager.fragments) {
            if (fragment is AbstractListFragment) fragment.ensureActionModeCanceled()
        }
    }

    open fun addItem(position: Int) {
        // FragmentStateAdapter can restore a tab without calling createFragment().
        for (fragment in fragmentManager.fragments) {
            if (fragment !is AbstractListFragment || !fragment.isAdded || fragment.view == null) continue
            val matches = when (position) {
                BLOCKED_HOSTS_TAB -> fragment is BlockedHostsFragment
                ALLOWED_HOSTS_TAB -> fragment is AllowedHostsFragment
                REDIRECTED_HOSTS_TAB -> fragment is RedirectedHostsFragment
                else -> false
            }
            if (matches) {
                fragment.addItem()
                return
            }
        }
    }
}
