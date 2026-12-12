package org.adaway.ui.source

import android.content.ContentResolver
import android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.net.Uri
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.SourceType.FILE
import timber.log.Timber

/** Keeps a newly acquired read grant only if the source's database write commits. */
internal class SourceDocumentAccess(
    private val resolver: ContentResolver,
    source: HostsSource,
) : AutoCloseable {
    private val file = if (source.type == FILE) Uri.parse(source.url) else null
    private var acquired = false

    fun retainForSave(): Boolean {
        if (file == null || hasPersistedRead(resolver, file)) return true
        return try {
            resolver.takePersistableUriPermission(file, FLAG_GRANT_READ_URI_PERMISSION)
            acquired = true
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun committed() {
        acquired = false
    }

    override fun close() {
        if (!acquired || file == null) return
        try {
            resolver.releasePersistableUriPermission(file, FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            Timber.d("Document read permission no longer held after a failed save")
        }
    }

    companion object {
        fun releaseUnused(resolver: ContentResolver, url: String) {
            val uri = Uri.parse(url)
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
            try {
                if (hasPersistedRead(resolver, uri)) {
                    resolver.releasePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
                }
            } catch (_: SecurityException) {
                Timber.d("Obsolete document permission was already revoked")
            }
        }

        @JvmStatic
        fun canSelect(resolver: ContentResolver, file: Uri, resultFlags: Int): Boolean {
            val required = FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            return (resultFlags and required) == required || hasPersistedRead(resolver, file)
        }

        @JvmStatic
        private fun hasPersistedRead(resolver: ContentResolver, file: Uri): Boolean =
            resolver.persistedUriPermissions.any { it.isReadPermission && file == it.uri }
    }
}
