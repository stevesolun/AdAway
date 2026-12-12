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
import android.widget.EditText
import androidx.lifecycle.LiveData
import androidx.paging.PagingData
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.adaway.R
import org.adaway.databinding.ListsAllowedDialogBinding
import org.adaway.databinding.ListsBlockedDialogBinding
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.RuleKind
import org.adaway.ui.dialog.AlertDialogValidator
import org.adaway.ui.lists.RuleInput
import org.adaway.util.RegexUtils

/**
 * Displays and manages allowed hosts, including wildcard rules.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AllowedHostsFragment : AbstractListFragment() {
    override fun getData(): LiveData<PagingData<HostListItem>> =
        checkNotNull(mViewModel).getAllowedListItems()

    override fun addItem() = showEditor(null)

    override fun editItem(item: HostListItem) = showEditor(item)

    private fun showEditor(item: HostListItem?) {
        val host = mActivity ?: return
        val inflater = LayoutInflater.from(host)
        val suffix = item?.kind == RuleKind.SUFFIX
        // The plain hostname layout has no misleading wildcard hint for a suffix.
        val (root, editor) = if (suffix) {
            ListsBlockedDialogBinding.inflate(inflater).let { it.root to it.listDialogHostname }
        } else {
            ListsAllowedDialogBinding.inflate(inflater).let { it.root to it.listDialogHostname }
        }
        if (item != null) {
            editor.setText(item.getHost())
            editor.setSelection(editor.length())
        }
        val builder = MaterialAlertDialogBuilder(host)
            .setCancelable(true)
            .setTitle(if (item == null) R.string.list_add_dialog_white else R.string.list_edit_dialog_white)
            .setView(root)
            .setNegativeButton(R.string.button_cancel, null)
        if (suffix) builder.setMessage(R.string.rule_suffix_edit)
        fun valid(name: String) = validateHostname(editor, name, suffix)
        val action = if (item == null) R.string.button_add else R.string.button_save
        val dialog = showRuleDialog(builder, action) { model ->
            val input = editor.text.toString()
            if (item == null) {
                parseHostnames(input, ::valid)?.let { model.addListItems(ALLOWED, it) }
            } else {
                model.updateListItem(item, input, null)
            }
        } ?: return
        val initiallyValid = item != null && valid(item.host)
        editor.addTextChangedListener(AlertDialogValidator(dialog, { input ->
            if (item == null) {
                editor.error = null
                parseHostnames(input, ::valid) != null
            } else {
                valid(input)
            }
        }, initiallyValid))
    }

    private fun validateHostname(editor: EditText, hostname: String, suffix: Boolean): Boolean {
        val limit = RegexUtils.MAX_HOSTNAME_LENGTH
        editor.error = when {
            hostname.length > limit -> editor.context.getString(R.string.list_dialog_hostname_too_long, limit)
            suffix && ('*' in hostname || '?' in hostname) -> editor.context.getString(R.string.rule_suffix_edit)
            else -> null
        }
        return RuleInput.hostname(hostname, wildcards = !suffix) != null
    }
}
