package org.adaway.model.update

import org.json.JSONArray
import java.time.Instant
import java.time.format.DateTimeParseException

/** Locates signed manifests; release metadata itself is not trusted update authorization. */
internal class ReleaseManifestSource(
    @JvmField val url: String,
    @JvmField val channel: String,
) {
    companion object {
        const val STABLE_URL =
            "https://github.com/stevesolun/AdAway/releases/latest/download/manifest.json"
        const val RELEASES_URL =
            "https://api.github.com/repos/stevesolun/AdAway/releases?per_page=20"
        private const val DOWNLOAD_PREFIX =
            "https://github.com/stevesolun/AdAway/releases/download/"
        private val TAG = Regex("v[0-9][0-9A-Za-z.+_-]*")

        @JvmStatic
        fun latest(releases: JSONArray, includeBeta: Boolean): ReleaseManifestSource? {
            var latest: ReleaseManifestSource? = null
            var latestPublished = Instant.MIN
            for (i in 0 until releases.length()) {
                val release = releases.optJSONObject(i) ?: continue
                if (release.optBoolean("draft", true)) continue
                val beta = release.optBoolean("prerelease", true)
                if (beta && !includeBeta) continue

                val tag = release.optString("tag_name", "")
                if (!TAG.matches(tag)) continue
                val published = try {
                    Instant.parse(release.optString("published_at", ""))
                } catch (_: DateTimeParseException) {
                    continue
                }
                if (!published.isAfter(latestPublished)) continue
                val assets = release.optJSONArray("assets") ?: continue
                val expectedUrl = "$DOWNLOAD_PREFIX$tag/manifest.json"
                for (j in 0 until assets.length()) {
                    val asset = assets.optJSONObject(j) ?: continue
                    if (asset.optString("name") == "manifest.json" &&
                        asset.optString("browser_download_url") == expectedUrl
                    ) {
                        latest = ReleaseManifestSource(expectedUrl, if (beta) "beta" else "stable")
                        latestPublished = published
                        break
                    }
                }
            }
            return latest
        }
    }
}
