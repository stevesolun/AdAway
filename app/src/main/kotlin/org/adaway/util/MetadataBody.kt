package org.adaway.util

import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import java.io.IOException

/** Bounds the decoded HTTP entity before handing any text to a JSON parser or cache. */
object MetadataBody {
    const val DETAIL_BYTES = 1024 * 1024
    const val DIRECTORY_CATALOG_BYTES = 8 * 1024 * 1024

    /** Caller owns the response. Content-Length can be absent, including after transparent gzip. */
    @JvmStatic
    @Throws(IOException::class)
    fun read(body: ResponseBody, limit: Int): String {
        val declared = body.contentLength()
        if (declared > limit) throw IOException("Metadata exceeds $limit bytes")

        val source = body.source()
        // Stop at this threshold or EOF; never read an unbounded stream as a string.
        if (source.request(limit.toLong() + 1)) throw IOException("Metadata exceeds $limit bytes")
        val buffer = source.buffer
        val size = buffer.size
        if (declared >= 0 && size != declared) {
            throw IOException("Metadata length differs from Content-Length")
        }
        // Preserve OkHttp's charset and BOM handling on the complete bounded buffer.
        return buffer.asResponseBody(body.contentType(), size).string()
    }
}
