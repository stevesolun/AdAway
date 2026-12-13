package org.adaway.ui.source

import android.app.Application
import android.database.sqlite.SQLiteException
import androidx.annotation.StringRes
import androidx.annotation.UiThread
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.SourceType.FILE
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.FileSourceImportWorker
import org.adaway.model.source.FilterListsSourceMetadata
import org.adaway.model.source.PendingSourceApply.FileChange
import org.adaway.model.source.SourceApplyState
import org.adaway.model.source.SourceUpdateService
import org.adaway.model.source.SqlUpdateDeduper
import org.adaway.ui.hosts.FilterSetStore
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.util.AppExecutors
import java.util.concurrent.Callable

/** Owns one editor's save/delete work and its result across configuration changes. */
open class SourceEditViewModel(application: Application) : AndroidViewModel(application) {
    enum class Status(@JvmField @field:StringRes @param:StringRes val mError: Int) {
        IDLE(0),
        PENDING(0),
        SUCCEEDED(0),
        DUPLICATE_URL(R.string.source_edit_duplicate_url),
        DOCUMENT_ACCESS_DENIED(R.string.source_edit_file_grant_denied),
        UPDATE_IN_PROGRESS(R.string.error_update_in_progress_message),
        SYNC_FAILED(R.string.source_edit_sync_failed),
        FAILED(R.string.source_edit_save_failed),
    }

    private val mDatabase = AppDatabase.getInstance(application)
    private val mHostsSourceDao = mDatabase.hostsSourceDao()
    private val mStatus = MutableLiveData(Status.IDLE)

    open fun getStatus(): LiveData<Status> = mStatus

    @UiThread
    open fun isMutationBlocked(): Boolean {
        // Success remains terminal until the current editor can observe it and finish.
        return mStatus.value == Status.PENDING || mStatus.value == Status.SUCCEEDED ||
            mStatus.value == Status.SYNC_FAILED
    }

    // Kotlin callers of the Java editor could also use these as properties.
    @get:JvmSynthetic @get:JvmName("getStatusCompat")
    val status: LiveData<Status> get() = getStatus()

    @get:JvmSynthetic @get:JvmName("isMutationBlockedCompat") @get:UiThread
    val isMutationBlocked: Boolean get() = isMutationBlocked()

    private data class MutationResult(
        @param:StringRes val error: Int = 0,
        val previousUrl: String? = null,
        val runtimeChanged: Boolean = false,
        val refresh: HostsSource? = null,
        val fileChange: FileChange? = null,
    )

    @UiThread
    open fun saveSource(editedId: Int, values: HostsSource, filePicked: Boolean) {
        mutate { app ->
            SourceDocumentAccess(app.contentResolver, values).use { access ->
                val result = mDatabase.runInTransaction(Callable {
                    // Bind this one document to the committed selection on either side of the edit.
                    val before = if (values.type == FILE && PreferenceHelper.getAdBlockMethod(app) == VPN) {
                        SourceApplyState.fingerprint(mHostsSourceDao.getAll())
                    } else null
                    val change = saveInTransaction(editedId, values, filePicked, access)
                    if (change.runtimeChanged && change.refresh == null) {
                        // Editing a disabled source drops its rules without queuing a replacement.
                        // Restoring the same URL and format cannot bring those rules back.
                        app.getPendingSourceApply().requireSeparateApply()
                    }
                    if (before == null || change.refresh == null) return@Callable change
                    val after = SourceApplyState.fingerprint(mHostsSourceDao.getAll())
                    val revision = app.getPendingSourceApply().beginFileChange()
                    change.copy(fileChange = FileChange(before, after, revision))
                })
                if (result.error == 0) access.committed()
                result
            }
        }
    }

