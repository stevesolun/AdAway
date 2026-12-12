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

package org.adaway.ui.lists.type

import android.view.LayoutInflater
import androidx.lifecycle.LiveData
import androidx.paging.PagingData
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.adaway.R
import org.adaway.databinding.ListsRedirectedDialogBinding
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.db.entity.RuleKind
import org.adaway.ui.dialog.AlertDialogValidator
import org.adaway.ui.lists.RuleInput
import org.adaway.util.RegexUtils

/**
 * Displays and manages redirected hosts.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class RedirectedHostsFragment : AbstractListFragment() {
    override fun isTwoRowsItem(): Boolean = true

    override fun getData(): LiveData<PagingData<HostListItem>> =
        checkNotNull(mViewModel).getRedirectedListItems()

    override fun addItem() = showEditor(null)

    override fun editItem(item: HostListItem) = showEditor(item)

    private fun showEditor(item: HostListItem?) {
        val host = mActivity ?: return
        val views = ListsRedirectedDialogBinding.inflate(LayoutInflater.from(host))
        val hostnameEditor = views.listDialogHostname
        val ipEditor = views.listDialogIp
        if (item != null) {
            hostnameEditor.setText(item.getHost())
            ipEditor.setText(item.getRedirection())
            hostnameEditor.setSelection(hostnameEditor.length())
        }
        val builder = MaterialAlertDialogBuilder(host)
            .setCancelable(true)
            .setTitle(if (item == null) R.string.list_add_dialog_redirect else R.string.list_edit_dialog_redirect)
            .setView(views.root)
            .setNegativeButton(R.string.button_cancel, null)
        if (item?.kind == RuleKind.SUFFIX) builder.setMessage(R.string.rule_suffix_edit)
        val action = if (item == null) R.string.button_add else R.string.button_save
        val dialog = showRuleDialog(builder, action) { model ->
            val hostname = hostnameEditor.text.toString()
            val ip = ipEditor.text.toString()
            if (isValidRedirect(hostname, ip)) {
                if (item == null) {
                    model.addListItem(REDIRECTED, hostname, ip)
                } else {
                    model.updateListItem(item, hostname, ip)
                }
            }
        } ?: return
        val validator = AlertDialogValidator(dialog, {
            isValidRedirect(hostnameEditor.text.toString(), ipEditor.text.toString())
        }, item != null && isValidRedirect(item.host, ipEditor.text.toString()))
        hostnameEditor.addTextChangedListener(validator)
        ipEditor.addTextChangedListener(validator)
    }

    private fun isValidRedirect(hostname: String, ip: String): Boolean =
        RuleInput.hostname(hostname) != null && RegexUtils.isValidRedirectIp(ip)
}
