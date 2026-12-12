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

package org.adaway.ui.dialog

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.adaway.R
import timber.log.Timber

/**
 * Dialogs to help install missing applications.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class MissingAppDialog {
    companion object {
        @JvmStatic
        fun showTextEditorMissingDialog(context: Context) {
            showMissingAppDialog(
                context,
                R.string.no_text_editor_title,
                R.string.no_text_editor,
                "market://details?id=jp.sblo.pandora.jota",
                "Text Edit",
            )
        }

        @JvmStatic
        fun showFileManagerMissingDialog(context: Context) {
            showMissingAppDialog(
                context,
                R.string.no_file_manager_title,
                R.string.no_file_manager,
                "market://details?id=org.openintents.filemanager",
                "OI File Manager",
            )
        }

        private fun showMissingAppDialog(
            context: Context,
            @StringRes title: Int,
            @StringRes message: Int,
            appGooglePlayUri: String,
            appFdroidQuery: String,
        ) {
            MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setMessage(message)
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setPositiveButton(R.string.button_yes) { _, _ ->
                    val play = Intent(Intent.ACTION_VIEW, Uri.parse(appGooglePlayUri))
                    if (openStore(context, play)) return@setPositiveButton

                    val fdroid = Intent(Intent.ACTION_SEARCH)
                        .setComponent(ComponentName("org.fdroid.fdroid", "org.fdroid.fdroid.SearchResults"))
                        .putExtra(SearchManager.QUERY, appFdroidQuery)
                    if (!openStore(context, fdroid)) {
                        Toast.makeText(context, R.string.update_support_link_unavailable, Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton(R.string.button_no) { dialog, _ -> dialog.dismiss() }
                .show()
        }

        private fun openStore(context: Context, intent: Intent): Boolean {
            return try {
                context.startActivity(intent)
                true
            } catch (exception: ActivityNotFoundException) {
                Timber.w(exception, "No app store available for %s", intent.action)
                false
            } catch (exception: SecurityException) {
                Timber.w(exception, "App store blocked for %s", intent.action)
                false
            }
        }
    }
}
