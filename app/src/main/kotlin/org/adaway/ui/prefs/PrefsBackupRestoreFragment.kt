package org.adaway.ui.prefs

import android.content.Context
import android.content.Intent
import android.content.Intent.CATEGORY_OPENABLE
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import org.adaway.R
import org.adaway.model.backup.BackupExporter
import org.adaway.model.backup.BackupImporter
import org.adaway.util.Constants.PREFS_NAME

/**
 * Preferences for backing up and restoring block rules.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PrefsBackupRestoreFragment : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = PREFS_NAME
        addPreferencesFromResource(R.xml.preferences_backup_restore)

        val importActivityLauncher = registerForActivityResult(object : OpenDocument() {
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input).addCategory(CATEGORY_OPENABLE)
        }) { backupUri ->
            if (backupUri != null) BackupImporter.importFromBackup(requireContext(), backupUri)
        }
        val exportActivityLauncher = registerForActivityResult(CreateDocument(JSON_MIME_TYPE)) { backupUri ->
            if (backupUri != null) BackupExporter.exportToBackup(requireContext(), backupUri)
        }

        findPreference<Preference>(getString(R.string.pref_backup_key))?.setOnPreferenceClickListener {
            launchExternal(R.string.pref_picker_unavailable) {
                exportActivityLauncher.launch(BACKUP_FILE_NAME)
            }
            true
        }
        findPreference<Preference>(getString(R.string.pref_restore_key))?.setOnPreferenceClickListener {
            launchExternal(R.string.pref_picker_unavailable) {
                importActivityLauncher.launch(restoreMimeTypes(Build.VERSION.SDK_INT))
            }
            true
        }
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        PrefsActivity.setAppBarTitle(this, R.string.pref_backup_restore_title)
    }

    companion object {
        private const val JSON_MIME_TYPE = "application/json"
        private const val BACKUP_FILE_NAME = "adaway-backup.json"

        internal fun restoreMimeTypes(sdkInt: Int): Array<String> = when {
            sdkInt < 28 -> arrayOf("*/*")
            sdkInt < 29 -> arrayOf(JSON_MIME_TYPE, "application/octet-stream")
            else -> arrayOf(JSON_MIME_TYPE)
        }
    }
}
