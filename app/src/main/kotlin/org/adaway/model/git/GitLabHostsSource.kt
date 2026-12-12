package org.adaway.model.git

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import java.net.MalformedURLException
import java.time.ZonedDateTime

/**
 * Retrieves update information for a file in a GitLab project.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class GitLabHostsSource @Throws(MalformedURLException::class) internal constructor(
    url: String,
) : GitHostsJsonApiSource() {
    private val project: String
    private val ref: String
    private val path: String

    init {
        val pathParts = url.toHttpUrlOrNull()?.pathSegments.orEmpty()
        // Both group/project/-/raw/ref/file and the older group/project/raw/ref/file are valid.
        val separator = pathParts.indexOf("-")
        val rawIndex = if (separator < 0) pathParts.indexOf("raw") else separator + 1
        val projectEnd = if (separator < 0) rawIndex else separator
        if (projectEnd < 2 || rawIndex + 2 >= pathParts.size ||
            pathParts[rawIndex] != "raw" || "" in pathParts
        ) {
            throw MalformedURLException("The GitLab user content URL $url is not valid.")
        }
        project = pathParts.subList(0, projectEnd).joinToString("/")
        ref = pathParts[rawIndex + 1]
        path = pathParts.subList(rawIndex + 2, pathParts.size).joinToString("/")
    }

    override fun getCommitApiUrl(): String = HttpUrl.Builder()
        .scheme("https")
        .host("gitlab.com")
        .addPathSegments("api/v4/projects")
        .addPathSegment(project)
        .addPathSegments("repository/commits")
        .addQueryParameter("path", path)
        .addQueryParameter("ref_name", ref)
        .build()
        .toString()

    @Throws(JSONException::class)
    override fun parseJsonBody(body: String): ZonedDateTime? {
        val commits = JSONArray(body)
        for (i in 0 until commits.length()) {
            val date = commits.getJSONObject(i).getString("committed_date")
            parseCommitDate(date)?.let { return it }
        }
        return null
    }
}
