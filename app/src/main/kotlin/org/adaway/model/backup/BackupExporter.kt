package org.adaway.model.backup

import android.content.Context
import android.net.Uri
import android.widget.Toast
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.util.AppExecutors
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * Exports user lists and hosts sources to a backup file.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class BackupExporter private constructor() {
    companion object {
        /** Export all user lists and hosts sources to the selected document. */
        @JvmStatic
        fun exportToBackup(context: Context, backupUri: Uri) {
            val appContext = context.applicationContext
            AppExecutors.getInstance().diskIO().execute {
                val message = try {
                    exportBackup(appContext, backupUri)
                    appContext.getString(R.string.export_success, getFileNameFromUri(backupUri))
                } catch (e: IOException) {
                    Timber.e("Failed to export backup (%s).", e.javaClass.simpleName)
                    exportErrorMessage(appContext, backupUri, e)
                } catch (e: RuntimeException) {
                    Timber.e("Failed to export backup (%s).", e.javaClass.simpleName)
                    exportErrorMessage(appContext, backupUri, e)
                }
                AppExecutors.getInstance().mainThread().execute {
                    Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
                }
            }
        }

        private fun getFileNameFromUri(backupUri: Uri): String =
            backupUri.path?.let { File(it).name }.orEmpty()

        internal fun exportErrorMessage(context: Context, uri: Uri, failure: Exception): String {
            val invalid = failure.cause as? BackupFormat.InvalidRule
                ?: return context.getString(R.string.export_failed, getFileNameFromUri(uri))
            val tab = when (invalid.list) {
                ListType.BLOCKED -> R.string.lists_tab_blocked
                ListType.ALLOWED -> R.string.lists_tab_allowed
                ListType.REDIRECTED -> R.string.lists_tab_redirected
            }
            return context.getString(R.string.export_invalid_rule, context.getString(tab))
        }

        @JvmStatic
        @Throws(IOException::class)
        fun exportBackup(context: Context, backupUri: Uri) {
            exportBackup(context, backupUri, AppDatabase.getInstance(context))
        }

        @JvmStatic
        @Throws(IOException::class)
        fun exportBackup(context: Context, backupUri: Uri, database: AppDatabase) {
            try {
                // Validate and serialize before opening the destination, which truncates it.
                val serialized = BackupFormat.serializeBackup(
                    makeBackup(database.hostsListItemDao().getUserList(), database.hostsSourceDao().getAll()),
                )
                context.contentResolver.openOutputStream(backupUri, "wt").use { outputStream ->
                    if (outputStream == null) {
                        throw IOException("Backup provider returned no output stream.")
                    }
                    outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(serialized) }
                }
            } catch (e: JSONException) {
                throw IOException("Failed to generate backup.", e)
            } catch (e: SecurityException) {
                throw IOException("Backup write permission denied.", e)
            } catch (e: IOException) {
                throw IOException("Could not write file.", e)
            }
        }

        @JvmStatic
        @JvmName("makeBackup")
        @Throws(JSONException::class)
        internal fun makeBackup(userHosts: List<HostListItem>, sources: List<HostsSource>): JSONObject {
            val sourceArray = JSONArray()
            for (source in sources) {
                sourceArray.put(BackupFormat.sourceToJson(source))
            }

            fun rules(type: ListType): JSONArray {
                val array = JSONArray()
                for (host in userHosts) {
                    if (host.type == type) array.put(BackupFormat.hostToJson(host))
                }
                return array
            }

            return JSONObject()
                .put(BackupFormat.SOURCES_KEY, sourceArray)
                .put(BackupFormat.BLOCKED_KEY, rules(ListType.BLOCKED))
                .put(BackupFormat.ALLOWED_KEY, rules(ListType.ALLOWED))
                .put(BackupFormat.REDIRECTED_KEY, rules(ListType.REDIRECTED))
        }
    }
}
