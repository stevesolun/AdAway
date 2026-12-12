package org.adaway.model.root

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.database.Cursor
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils.escapedString
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.dao.HostEntryDao.RootExportSnapshot
import org.adaway.db.dao.HostsSourceDao
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.error.HostError.COPY_FAIL
import org.adaway.model.error.HostError.NOT_ENOUGH_SPACE
import org.adaway.model.error.HostError.PRIVATE_FILE_FAILED
import org.adaway.model.error.HostError.REVERT_FAIL
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.SourceUpdateService
import org.adaway.model.root.MountType.READ_ONLY
import org.adaway.model.root.MountType.READ_WRITE
import org.adaway.model.root.ShellUtils.mergeAllLines
import org.adaway.util.AppExecutors
import org.adaway.util.Constants.ANDROID_SYSTEM_ETC_HOSTS
import org.adaway.util.Constants.DEFAULT_HOSTS_FILENAME
import org.adaway.util.Constants.HOSTS_FILENAME
import org.adaway.util.Constants.LINE_SEPARATOR
import org.adaway.util.Constants.LOCALHOST_HOSTNAME
import org.adaway.util.Constants.LOCALHOST_IPV4
import org.adaway.util.Constants.LOCALHOST_IPV6
import org.adaway.util.WebServerUtils
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Model for hosts file installation.
 *
 * The root ad-blocker implementations in this package rely on libsu from John Wu and
 * [Android shell commands](https://chromium.googlesource.com/aosp/platform/system/core/+/upstream/shell_and_utilities/#android-8_0-oreo).
 *
 * @param context The application context.
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class RootModel(context: Context) : AdBlockModel(context) {
    private val hostsSourceDao: HostsSourceDao
    private val hostEntryDao: HostEntryDao

    init {
        val database = AppDatabase.getInstance(context)
        hostsSourceDao = database.hostsSourceDao()
        hostEntryDao = database.hostEntryDao()
        val executor = AppExecutors.getInstance().diskIO()
        executor.execute(this::checkApplied)
        executor.execute(this::cleanupLegacyNativeProcesses)
    }

    override fun getMethod(): AdBlockMethod = AdBlockMethod.ROOT

    @Throws(HostErrorException::class)
    override fun apply() {
        setState(R.string.status_apply_sources)
        setState(R.string.status_create_new_hosts)
        createNewHostsFile()
        setState(R.string.status_copy_new_hosts)
        copyNewHostsFile()
        setState(R.string.status_check_copy)
        setState(R.string.status_hosts_updated)
        applied.postValue(true)
    }

    /**
     * Revert to the default hosts file.
     *
     * @throws HostErrorException If the hosts file could not be reverted.
     */
    @Throws(HostErrorException::class)
    override fun revert() {
        setState(R.string.status_revert)
        try {
            revertHostFile()
            if (!SourceUpdateService.discardPendingRootApply(context)) {
                throw IOException("Could not clear the pending update.")
            }
            setState(R.string.status_revert_done)
            applied.postValue(false)
        } catch (exception: IOException) {
            throw HostErrorException(REVERT_FAIL, exception)
        }
    }

    override fun isRecordingLogs(): Boolean = TcpdumpUtils.isTcpdumpRunning()

    override fun setRecordingLogs(recording: Boolean) {
        if (recording) {
            TcpdumpUtils.startTcpdump(context)
        } else {
            TcpdumpUtils.stopTcpdump()
        }
    }

    override fun getLogs(): List<String> = TcpdumpUtils.getLogs(context)

    override fun clearLogs() {
        TcpdumpUtils.clearLogFile(context)
    }

    private fun checkApplied() {
        val result = Shell.cmd("head -n 1 ${escapedString(ANDROID_SYSTEM_ETC_HOSTS)}").exec()
        val installed = if (result.isSuccess) {
            mergeAllLines(result.out).startsWith(HEADER1)
        } else {
            Timber.e("Failed to read first line of hosts file. Error code: %s", result.code)
            false
        }
        applied.postValue(installed)
    }

    private fun cleanupLegacyNativeProcesses() {
        WebServerUtils.cleanupLegacyWebServer()
        TcpdumpUtils.cleanupLegacyTcpdump()
    }

    private fun deleteNewHostsFile() {
        context.deleteFile(HOSTS_FILENAME)
    }

    @Throws(HostErrorException::class)
    private fun copyNewHostsFile() {
        try {
            copyHostsFile(HOSTS_FILENAME)
        } catch (exception: CommandException) {
            throw HostErrorException(COPY_FAIL, exception)
        }
    }

    /**
     * Create a private hosts file from downloaded hosts sources.
     *
     * @throws HostErrorException If the new hosts file could not be created.
     */
    @Throws(HostErrorException::class)
    private fun createNewHostsFile() {
        deleteNewHostsFile()
        try {
            writeStableExport(hostEntryDao) { snapshot ->
                HostsFileWriter(context.openFileOutput(HOSTS_FILENAME, MODE_PRIVATE)).use { writer ->
                    writeHostsHeader(writer)
                    writeLoopbackToHosts(writer)
                    writeHosts(writer, snapshot)
                }
            }
        } catch (exception: IOException) {
            deleteNewHostsFile()
            throw HostErrorException(PRIVATE_FILE_FAILED, exception)
        }
    }

    @Throws(IOException::class)
    private fun writeHostsHeader(writer: HostsFileWriter) {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        writer.write(HEADER1)
        writer.write(date)
        writer.newLine()
        writer.write(HEADER2)
        writer.newLine()
        writer.write(HEADER_SOURCES)
        writer.newLine()
        for (source in hostsSourceDao.getEnabled()) {
            writer.write(sourceHeader(source))
            writer.newLine()
        }
        writer.newLine()
    }

    @Throws(IOException::class)
    private fun writeLoopbackToHosts(writer: HostsFileWriter) {
        writer.write("$LOCALHOST_IPV4 $LOCALHOST_HOSTNAME")
        writer.newLine()
        writer.write("$LOCALHOST_IPV6 $LOCALHOST_HOSTNAME")
        writer.newLine()
    }

    @Throws(IOException::class)
    private fun writeHosts(writer: HostsFileWriter, snapshot: RootExportSnapshot) {
        val redirectionIpv4 = PreferenceHelper.getRedirectionIpv4(context)
        val redirectionIpv6 = PreferenceHelper.getRedirectionIpv6(context)
        val enableIpv6 = PreferenceHelper.getEnableIpv6(context)
        if (snapshot.materialized) {
            writeMaterializedHosts(writer, redirectionIpv4, redirectionIpv6, enableIpv6, snapshot)
        } else {
            writeActiveHosts(writer, redirectionIpv4, redirectionIpv6, enableIpv6)
        }
    }

    @Throws(IOException::class)
    private fun writeMaterializedHosts(
        writer: HostsFileWriter,
        redirectionIpv4: String,
        redirectionIpv6: String,
        enableIpv6: Boolean,
        snapshot: RootExportSnapshot,
    ) {
        if (snapshot.stageBacked || hostEntryDao.getActiveRuntimeRuleCountNow() > 0) {
            writeMaterializedHostChunks(writer, redirectionIpv4, redirectionIpv6, enableIpv6, snapshot)
            return
        }
        hostEntryDao.getRootHostsFileCursorMaterialized().use { cursor ->
            writeHostsFromCursor(writer, cursor, redirectionIpv4, redirectionIpv6, enableIpv6)
        }
    }

    @Throws(IOException::class)
    private fun writeMaterializedHostChunks(
        writer: HostsFileWriter,
        redirectionIpv4: String,
        redirectionIpv6: String,
        enableIpv6: Boolean,
        snapshot: RootExportSnapshot,
    ) {
        var afterId = 0L
        while (true) {
            openMaterializedHostChunkCursor(
                redirectionIpv4, redirectionIpv6, enableIpv6, afterId, snapshot.stageBacked, snapshot.generation
            ).use { cursor ->
                if (!cursor.moveToFirst()) return
                val rowCount = cursor.getInt(cursor.getColumnIndexOrThrow("row_count"))
                if (rowCount == 0) return
                writer.writeChunk(cursor.getString(cursor.getColumnIndexOrThrow("lines")))
                writer.newLine()
                afterId = cursor.getLong(cursor.getColumnIndexOrThrow("last_id"))
                if (rowCount < HOSTS_FILE_CHUNK_ROWS) return
            }
        }
    }

    private fun openMaterializedHostChunkCursor(
        redirectionIpv4: String,
        redirectionIpv6: String,
        enableIpv6: Boolean,
        afterId: Long,
        stageBacked: Boolean,
        activeGeneration: Int,
    ): Cursor = when {
        stageBacked && enableIpv6 -> hostEntryDao.getRootHostsFileChunkCursorStageMaterializedIpv6(
            redirectionIpv4, redirectionIpv6, LINE_SEPARATOR, afterId, HOSTS_FILE_CHUNK_ROWS, activeGeneration
        )
        stageBacked -> hostEntryDao.getRootHostsFileChunkCursorStageMaterialized(
            redirectionIpv4, LINE_SEPARATOR, afterId, HOSTS_FILE_CHUNK_ROWS, activeGeneration
        )
        enableIpv6 -> hostEntryDao.getRootHostsFileChunkCursorMaterializedIpv6(
            redirectionIpv4, redirectionIpv6, LINE_SEPARATOR, afterId, HOSTS_FILE_CHUNK_ROWS
        )
        else -> hostEntryDao.getRootHostsFileChunkCursorMaterialized(
            redirectionIpv4, LINE_SEPARATOR, afterId, HOSTS_FILE_CHUNK_ROWS
        )
    }

    @Throws(IOException::class)
    private fun writeActiveHosts(
        writer: HostsFileWriter,
        redirectionIpv4: String,
        redirectionIpv6: String,
        enableIpv6: Boolean,
    ) {
        hostEntryDao.getActiveRootHostsFileCursor().use { cursor ->
            writeHostsFromCursor(writer, cursor, redirectionIpv4, redirectionIpv6, enableIpv6)
        }
    }

    private class HostsFileWriter(output: OutputStream) : Closeable {
        private val output = BufferedOutputStream(output, HOSTS_FILE_BUFFER_SIZE)
        private val buffer = ByteArray(HOSTS_FILE_BUFFER_SIZE)
        private var position = 0

        @Throws(IOException::class)
        fun write(value: String?) {
            if (value == null) return
            var index = 0
            while (index < value.length) {
                if (position == buffer.size) flushBuffer()
                val count = minOf(buffer.size - position, value.length - index)
                var copied = 0
                while (copied < count) {
                    val character = value[index + copied]
                    if (character.code > 0x7F) {
                        // Encode the remaining substring together, including any surrogate pairs.
                        position += copied
                        writeUtf8(value.substring(index + copied))
                        return
                    }
                    buffer[position + copied] = character.code.toByte()
                    copied++
                }
                position += copied
                index += copied
            }
        }

        @Throws(IOException::class)
        fun write(value: Char) {
            write(value.code.toByte())
        }

        @Throws(IOException::class)
        fun writeChunk(value: String?) {
            if (value != null) writeUtf8(value)
        }

        @Throws(IOException::class)
        fun newLine() {
            write(LINE_SEPARATOR_BYTES)
        }

        @Throws(IOException::class)
        private fun writeUtf8(value: String) {
            flushBuffer()
            output.write(value.toByteArray(Charsets.UTF_8))
        }

        @Throws(IOException::class)
        fun write(value: ByteArray) {
            var index = 0
            while (index < value.size) {
                if (position == buffer.size) flushBuffer()
                val count = minOf(buffer.size - position, value.size - index)
                value.copyInto(buffer, position, index, index + count)
                position += count
                index += count
            }
        }

        @Throws(IOException::class)
        private fun write(value: Byte) {
            if (position == buffer.size) flushBuffer()
            buffer[position++] = value
        }

        @Throws(IOException::class)
        private fun flushBuffer() {
            if (position > 0) {
                output.write(buffer, 0, position)
                position = 0
            }
        }

        @Throws(IOException::class)
        override fun close() {
            output.use { flushBuffer() }
        }
    }

    /**
     * Revert to the default hosts file.
     *
     * @throws IOException If the hosts file could not be reverted.
     */
    @Throws(IOException::class)
    private fun revertHostFile() {
        try {
            context.openFileOutput(DEFAULT_HOSTS_FILENAME, MODE_PRIVATE).use { output ->
                val localhost = "$LOCALHOST_IPV4 $LOCALHOST_HOSTNAME$LINE_SEPARATOR" +
                    "$LOCALHOST_IPV6 $LOCALHOST_HOSTNAME$LINE_SEPARATOR"
                output.write(localhost.toByteArray(Charsets.UTF_8))
                copyHostsFile(DEFAULT_HOSTS_FILENAME)
                context.deleteFile(DEFAULT_HOSTS_FILENAME)
            }
        } catch (exception: Exception) {
            throw IOException("Unable to revert hosts file.", exception)
        }
    }

    /** Copy a file from AdAway's private storage to the hosts file target using root commands. */
    @Throws(HostErrorException::class, CommandException::class)
    private fun copyHostsFile(source: String) {
        val privateFile = context.filesDir.absolutePath + File.separator + source
        val target = ANDROID_SYSTEM_ETC_HOSTS
        val targetFile = File(target)
        val size = File(privateFile).length()
        Timber.i("Size of hosts file: %s.", size)
        if (!hasEnoughSpaceOnPartition(targetFile, size)) {
            throw HostErrorException(NOT_ENOUGH_SPACE)
        }

        val writable = ShellUtils.isWritable(targetFile)
        try {
            if (!writable) {
                Timber.i("Remounting for RW…")
                if (!ShellUtils.remountPartition(targetFile, READ_WRITE)) {
                    throw CommandException("Failed to remount hosts file partition as read-write.")
                }
            }
            val result = Shell.cmd(ShellUtils.hostsCopyCommand(privateFile, target)).exec()
            if (!result.isSuccess) {
                throw CommandException("Failed to copy hosts file: ${mergeAllLines(result.err)}")
            }
        } finally {
            if (!writable) ShellUtils.remountPartition(targetFile, READ_ONLY)
        }
    }

    /**
     * Check if there is enough space on the partition containing [target].
     *
     * @param target Path where the file will be placed.
     * @param size Size of the file to put on the partition.
     * @return `true` if the file fits or free space is unknown.
     */
    private fun hasEnoughSpaceOnPartition(target: File, size: Long): Boolean {
        val freeSpace = target.freeSpace
        return freeSpace == 0L || freeSpace > size
    }

    companion object {
        private const val HEADER1 = "# This hosts file has been generated by AdAway on: "
        private const val HEADER2 =
            "# Please do not modify it directly, it will be overwritten when AdAway is applied again."
        private const val HEADER_SOURCES = "# This file is generated from the following sources:"
        private const val HOSTS_FILE_BUFFER_SIZE = 1024 * 1024
        private const val HOSTS_FILE_CHUNK_ROWS = 8192
        private val LINE_SEPARATOR_BYTES = LINE_SEPARATOR.toByteArray(Charsets.UTF_8)

        // Reopening MODE_PRIVATE truncates a superseded attempt. Never install a partial
        // export if selection keeps changing, and never pin the database writer during I/O.
        internal fun writeStableExport(dao: HostEntryDao, write: (RootExportSnapshot) -> Unit) {
            repeat(2) {
                val snapshot = dao.getRootExportSnapshot()
                write(snapshot)
                if (snapshot == dao.getRootExportSnapshot()) return
            }
            throw IOException("Hosts selection changed during export")
        }

        // The system hosts file is public. Even the label can be a private subscription URL.
        @JvmStatic
        @JvmName("sourceHeader")
        internal fun sourceHeader(source: HostsSource): String = "# - ${source.id}"

        @JvmStatic
        @Throws(IOException::class)
        private fun writeHostsFromCursor(
            writer: HostsFileWriter,
            cursor: Cursor,
            redirectionIpv4: String,
            redirectionIpv6: String,
            enableIpv6: Boolean,
        ) {
            val redirectionIpv4Prefix = createRedirectionPrefix(redirectionIpv4)
            val redirectionIpv6Prefix = createRedirectionPrefix(redirectionIpv6)
            val hostColumn = cursor.getColumnIndexOrThrow("host")
            val typeColumn = cursor.getColumnIndexOrThrow("type")
            val redirectionColumn = cursor.getColumnIndexOrThrow("redirection")
            while (cursor.moveToNext()) {
                val hostname = cursor.getString(hostColumn)
                if (cursor.getInt(typeColumn) == REDIRECTED.value) {
                    writeHostLine(writer, cursor.getString(redirectionColumn), hostname)
                    continue
                }
                writeHostLine(writer, redirectionIpv4Prefix, hostname)
                if (enableIpv6) writeHostLine(writer, redirectionIpv6Prefix, hostname)
            }
        }

        private fun createRedirectionPrefix(redirection: String): ByteArray =
            "$redirection ".toByteArray(Charsets.UTF_8)

        @Throws(IOException::class)
        private fun writeHostLine(writer: HostsFileWriter, redirectionPrefix: ByteArray, hostname: String?) {
            writer.write(redirectionPrefix)
            writer.write(hostname)
            writer.newLine()
        }

        @Throws(IOException::class)
        private fun writeHostLine(writer: HostsFileWriter, redirection: String?, hostname: String?) {
            writer.write(redirection)
            writer.write(' ')
            writer.write(hostname)
            writer.newLine()
        }
    }
}
