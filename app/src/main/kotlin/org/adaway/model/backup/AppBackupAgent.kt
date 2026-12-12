package org.adaway.model.backup

import android.app.backup.BackupAgentHelper
import android.app.backup.BackupDataInputStream
import android.app.backup.BackupDataOutput
import android.app.backup.FileBackupHelper
import android.app.backup.SharedPreferencesBackupHelper
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.util.Constants.PREFS_FILTER_SETS
import org.adaway.util.Constants.PREFS_NAME
import org.adaway.util.Constants.PREFS_SOURCE_SCHEDULES
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * Uses Android's key-value backup to avoid killing the application during backup and
 * interrupting an active VPN service. See the Backup & Restore section of the repository
 * README.md for the user-facing backup contract.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AppBackupAgent : BackupAgentHelper() {
    override fun onCreate() {
        super.onCreate()
        addHelper(PREFS_BACKUP_KEY, SharedPreferencesBackupHelper(this, PREFS_NAME))
        addHelper(
            FILTER_SETTINGS_BACKUP_KEY,
            SharedPreferencesBackupHelper(this, PREFS_FILTER_SETS, PREFS_SOURCE_SCHEDULES),
        )
        addHelper(RULES_BACKUP_KEY, SourceBackupHelper(this))
    }

    override fun onRestoreFinished() {
        super.onRestoreFinished()
        FilterSetUpdateService.syncPreferences(this)
    }

    /**
     * Backs up and restores user rules through Android's file helper.
     *
     * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
     */
    private class SourceBackupHelper(private val context: Context) :
        FileBackupHelper(context, RULES_FILE_NAME) {
        override fun performBackup(
            oldState: ParcelFileDescriptor?,
            data: BackupDataOutput,
            newState: ParcelFileDescriptor,
        ) {
            try {
                BackupExporter.exportBackup(context, getRulesFileUri())
                super.performBackup(oldState, data, newState)
            } catch (e: IOException) {
                Timber.w("Failed to export rules to backup (%s).", e.javaClass.simpleName)
            }
        }

        override fun restoreEntity(data: BackupDataInputStream) {
            super.restoreEntity(data)
            try {
                BackupImporter.importBackup(context, getRulesFileUri())
            } catch (e: IOException) {
                Timber.w("Failed to import rules from backup (%s).", e.javaClass.simpleName)
            }
        }

        private fun getRulesFileUri(): Uri = Uri.fromFile(File(context.filesDir, RULES_FILE_NAME))

        private companion object {
            private const val RULES_FILE_NAME = "rules-backup.json"
        }
    }

    private companion object {
        private const val PREFS_BACKUP_KEY = "prefs"
        private const val FILTER_SETTINGS_BACKUP_KEY = "filter-settings"
        private const val RULES_BACKUP_KEY = "rules"
    }
}
