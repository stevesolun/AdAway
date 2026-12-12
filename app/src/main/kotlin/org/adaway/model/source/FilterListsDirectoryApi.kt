package org.adaway.model.source

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.adaway.util.MetadataBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** Minimal client for the FilterLists Directory API: https://api.filterlists.com/index.html */
class FilterListsDirectoryApi(private val httpClient: OkHttpClient) {
    class ListSummary(
        @JvmField val id: Int,
        @JvmField val name: String?,
        @JvmField val description: String?,
        @JvmField val syntaxIds: IntArray?,
        @JvmField val tagIds: IntArray?,
        @JvmField val languageIds: IntArray?,
    )

    class Syntax(@JvmField val id: Int, @JvmField val name: String)

    class Tag(
        @JvmField val id: Int,
        @JvmField val name: String,
        @JvmField val description: String?,
    )

    class Language(
        @JvmField val id: Int,
        @JvmField val name: String,
        @JvmField val iso6391: String,
    )

    class ViewUrl(
        @JvmField val segmentNumber: Int,
        @JvmField val primariness: Int,
        @JvmField val url: String?,
    )

    class ListDetails(
        @JvmField val id: Int,
        @JvmField val name: String?,
        @JvmField val description: String?,
        @JvmField val syntaxIds: IntArray?,
        @JvmField val viewUrls: List<ViewUrl>,
    ) {
        /** Keep the first usable raw list when several URLs share the highest priority. */
        fun pickBestDownloadUrl(): String? {
            var best: ViewUrl? = null
            for (candidate in viewUrls) {
                if (!FilterListCompatibility.isUsableDownloadUrl(candidate.url)) continue
                if (best == null || candidate.primariness > best.primariness) best = candidate
            }
            return best?.url?.trim { it <= ' ' }
        }
    }

    @Throws(IOException::class)
    fun getLists(): List<ListSummary> = parseListsJson(getListsJson())

    @Throws(IOException::class)
    fun getSyntaxNames(): Map<Int, String> = parseSyntaxNamesJson(getSyntaxesJson())

    @Throws(IOException::class)
    fun getListsJson(): String = getJson("$BASE_URL/lists", MetadataBody.DIRECTORY_CATALOG_BYTES)

    @Throws(IOException::class)
    fun getSyntaxesJson(): String = getJson("$BASE_URL/syntaxes", MetadataBody.DETAIL_BYTES)

    @Throws(IOException::class)
    fun getTagsJson(): String = getJson("$BASE_URL/tags", MetadataBody.DETAIL_BYTES)

    @Throws(IOException::class)
    fun getLanguagesJson(): String = getJson("$BASE_URL/languages", MetadataBody.DETAIL_BYTES)

    @Throws(IOException::class)
    fun getListDetails(id: Int): ListDetails {
        val body = getJson("$BASE_URL/lists/$id", MetadataBody.DETAIL_BYTES)
        return parseJson("/lists/{id}") {
            val details = JSONObject(body)
            val urls = details.optJSONArray("viewUrls")
            val viewUrls = ArrayList<ViewUrl>(urls?.length() ?: 0)
            if (urls != null) {
                for (i in 0 until urls.length()) {
                    val view = urls.getJSONObject(i)
                    viewUrls.add(
                        ViewUrl(
                            view.optInt("segmentNumber", 0),
                            view.optInt("primariness", 0),
                            view.optionalString("url"),
                        )
                    )
                }
            }
            ListDetails(
                id, details.optString("name", ""), details.optionalString("description"),
                details.ids("syntaxIds"), viewUrls,
            )
        }
    }

    @Throws(IOException::class)
    private fun getJson(url: String, limit: Int): String {
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            val body: ResponseBody? = response.body
            if (!response.isSuccessful || body == null) {
                throw IOException("HTTP ${response.code} fetching $url")
            }
            return MetadataBody.read(body, limit)
        }
    }

    companion object {
        private const val BASE_URL = "https://api.filterlists.com"

        @JvmStatic
        @Throws(IOException::class)
        fun parseListsJson(body: String): List<ListSummary> = parseJson("/lists") {
            val lists = JSONArray(body)
            List(lists.length()) { i ->
                val list = lists.getJSONObject(i)
                ListSummary(
                    list.getInt("id"), list.optString("name", ""), list.optionalString("description"),
                    list.ids("syntaxIds"), list.ids("tagIds"), list.ids("languageIds"),
                )
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun parseSyntaxNamesJson(body: String): Map<Int, String> = parseJson("/syntaxes") {
            val syntaxes = JSONArray(body)
            val names = HashMap<Int, String>()
            for (i in 0 until syntaxes.length()) {
                val syntax = syntaxes.getJSONObject(i)
                names[syntax.getInt("id")] = syntax.optString("name", "")
            }
            names
        }

        @JvmStatic
        @Throws(IOException::class)
        fun parseTagsJson(body: String): List<Tag> = parseJson("/tags") {
            val tags = JSONArray(body)
            List(tags.length()) { i ->
                val tag = tags.getJSONObject(i)
                Tag(tag.getInt("id"), tag.optString("name", ""), tag.optionalString("description"))
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun parseLanguagesJson(body: String): List<Language> = parseJson("/languages") {
            val languages = JSONArray(body)
            List(languages.length()) { i ->
                val language = languages.getJSONObject(i)
                Language(
                    language.getInt("id"), language.optString("name", ""), language.optString("iso6391", ""),
                )
            }
        }

        private inline fun <T> parseJson(path: String, parse: () -> T): T = try {
            parse()
        } catch (e: JSONException) {
            throw IOException("Failed to parse FilterLists $path JSON", e)
        }

        private fun JSONObject.optionalString(key: String): String? =
            if (isNull(key)) null else optString(key)

        private fun JSONObject.ids(key: String): IntArray {
            val ids = optJSONArray(key) ?: return IntArray(0)
            return IntArray(ids.length()) { ids.optInt(it) }
        }
    }
}