    private fun saveInTransaction(
        editedId: Int,
        values: HostsSource,
        filePicked: Boolean,
        access: SourceDocumentAccess,
    ): MutationResult {
        val duplicate = mHostsSourceDao.getByUrl(values.url).orElse(null)
        if (duplicate != null && duplicate.id != editedId) {
            return MutationResult(R.string.source_edit_duplicate_url)
        }
        val current = if (editedId == -1) null else mHostsSourceDao.getById(editedId).orElse(null)
        if (editedId != -1 && (current == null || editedId == HostsSource.USER_SOURCE_ID)) {
            return MutationResult(R.string.source_edit_save_failed)
        }
        val contentChanged = current == null || current.url != values.url ||
            current.isAllowEnabled != values.isAllowEnabled ||
            current.isRedirectEnabled != values.isRedirectEnabled
        // Restored sources can lack a grant. A rename needs none; reselecting the file does.
        if ((contentChanged || filePicked) && !access.retainForSave()) {
            return MutationResult(R.string.source_edit_file_grant_denied)
        }
        if (current == null) {
            mHostsSourceDao.insert(values)
            val saved = mHostsSourceDao.getByUrl(values.url).orElse(null)
                ?: throw SQLiteException("Source was not saved.")
            return MutationResult(refresh = saved)
        }

        // Updating in place preserves selection, rules and HTTP validators for label-only edits.
        // Recreating the row cascaded away all imported rules.
        val previousUrl = current.url.takeIf { it != values.url }
        current.label = values.label
        current.url = values.url
        current.isAllowEnabled = values.isAllowEnabled
        current.isRedirectEnabled = values.isRedirectEnabled
        FilterListsSourceMetadata.copy(values, current)
        mHostsSourceDao.update(current)
        if (contentChanged) {
            clearRules(editedId)
            mHostsSourceDao.clearProperties(editedId)
            mHostsSourceDao.updateSkippedCount(editedId, 0)
            mHostsSourceDao.clearDownloadError(editedId)
            mDatabase.hostEntryDao().invalidateRootExportMaterializedCache()
        }
        return MutationResult(
            previousUrl = previousUrl,
            runtimeChanged = contentChanged,
            refresh = current.takeIf { it.isEnabled && (contentChanged || (filePicked && it.type == FILE)) },
        )
    }

    @UiThread
    open fun deleteSource(sourceId: Int) {
        mutate {
            mDatabase.runInTransaction(Callable {
                val current = mHostsSourceDao.getById(sourceId).orElse(null)
                if (current == null || current.id == HostsSource.USER_SOURCE_ID) {
                    return@Callable MutationResult(R.string.source_edit_save_failed)
                }
                clearRules(current.id)
                mHostsSourceDao.delete(current)
                mDatabase.hostEntryDao().invalidateRootExportMaterializedCache()
                MutationResult(previousUrl = current.url, runtimeChanged = true)
            })
        }
    }

    private fun clearRules(id: Int) {
        mDatabase.hostsListItemDao().clearSourceHosts(id)
        SqlUpdateDeduper.clearRootExportStage(mDatabase.openHelper.writableDatabase, id)
    }

    @UiThread
    fun retrySync() {
        if (mStatus.value == Status.SYNC_FAILED) mutate(null)
    }

    @UiThread
    private fun mutate(write: ((AdAwayApplication) -> MutationResult)?) {
        if (write != null && isMutationBlocked) return
        mStatus.value = Status.PENDING
        AppExecutors.getInstance().diskIO().execute {
            val app = getApplication<AdAwayApplication>()
            val sourceModel = app.getSourceModel()
            var committed = write == null
            var saved: MutationResult? = null
            val error = try {
                app.sourceOperations.acquire().use {
                    sourceModel.runSourceMutation {
                        // A retry rebuilds derived tables only. Never replay a committed delete.
                        val change = write?.invoke(app) ?: MutationResult(runtimeChanged = true)
                        if (change.error != 0) return@runSourceMutation change.error
                        if (write != null) {
                            committed = true
                            saved = change
                            change.previousUrl?.let { previous ->
                                SourceScheduleStore.clear(app, previous)
                                FilterSetUpdateService.syncPreferences(app)
                                if (!mHostsSourceDao.getByUrl(previous).isPresent) {
                                    SourceDocumentAccess.releaseUnused(app.contentResolver, previous)
                                }
                            }
                            FilterSetStore.markCustomProfile(app)
                        }
                        if (change.runtimeChanged) sourceModel.syncHostEntries()
                        0
                    }
                }
            } catch (_: HostErrorException) {
                if (committed) R.string.source_edit_sync_failed else R.string.error_update_in_progress_message
            } catch (_: SQLiteException) {
                if (committed) R.string.source_edit_sync_failed else R.string.source_edit_save_failed
            }
            saved?.refresh?.let { source ->
                if (source.type == FILE) FileSourceImportWorker.enqueue(app, source, saved?.fileChange)
                else SourceUpdateService.enqueueUpdateNow(app)
            }
            postMutationResult(error)
        }
    }

    private fun postMutationResult(error: Int) {
        val result = when (error) {
            0 -> Status.SUCCEEDED
            R.string.source_edit_duplicate_url -> Status.DUPLICATE_URL
            R.string.source_edit_file_grant_denied -> Status.DOCUMENT_ACCESS_DENIED
            R.string.error_update_in_progress_message -> Status.UPDATE_IN_PROGRESS
            R.string.source_edit_sync_failed -> Status.SYNC_FAILED
            else -> Status.FAILED
        }
        AppExecutors.getInstance().mainThread().execute { mStatus.value = result }
    }
}
