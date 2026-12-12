package org.adaway.model.git

import java.net.MalformedURLException
import java.time.ZonedDateTime

/**
 * Looks up update information for Git-hosted hosts files.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
abstract class GitHostsSource {
    /** Returns the last update date, or null when it could not be retrieved. */
    abstract fun getLastUpdate(): ZonedDateTime?

    companion object {
        private const val GITHUB_REPO_URL = "https://raw.githubusercontent.com/"
        private const val GITHUB_GIST_URL = "https://gist.githubusercontent.com/"
        private const val GITLAB_URL = "https://gitlab.com/"

        @JvmStatic
        fun isHostedOnGit(url: String): Boolean =
            url.startsWith(GITHUB_REPO_URL) ||
                url.startsWith(GITHUB_GIST_URL) ||
                url.startsWith(GITLAB_URL)

        @JvmStatic
        @Throws(MalformedURLException::class)
        fun getSource(url: String): GitHostsSource = when {
            url.startsWith(GITHUB_REPO_URL) -> GitHubHostsSource(url)
            url.startsWith(GITHUB_GIST_URL) -> GistHostsSource(url)
            url.startsWith(GITLAB_URL) -> GitLabHostsSource(url)
            else -> throw MalformedURLException("URL is not a supported Git hosting URL")
        }
    }
}
