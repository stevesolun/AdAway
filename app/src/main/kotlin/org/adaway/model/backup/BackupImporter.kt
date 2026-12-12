package org.adaway.model.backup

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.annotation.UiThread
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_ID
import org.adaway.db.entity.RuleKind
import org.adaway.model.backup.BackupFormat.ParsedBackup
import org.adaway.model.error.HostErrorException
import org.adaway.util.AppExecutors
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.IOException
import java.io.Reader

/**
 * Imports user lists and hosts sources from a backup file. Restoring a file source
 * does not restore its Storage Access Framework read permission.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
class BackupImporter private constructor() {
    class BackupBusyException(cause: HostErrorException) : IOException(
        "Another operation is in progress. Wait for it to finish and retry restore.",
        cause,
    )

    companion object {
        const val MAX_IMPORT_CHARACTERS = BackupFormat.MAX_CHARACTERS

        /** Import a backup from the selected document. */
        @JvmStatic
        @UiThread
        fun importFromBackup(context: Context, backupUri: Uri) {
            val appContext = context.applicationContext
            AppExecutors.getInstance().diskIO().execute {
                val message = try {
                    importBackup(appContext, backupUri)
                    R.string.import_success
                } catch (_: BackupBusyException) {
                    Timber.i("Backup restore not started: another operation is in progress.")
                    R.string.import_busy_retry
                } catch (e: IOException) {
                    Timber.e("Failed to import backup (%s).", e.javaClass.simpleName)
                    R.string.import_failed
                } catch (e: RuntimeException) {
                    Timber.e("Failed to import backup (%s).", e.javaClass.simpleName)
                    R.string.import_failed
                }
                AppExecutors.getInstance().mainThread().execute {
                    notifyImportEnd(appContext, message)
                }
            }
        }

        @UiThread
        private fun notifyImportEnd(context: Context, message: Int) {
            Toast.makeText(context, context.getString(message), Toast.LENGTH_LONG).show()
        }

        @JvmStatic
        @Throws(IOException::class)
        fun importBackup(context: Context, backupUri: Uri) {
            val backup = try {
                context.contentResolver.openInputStream(backupUri).use { inputStream ->
                    if (inputStream == null) {
                        throw IOException("Backup provider returned no input stream.")
                    }
                    val backupObject = JSONObject(readBackup(inputStream.reader(Charsets.UTF_8)))
                    BackupFormat.parseBackup(backupObject)
                }
            } catch (e: JSONException) {
                throw IOException("Failed to parse backup file.", e)
            } catch (e: SecurityException) {
                throw IOException("Backup read permission denied.", e)
            } catch (e: IOException) {
                throw IOException("Failed to read backup file.", e)
            }
            restoreBackup(context, backup)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun readBackup(reader: Reader): String {
            val content = StringBuilder()
            val buffer = CharArray(8192)
            while (true) {
                val count = reader.read(buffer)
                if (count == -1) break
                if (count > MAX_IMPORT_CHARACTERS - content.length) {
                    throw IOException("Backup exceeds maximum size.")
                }
                content.append(buffer, 0, count)
            }
            return content.toString()
        }

        @Throws(IOException::class)
        private fun restoreBackup(context: Context, backup: ParsedBackup) {
            val application = context.applicationContext as? AdAwayApplication
                ?: throw IOException("Application restore coordinator is unavailable.")
            val sourceModel = application.getSourceModel()
                ?: throw IOException("Application source model is unavailable.")
            try {
                application.getSourceOperations().acquire().use {
                    sourceModel.runSourceMutation {
                        applyBackup(AppDatabase.getInstance(application), backup)
                        try {
                            sourceModel.syncHostEntries()
                        } catch (e: RuntimeException) {
                            // The transaction committed even if rebuilding derived metadata failed.
                            application.invalidateVpnRulesCache()
                            throw e
                        }
                        null
                    }
                }
            } catch (e: HostErrorException) {
                throw BackupBusyException(e)
            } catch (e: RuntimeException) {
                throw IOException("Failed to restore backup and refresh runtime rules.", e)
            }
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun importBackup(database: AppDatabase, backupObject: JSONObject) {
            applyBackup(database, BackupFormat.parseBackup(backupObject))
        }

        private fun applyBackup(database: AppDatabase, backup: ParsedBackup) {
            val hostsSourceDao = database.hostsSourceDao()
            val hostListItemDao = database.hostsListItemDao()
            database.runInTransaction {
                for (source in backup.sources) {
                    reconcileSource(database, source)
                }
                // An allow exception and its underlying block can share a host and kind.
                // Remove only pre-restore rows before inserting the complete set.
                for (host in backup.hosts.distinctBy { it.host to it.kind }) {
                    if (host.kind == RuleKind.EXACT) {
                        hostListItemDao.deleteExactUserRules(host.host)
                    } else {
                        for (item in hostListItemDao.getSuffixEntriesForHost(host.host)) {
                            if (item.sourceId == USER_SOURCE_ID) hostListItemDao.delete(item)
                        }
                    }
                }
                hostListItemDao.insert(backup.hosts)
                hostsSourceDao.updateActiveRuleStats(USER_SOURCE_ID)
            }
        }

        private fun reconcileSource(database: AppDatabase, restored: HostsSource) {
            val sources = database.hostsSourceDao()
            val current = sources.getByUrl(restored.url).orElse(null)
            if (current == null) {
                sources.insert(restored)
                return
            }
            val id = current.id
            require(id != USER_SOURCE_ID) { "Cannot restore the reserved user source." }
            val formatChanged = current.isAllowEnabled != restored.isAllowEnabled ||
                current.isRedirectEnabled
            val selectionChanged = current.isEnabled != restored.isEnabled
            current.label = restored.label
            current.isEnabled = restored.isEnabled
            current.isAllowEnabled = restored.isAllowEnabled
            current.isRedirectEnabled = false
            sources.update(current)
            if (formatChanged) {
                // Match source-editor invalidation without replacing the source or its stable ID.
                database.hostsListItemDao().clearSourceHosts(id)
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM root_host_entries_stage WHERE source_id = ?",
                    arrayOf(id),
                )
                sources.clearProperties(id)
                sources.updateSkippedCount(id, 0)
                sources.clearDownloadError(id)
            } else {
                if (selectionChanged) {
                    sources.setSourceItemsEnabled(id, restored.isEnabled)
                }
                sources.updateActiveRuleStats(id)
            }
            if (formatChanged || selectionChanged) {
                database.hostEntryDao().invalidateRootExportMaterializedCache()
            }
        }
    }
}
