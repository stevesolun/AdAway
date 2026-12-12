package org.adaway.model.git

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import java.net.MalformedURLException
import java.time.ZonedDateTime

/**
 * Retrieves update information for a file in a GitHub repository.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal open class GitHubHostsSource @Throws(MalformedURLException::class) constructor(
    url: String,
) : GitHostsJsonApiSource() {
    private val owner: String
    private val repo: String
    private val ref: String
    private val blobPath: String

    init {
        val pathParts = url.toHttpUrlOrNull()?.pathSegments
        if (pathParts == null || pathParts.size < 4 || "" in pathParts) {
            throw MalformedURLException("The GitHub user content URL $url is not valid.")
        }
        owner = pathParts[0]
        repo = pathParts[1]
        val explicitRef = pathParts.size >= 6 && pathParts[2] == "refs" &&
            (pathParts[3] == "heads" || pathParts[3] == "tags")
        val pathStart = if (explicitRef) 5 else 3
        ref = pathParts.subList(2, pathStart).joinToString("/")
        blobPath = pathParts.subList(pathStart, pathParts.size).joinToString("/")
    }

    override fun getCommitApiUrl(): String = HttpUrl.Builder()
        .scheme("https")
        .host("api.github.com")
        .addPathSegment("repos")
        .addPathSegment(owner)
        .addPathSegment(repo)
        .addPathSegment("commits")
        .addQueryParameter("per_page", "1")
        .addQueryParameter("sha", ref)
        .addQueryParameter("path", blobPath)
        .build()
        .toString()

    @Throws(JSONException::class)
    override fun parseJsonBody(body: String): ZonedDateTime? {
        val commits = JSONArray(body)
        for (i in 0 until commits.length()) {
            val date = commits.getJSONObject(i).getJSONObject("commit")
                .getJSONObject("committer").getString("date")
            parseCommitDate(date)?.let { return it }
        }
        return null
    }
}
