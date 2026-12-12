package org.adaway.model.git

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.ZonedDateTime

/** Only the HTTP transport is replaced; requests and provider-specific parsers are real. */
class GitMetadataResponseTest {
    private val date = ZonedDateTime.parse("2026-10-03T12:34:56+03:00")
    private lateinit var respond: (Request) -> Response
    private val client = OkHttpClient.Builder().addInterceptor { respond(it.request()) }.build()

    private val github = object : GitHubHostsSource(
        "https://raw.githubusercontent.com/user/repo/refs/tags/v1/a%26b/hosts?token=private",
    ) {
        override fun getLastUpdateFromApi(commitApiUrl: String) = getLastUpdateFromApi(commitApiUrl, client)
    }
    private val gitlab = object : GitLabHostsSource("https://gitlab.com/group/repo/-/raw/main/hosts") {
        override fun getLastUpdateFromApi(commitApiUrl: String) = getLastUpdateFromApi(commitApiUrl, client)
    }
    private val gist = object : GistHostsSource("https://gist.githubusercontent.com/user/abc123/raw/hosts") {
        override fun getLastUpdateFromApi(commitApiUrl: String) = getLastUpdateFromApi(commitApiUrl, client)
    }

    @Test
    fun githubRequestsOnlyCommitMetadataAndUsesFirstValidCommitterDate() {
        respond = { request ->
            assertEquals("GET", request.method)
            assertEquals("https", request.url.scheme)
            assertEquals("api.github.com", request.url.host)
            assertEquals("/repos/user/repo/commits", request.url.encodedPath)
            assertEquals(3, request.url.querySize)
            assertEquals("1", request.url.queryParameter("per_page"))
            assertEquals("refs/tags/v1", request.url.queryParameter("sha"))
            assertEquals("a&b/hosts", request.url.queryParameter("path"))
            assertNull(request.header("Authorization"))
            assertNull(request.header("Proxy-Authorization"))
            assertNull(request.header("Cookie"))
            response(request, """[
                {"commit":{"author":{"date":"2025-01-01T00:00:00Z"},"committer":{"date":"bad"}}},
                {"commit":{"committer":{"date":"$date"}}},
                null
            ]""")
        }
        assertEquals(date, github.getLastUpdate())
    }

    @Test
    fun gitlabSkipsInvalidDatesButStopsAtFirstValidCommittedDate() {
        respond = { response(it, """[
            {"committed_date":"invalid"},
            {"committed_date":"$date"},
            {"committed_date":"2026-12-01T00:00:00Z"}
        ]""") }
        assertEquals(date, gitlab.getLastUpdate())
    }

    @Test
    fun malformedCommitStructureDoesNotFallThroughToALaterDate() {
        respond = { response(it, """[{"commit":{}},{"commit":{"committer":{"date":"$date"}}}]""") }
        assertNull(github.getLastUpdate())
        respond = { response(it, """[{},{"committed_date":"$date"}]""") }
        assertNull(gitlab.getLastUpdate())
    }

    @Test
    fun emptyInvalidOrNullMetadataIsUnavailable() {
        for (body in listOf("", "not json", "null", "[]", "[null]", "{}", """{"updated_at":null}""")) {
            respond = { response(it, body) }
            assertNull(body, github.getLastUpdate())
            assertNull(body, gitlab.getLastUpdate())
            assertNull(body, gist.getLastUpdate())
        }
        respond = { response(it, """{"updated_at":"not a date"}""") }
        assertNull(gist.getLastUpdate())
    }

    @Test
    fun httpAndTransportFailuresDoNotReturnAPreviousDate() {
        val body = """{"updated_at":"$date"}"""
        respond = { response(it, body) }
        assertEquals(date, gist.getLastUpdate())
        respond = { response(it, body, 403) }
        assertNull(gist.getLastUpdate())
        for (error in listOf(UnknownHostException(), SocketTimeoutException(), IOException())) {
            respond = { throw error }
            assertNull(gist.getLastUpdate())
        }
    }

    @Test
    fun metadataDiagnosticsNeverIncludeProviderDetailsOrExceptionText() {
        val captured = StringBuffer()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                captured.append(message).append(t)
            }
        }
        Timber.plant(tree)
        try {
            for (error in listOf(UnknownHostException("private-host"), SocketTimeoutException("private-url"),
                IOException("private-file"))) {
                respond = { throw error }
                assertNull(gist.getLastUpdate())
            }
            for (body in listOf("""{"updated_at":"private-date"}""", """{"file":"private-document"}""")) {
                respond = { response(it, body) }
                assertNull(gist.getLastUpdate())
            }
        } finally {
            Timber.uproot(tree)
        }
        assertTrue(captured.isNotEmpty())
        assertFalse(captured.contains("private-"))
    }

    private fun response(request: Request, json: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fixture")
            .body(json.toResponseBody())
            .build()
}
