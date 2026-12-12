package org.adaway.ui.hosts

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.google.android.material.appbar.MaterialToolbar
import org.adaway.R

open class HostsSourcesTabFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_hosts_sources_tab, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val toolbar: MaterialToolbar = view.findViewById(R.id.hosts_sources_toolbar)
        toolbar.inflateMenu(R.menu.hosts_sources_menu)
        toolbar.setOnMenuItemClickListener { item ->
            val child = childFragmentManager.findFragmentById(R.id.hosts_sources_child_container)
            child is HostsSourcesFragment && child.handleMenuItem(item)
        }

        if (childFragmentManager.findFragmentByTag(CHILD_TAG) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.hosts_sources_child_container, HostsSourcesFragment(), CHILD_TAG)
                .commit()
        }
    }

    private companion object {
        private const val CHILD_TAG = "sources_child"
    }
}
