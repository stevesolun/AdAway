/*
 * Copyright (C) 2011-2012 Dominik Schürmann <dominik@dominikschuermann.de>
 *
 * This file is part of AdAway.
 *
 * AdAway is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AdAway is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AdAway.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.adaway.ui.adware

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.widget.SimpleAdapter
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.snackbar.Snackbar
import org.adaway.R
import org.adaway.databinding.AdwareFragmentBinding

/**
 * Scans for and uninstalls adware.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AdwareFragment : Fragment(R.layout.adware_fragment) {
    private fun getModel() = ViewModelProvider(requireActivity())[AdwareViewModel::class.java]

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = AdwareFragmentBinding.bind(view)
        val list = binding.adwareList
        val status = binding.adwareStatusText
        val model = getModel()
        val adware = model.getAdware()
        list.setOnItemClickListener { parent, _, position, _ ->
            if (this.view !== view || list.visibility != VISIBLE || position !in 0 until parent.count) {
                return@setOnItemClickListener
            }
            val install = parent.getItemAtPosition(position) as? AdwareInstall ?: return@setOnItemClickListener
            uninstallAdware(install)
        }
        fun showRetry(message: Int) {
            status.setText(message)
            status.visibility = VISIBLE
            status.setOnClickListener {
                status.setText(R.string.adware_scanning)
                status.isClickable = false
                model.refreshAdware()
            }
        }
        adware.observe(viewLifecycleOwner) { installs ->
            status.setOnClickListener(null)
            status.isClickable = false
            if (installs.isNullOrEmpty()) {
                status.setText(if (installs == null) R.string.adware_scanning else R.string.adware_empty)
                status.visibility = VISIBLE
                list.adapter = null
                list.visibility = GONE
            } else {
                list.adapter = SimpleAdapter(
                    view.context, installs, R.layout.list_two_entries,
                    arrayOf(AdwareInstall.APPLICATION_NAME_KEY, AdwareInstall.PACKAGE_NAME_KEY),
                    intArrayOf(R.id.checkbox_list_text, R.id.checkbox_list_subtext),
                )
                status.visibility = GONE
                list.visibility = VISIBLE
            }
            if (adware.isPartial) showRetry(R.string.adware_incomplete)
        }
        adware.getScanFailed().observe(viewLifecycleOwner) { failed ->
            if (failed == true) {
                showRetry(R.string.adware_scan_failed)
                list.adapter = null
                list.visibility = GONE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        getModel().refreshAdware()
    }

    private fun uninstallAdware(install: AdwareInstall) {
        val root = view ?: return
        val packageName = install[AdwareInstall.PACKAGE_NAME_KEY] ?: return
        val intent = Intent(Intent.ACTION_DELETE)
        intent.data = Uri.fromParts("package", packageName, null)
        try {
            startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // Some devices have no package installer.
        } catch (_: SecurityException) {
            // Managed devices may prohibit uninstalls.
        }
        Snackbar.make(root, R.string.update_support_link_unavailable, Snackbar.LENGTH_LONG).show()
    }
}
