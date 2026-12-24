package com.adampodcast.app.data

import com.adampodcast.app.model.FundingInfo
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PodcastRobotMcpClient(
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    private val nextId = AtomicInteger(1)
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun callTool(name: String, arguments: JSONObject = JSONObject()): JSONObject =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", nextId.getAndIncrement())
                put("method", "tools/call")
                put("params", JSONObject().apply {
                    put("name", name)
                    put("arguments", arguments)
                })
            }

            val req = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(jsonType))
                .header("Accept", "application/json, text/event-stream")
                .header("User-Agent", "EagerDiscoveryAndroid/1.0")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw RuntimeException("Podcast Robot MCP HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val root = JSONObject(body)
                if (root.has("error")) {
                    throw RuntimeException("MCP error: ${root.getJSONObject("error").optString("message")}")
                }
                val result = root.getJSONObject("result")
                if (result.optBoolean("isError", false)) {
                    throw RuntimeException("MCP tool $name returned an error")
                }
                if (result.has("structuredContent")) {
                    result.getJSONObject("structuredContent")
                } else {
                    val content = result.optJSONArray("content")
                    if (content != null && content.length() > 0) {
                        JSONObject(content.getJSONObject(0).optString("text", "{}"))
                    } else {
                        JSONObject()
                    }
                }
            }
        }

    suspend fun searchPodcasts(query: String, maxResults: Int = 8): List<PodcastShow> {
        val args = JSONObject().apply {
            put("query", query)
            put("mode", "term")
            put("max_results", maxResults)
        }
        val sc = callTool("search_podcasts", args)
        val arr = sc.optJSONArray("feeds") ?: return emptyList()
        return parseShows(arr)
    }

    suspend fun trending(language: String = "en", maxResults: Int = 8): List<PodcastShow> {
        val args = JSONObject().apply {
            put("language", language)
            put("max_results", maxResults)
        }
        val sc = callTool("trending", args)
        val arr = sc.optJSONArray("feeds") ?: return emptyList()
        return parseShows(arr)
    }

    suspend fun getEpisodes(feedId: Long, show: PodcastShow, maxResults: Int = 5): List<PodcastEpisode> {
        val args = JSONObject().apply {
            put("feed", feedId.toString())
            put("max_results", maxResults)
        }
        val sc = callTool("get_episodes", args)
        val arr = sc.optJSONArray("episodes") ?: return emptyList()
        val out = ArrayList<PodcastEpisode>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val audioUrl = obj.optString("audioUrl", "").trim()
            if (audioUrl.isEmpty()) continue
            out.add(
                PodcastEpisode(
                    episodeId = obj.optLong("episodeId", 0L),
                    guid = obj.optString("guid", ""),
                    feedId = feedId,
                    showTitle = show.title,
                    showAuthor = show.author,
                    showImageUrl = show.imageUrl,
                    title = obj.optString("title", "Untitled Episode"),
                    description = obj.optString("description", ""),
                    publishedIso = obj.optString("published", ""),
                    durationSec = obj.optInt("durationSec", 0),
                    audioUrl = audioUrl,
                    audioType = obj.optString("audioType", "audio/mpeg"),
                    audioLength = obj.optLong("audioLength", 0L),
                    imageUrl = obj.optString("image", "").ifBlank { show.imageUrl },
                    link = obj.optString("link", "").ifBlank { show.link },
                    funding = show.funding,
                    hasValue = obj.has("value") && !obj.isNull("value")
                )
            )
        }
        return out
    }

    suspend fun fetchFeedFunding(feedId: Long): FundingInfo? {
        return try {
            val args = JSONObject().apply {
                put("feed", feedId.toString())
                put("max_items", 1)
            }
            val sc = callTool("feed_tags", args)
            val arr = sc.optJSONArray("funding")
            if (arr != null && arr.length() > 0) {
                parseFunding(arr.optJSONObject(0))
            } else {
                parseFunding(sc.optJSONObject("funding"))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseShows(arr: JSONArray): List<PodcastShow> {
        val out = ArrayList<PodcastShow>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val fid = obj.optLong("feedId", 0L)
            if (fid <= 0L) continue
            if (obj.has("duplicateOf") && !obj.isNull("duplicateOf")) continue
            val medium = obj.optString("medium", "podcast").lowercase()
            if (medium.isNotEmpty() && medium != "podcast") continue
            val cats = mutableListOf<String>()
            val cArr = obj.optJSONArray("categories")
            if (cArr != null) {
                for (j in 0 until cArr.length()) {
                    val c = cArr.optString(j, "").trim()
                    if (c.isNotEmpty()) cats.add(c)
                }
            }
            out.add(
                PodcastShow(
                    feedId = fid,
                    podcastGuid = obj.optString("podcastGuid", ""),
                    title = obj.optString("title", "Feed $fid"),
                    author = obj.optString("author", ""),
                    feedUrl = obj.optString("feedUrl", ""),
                    link = obj.optString("link", ""),
                    description = obj.optString("description", ""),
                    imageUrl = obj.optString("image", ""),
                    language = obj.optString("language", "en").lowercase(),
                    categories = cats,
                    popularity = obj.optInt("popularity", 0),
                    funding = parseFunding(obj.optJSONObject("funding")),
                    hasValue = obj.optBoolean("value4value", false) || (obj.has("value") && !obj.isNull("value"))
                )
            )
        }
        return out
    }

    private fun parseFunding(obj: JSONObject?): FundingInfo? {
        if (obj == null) return null
        val url = obj.optString("url", "").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val msg = obj.optString("message", obj.optString("text", "")).trim()
        return FundingInfo(url = url, message = msg)
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://podcastindexrobot.com/mcp"
    }
}
