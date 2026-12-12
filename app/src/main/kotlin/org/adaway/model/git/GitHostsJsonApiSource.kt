package org.adaway.model.git

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.adaway.util.MetadataBody
import org.adaway.util.SourceHttpPolicy
import org.json.JSONException
import timber.log.Timber
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException

/**
 * Retrieves update information from a Git hosting provider's JSON API.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
abstract class GitHostsJsonApiSource : GitHostsSource() {
    override fun getLastUpdate(): ZonedDateTime? = getLastUpdateFromApi(getCommitApiUrl())

    protected abstract fun getCommitApiUrl(): String

    protected open fun getLastUpdateFromApi(commitApiUrl: String): ZonedDateTime? {
        val client = SourceHttpPolicy.newClientBuilder().build()
        return getLastUpdateFromApi(commitApiUrl, client)
    }

    protected open fun getLastUpdateFromApi(commitApiUrl: String, client: OkHttpClient): ZonedDateTime? {
        val request = Request.Builder().url(commitApiUrl).build()
        try {
            client.newCall(request).execute().use { response ->
                val body: ResponseBody? = response.body
                if (response.isSuccessful && body != null) {
                    return parseJsonBody(MetadataBody.read(body, MetadataBody.DETAIL_BYTES))
                }
            }
        } catch (exception: IOException) {
            // Provider errors may include private URL paths, query strings or response text.
            Timber.i("Unable to reach commit API: %s", exception.javaClass.simpleName)
        } catch (_: JSONException) {
            Timber.w("Invalid commit metadata.")
        }
        return null
    }

    @Throws(JSONException::class)
    protected abstract fun parseJsonBody(body: String): ZonedDateTime?

    protected fun parseCommitDate(dateString: String): ZonedDateTime? = try {
        ZonedDateTime.parse(dateString)
    } catch (_: DateTimeParseException) {
        Timber.w("Invalid commit date.")
        null
    }
}
