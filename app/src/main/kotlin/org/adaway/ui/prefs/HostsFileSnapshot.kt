package org.adaway.ui.prefs

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** A bounded, in-memory preview; never an editable copy of the system file. */
class HostsFileSnapshot private constructor(
    @JvmField val mText: String,
    @JvmField val mTruncated: Boolean,
) {
    companion object {
        const val MAX_BYTES = 64 * 1024

        /** Takes ownership of the input, including when reading fails or is cancelled. */
        @JvmStatic
        @Throws(IOException::class)
        fun read(source: InputStream): HostsFileSnapshot = source.use { input ->
            val bytes = ByteArray(MAX_BYTES + 1)
            var count = 0
            while (count < bytes.size) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Hosts preview cancelled.")
                }
                val read = input.read(bytes, count, minOf(8192, bytes.size - count))
                if (read == -1) break
                if (read == 0) throw IOException("Hosts preview read made no progress.")
                count += read
            }
            HostsFileSnapshot(
                String(bytes, 0, minOf(count, MAX_BYTES), Charsets.UTF_8),
                count > MAX_BYTES,
            )
        }
    }
}
