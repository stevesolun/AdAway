package org.adaway.model.git

import org.json.JSONException
import org.json.JSONObject
import java.net.MalformedURLException
import java.net.URL
import java.time.ZonedDateTime

/**
 * Retrieves update information for a GitHub gist.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal open class GistHostsSource @Throws(MalformedURLException::class) constructor(
    url: String,
) : GitHostsJsonApiSource() {
    private val gistIdentifier: String

    init {
        val pathParts = URL(url).path.split('/', limit = 4)
        if (pathParts.size < 3 || pathParts[1].isEmpty() || pathParts[2].isEmpty()) {
            throw MalformedURLException("The GitHub gist URL $url is not valid.")
        }
        gistIdentifier = pathParts[2]
    }

    override fun getCommitApiUrl(): String = "https://api.github.com/gists/$gistIdentifier"

    @Throws(JSONException::class)
    override fun parseJsonBody(body: String): ZonedDateTime? =
        parseCommitDate(JSONObject(body).getString("updated_at"))
}
