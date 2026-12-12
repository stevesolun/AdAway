package org.adaway.model.git

import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.MalformedURLException
import java.time.ZonedDateTime

class GitHostsSourceContractTest {
    @Test
    fun detectionRequiresTheExactHttpsPrefix() {
        for (url in listOf(
            "http://raw.githubusercontent.com/user/repo/main/hosts",
            "https://raw.githubusercontent.com.example.test/user/repo/main/hosts",
            "https://gitlab.com@example.test/group/repo/raw/main/hosts",
            "https://gitlab.com:443/group/repo/raw/main/hosts",
        )) {
            assertFalse(url, GitHostsSource.isHostedOnGit(url))
            assertThrows(url, MalformedURLException::class.java) { GitHostsSource.getSource(url) }
        }
    }

    @Test
    fun recognizedHostsWithBrokenPathsThrowMalformedUrl() {
        for (url in listOf(
            "https://raw.githubusercontent.com/user/repo/main",
            "https://raw.githubusercontent.com/user/repo//hosts",
            "https://gist.githubusercontent.com//id/raw/hosts",
            "https://gist.githubusercontent.com/user//raw/hosts",
            "https://gitlab.com/group/repo/-",
            "https://gitlab.com/group/repo/-/raw/main",
            "https://gitlab.com/group/repo/-/blob/main/hosts",
            "https://gitlab.com/group/repo/raw/main/",
        )) {
            assertTrue(url, GitHostsSource.isHostedOnGit(url))
            assertThrows(url, MalformedURLException::class.java) { GitHostsSource.getSource(url) }
        }
    }

    @Test
    fun productionClientKeepsRedirectsUnderPolicyAndRejectsInsecureMetadata() {
        var checkedClient = false
        val source = object : GitHostsJsonApiSource() {
            override fun getCommitApiUrl() = "http://metadata.test/commits"

            override fun getLastUpdateFromApi(commitApiUrl: String, client: OkHttpClient): ZonedDateTime? {
                checkedClient = true
                assertFalse(client.followRedirects)
                assertFalse(client.followSslRedirects)
                val guarded = client.newBuilder().addInterceptor {
                    throw AssertionError("Insecure request reached the transport")
                }.build()
                return super.getLastUpdateFromApi(commitApiUrl, guarded)
            }

            override fun parseJsonBody(body: String): Nothing = error("Unexpected response")
        }
        assertNull(source.getLastUpdate())
        assertTrue(checkedClient)
    }
}
