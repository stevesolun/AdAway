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
import org.adaway.databinding.ListsBlockedDialogBinding
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.RuleKind
import org.adaway.ui.dialog.AlertDialogValidator
import org.adaway.ui.lists.RuleInput

/**
 * Displays and manages blocked hosts.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class BlockedHostsFragment : AbstractListFragment() {
    override fun getData(): LiveData<PagingData<HostListItem>> =
        checkNotNull(mViewModel).getBlockedListItems()

    override fun addItem() = showEditor(null)

    override fun editItem(item: HostListItem) = showEditor(item)

    private fun showEditor(item: HostListItem?) {
        val host = mActivity ?: return
        val views = ListsBlockedDialogBinding.inflate(LayoutInflater.from(host))
        val editor = views.listDialogHostname
        if (item != null) {
            editor.setText(item.getHost())
            editor.setSelection(editor.length())
        }
        val builder = MaterialAlertDialogBuilder(host)
            .setCancelable(true)
            .setTitle(if (item == null) R.string.list_add_dialog_black else R.string.list_edit_dialog_black)
            .setView(views.root)
            .setNegativeButton(R.string.button_cancel, null)
        if (item?.kind == RuleKind.SUFFIX) builder.setMessage(R.string.rule_suffix_edit)
        fun valid(name: String) = RuleInput.hostname(name) != null
        val action = if (item == null) R.string.button_add else R.string.button_save
        val dialog = showRuleDialog(builder, action) { model ->
            val input = editor.text.toString()
            if (item == null) {
                parseHostnames(input, ::valid)?.let { model.addListItems(BLOCKED, it) }
            } else {
                model.updateListItem(item, input, null)
            }
        } ?: return
        editor.addTextChangedListener(AlertDialogValidator(dialog, { input ->
            if (item == null) {
                parseHostnames(input, ::valid) != null
            } else {
                valid(input)
            }
        }, item != null && valid(item.host)))
    }
}
