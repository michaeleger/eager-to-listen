package com.adampodcast.app.data

import android.content.Context
import com.adampodcast.app.engine.RecommendationEngine
import com.adampodcast.app.model.CatalogData
import com.adampodcast.app.model.FeedbackState
import com.adampodcast.app.model.FeedbackVote
import com.adampodcast.app.model.FundingInfo
import com.adampodcast.app.model.LearnedWeights
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import com.adampodcast.app.model.UserPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LocalStore(private val context: Context) {
    private val prefsFile = File(context.filesDir, "preferences.json")
    private val feedbackFile = File(context.filesDir, "feedback.json")
    private val subsFile = File(context.filesDir, "subscriptions.json")
    private val customCatalogFile = File(context.filesDir, "custom_catalog.json")
    val recommendationsXmlFile = File(context.filesDir, "recommendations.xml")

    fun loadBundledCatalog(): CatalogData {
        val raw = context.assets.open("catalog.json").bufferedReader().use { it.readText() }
        val base = parseCatalogJson(JSONObject(raw))
        val custom = if (customCatalogFile.exists()) {
            runCatching { parseCatalogJson(JSONObject(customCatalogFile.readText())) }.getOrNull()
        } else {
            null
        }
        if (custom == null) return base

        val showMap = LinkedHashMap<Long, PodcastShow>()
        base.shows.forEach { showMap[it.feedId] = it }
        custom.shows.forEach { showMap[it.feedId] = it }

        val epMap = LinkedHashMap<Long, PodcastEpisode>()
        base.episodes.forEach { epMap[it.episodeId] = it }
        custom.episodes.forEach { epMap[it.episodeId] = it }

        return CatalogData(
            shows = showMap.values.toList(),
            episodes = epMap.values.toList(),
            podrollEdges = base.podrollEdges + custom.podrollEdges,
            sourceName = base.sourceName
        )
    }

    fun saveCustomCatalog(shows: List<PodcastShow>, episodes: List<PodcastEpisode>) {
        val root = JSONObject().apply {
            put("shows", JSONArray().apply {
                shows.forEach { put(showToJson(it)) }
            })
            put("episodes", JSONArray().apply {
                episodes.forEach { put(episodeToJson(it)) }
            })
        }
        customCatalogFile.writeText(root.toString(2))
    }

    fun loadPreferences(): UserPreferences {
        val text = if (prefsFile.exists()) {
            prefsFile.readText()
        } else {
            runCatching { context.assets.open("preferences.json").bufferedReader().use { it.readText() } }
                .getOrNull() ?: return UserPreferences()
        }
        return runCatching {
            val obj = JSONObject(text)
            UserPreferences(
                userName = obj.optString("userName", "Adam / Michael"),
                topics = jsonArrayToStrings(obj.optJSONArray("topics")),
                preferredCategories = jsonArrayToStrings(obj.optJSONArray("preferredCategories")),
                seedFeedIds = jsonArrayToLongs(obj.optJSONArray("seedFeedIds")),
                language = obj.optString("language", "en"),
                preferFunding = obj.optBoolean("preferFunding", true),
                preferV4v = obj.optBoolean("preferV4v", true),
                maxRecommendations = obj.optInt("maxRecommendations", 25),
                maxPerShow = obj.optInt("maxPerShow", 2),
                hideDownvotedEpisodes = obj.optBoolean("hideDownvotedEpisodes", true),
                audioEnhancementEnabled = obj.optBoolean("audioEnhancementEnabled", false),
                audioPresetName = obj.optString("audioPresetName", "VOICE_BOOST")
            )
        }.getOrElse { UserPreferences() }
    }

    fun savePreferences(prefs: UserPreferences) {
        val obj = JSONObject().apply {
            put("userName", prefs.userName)
            put("topics", JSONArray(prefs.topics))
            put("preferredCategories", JSONArray(prefs.preferredCategories))
            put("seedFeedIds", JSONArray(prefs.seedFeedIds))
            put("language", prefs.language)
            put("preferFunding", prefs.preferFunding)
            put("preferV4v", prefs.preferV4v)
            put("maxRecommendations", prefs.maxRecommendations)
            put("maxPerShow", prefs.maxPerShow)
            put("hideDownvotedEpisodes", prefs.hideDownvotedEpisodes)
            put("audioEnhancementEnabled", prefs.audioEnhancementEnabled)
            put("audioPresetName", prefs.audioPresetName)
        }
        prefsFile.writeText(obj.toString(2))
    }

    fun loadSubscriptions(): Set<Long> {
        if (!subsFile.exists()) {
            // Seed default subscriptions with Podcasting 2.0 and No Agenda
            return setOf(920666L, 41504L)
        }
        return runCatching {
            val arr = JSONArray(subsFile.readText())
            val out = LinkedHashSet<Long>()
            for (i in 0 until arr.length()) {
                out.add(arr.getLong(i))
            }
            out
        }.getOrElse { setOf(920666L, 41504L) }
    }

    fun saveSubscriptions(feedIds: Set<Long>) {
        subsFile.writeText(JSONArray(feedIds.toList()).toString(2))
    }

    fun loadFeedback(): FeedbackState {
        if (!feedbackFile.exists()) return FeedbackState()
        return runCatching {
            val obj = JSONObject(feedbackFile.readText())
            val arr = obj.optJSONArray("votes") ?: JSONArray()
            val votes = mutableListOf<FeedbackVote>()
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val epId = if (v.has("episodeId") && !v.isNull("episodeId")) v.optLong("episodeId") else null
                votes.add(
                    FeedbackVote(
                        episodeId = epId,
                        feedId = v.optLong("feedId", 0L),
                        title = v.optString("title", ""),
                        showTitle = v.optString("showTitle", ""),
                        author = v.optString("author", ""),
                        categories = jsonArrayToStrings(v.optJSONArray("categories")),
                        tokens = jsonArrayToStrings(v.optJSONArray("tokens")),
                        vote = v.optString("vote", ""),
                        timestamp = v.optString("timestamp", "")
                    )
                )
            }
            RecommendationEngine.recomputeWeights(votes)
        }.getOrElse { FeedbackState() }
    }

    fun saveFeedback(state: FeedbackState) {
        val obj = JSONObject().apply {
            put("version", 1)
            put("votes", JSONArray().apply {
                state.votes.forEach { v ->
                    put(JSONObject().apply {
                        if (v.episodeId != null) put("episodeId", v.episodeId) else put("episodeId", JSONObject.NULL)
                        put("feedId", v.feedId)
                        put("title", v.title)
                        put("showTitle", v.showTitle)
                        put("author", v.author)
                        put("categories", JSONArray(v.categories))
                        put("tokens", JSONArray(v.tokens))
                        put("vote", v.vote)
                        put("timestamp", v.timestamp)
                    })
                }
            })
            put("learnedWeights", weightsToJson(state.learnedWeights))
        }
        feedbackFile.writeText(obj.toString(2))
    }

    fun writeRecommendationsXml(xmlText: String): File {
        recommendationsXmlFile.writeText(xmlText, Charsets.US_ASCII)
        return recommendationsXmlFile
    }

    private fun weightsToJson(w: LearnedWeights): JSONObject = JSONObject().apply {
        put("shows", JSONObject(w.shows))
        put("categories", JSONObject(w.categories))
        put("authors", JSONObject(w.authors))
        put("tokens", JSONObject(w.tokens))
    }

    private fun parseCatalogJson(obj: JSONObject): CatalogData {
        val showsArr = obj.optJSONArray("shows") ?: JSONArray()
        val shows = mutableListOf<PodcastShow>()
        for (i in 0 until showsArr.length()) {
            val s = showsArr.optJSONObject(i) ?: continue
            shows.add(
                PodcastShow(
                    feedId = s.optLong("feedId", 0L),
                    podcastGuid = s.optString("podcastGuid", ""),
                    title = s.optString("title", "Podcast"),
                    author = s.optString("author", ""),
                    feedUrl = s.optString("feedUrl", ""),
                    link = s.optString("link", ""),
                    description = s.optString("description", ""),
                    imageUrl = s.optString("image", ""),
                    language = s.optString("language", "en"),
                    categories = jsonArrayToStrings(s.optJSONArray("categories")),
                    popularity = s.optInt("popularity", 0),
                    funding = parseFunding(s.optJSONObject("funding")),
                    hasValue = s.optBoolean("hasValue", false),
                    recommendsFeedIds = jsonArrayToLongs(s.optJSONArray("recommendsFeedIds")),
                    recommendedByFeedIds = jsonArrayToLongs(s.optJSONArray("recommendedByFeedIds"))
                )
            )
        }
        val epsArr = obj.optJSONArray("episodes") ?: JSONArray()
        val episodes = mutableListOf<PodcastEpisode>()
        for (i in 0 until epsArr.length()) {
            val e = epsArr.optJSONObject(i) ?: continue
            episodes.add(
                PodcastEpisode(
                    episodeId = e.optLong("episodeId", 0L),
                    guid = e.optString("guid", ""),
                    feedId = e.optLong("feedId", 0L),
                    showTitle = e.optString("showTitle", ""),
                    showAuthor = e.optString("showAuthor", ""),
                    showImageUrl = e.optString("showImage", ""),
                    title = e.optString("title", "Episode"),
                    description = e.optString("description", ""),
                    publishedIso = e.optString("published", ""),
                    durationSec = e.optInt("durationSec", 0),
                    audioUrl = e.optString("audioUrl", ""),
                    audioType = e.optString("audioType", "audio/mpeg"),
                    audioLength = e.optLong("audioLength", 0L),
                    imageUrl = e.optString("image", ""),
                    link = e.optString("link", ""),
                    funding = parseFunding(e.optJSONObject("funding")),
                    hasValue = e.optBoolean("hasValue", false)
                )
            )
        }
        val edgesArr = obj.optJSONArray("podrollEdges") ?: JSONArray()
        val edges = mutableListOf<Pair<Long, Long>>()
        for (i in 0 until edgesArr.length()) {
            val ed = edgesArr.optJSONObject(i) ?: continue
            edges.add(ed.optLong("fromFeedId") to ed.optLong("toFeedId"))
        }
        val sourceName = obj.optJSONObject("source")?.optString("name", "Podcast Robot MCP")
            ?: "Podcast Robot MCP"
        return CatalogData(shows = shows, episodes = episodes, podrollEdges = edges, sourceName = sourceName)
    }

    private fun showToJson(s: PodcastShow): JSONObject = JSONObject().apply {
        put("feedId", s.feedId)
        put("podcastGuid", s.podcastGuid)
        put("title", s.title)
        put("author", s.author)
        put("feedUrl", s.feedUrl)
        put("link", s.link)
        put("description", s.description)
        put("image", s.imageUrl)
        put("language", s.language)
        put("categories", JSONArray(s.categories))
        put("popularity", s.popularity)
        put("hasValue", s.hasValue)
        put("recommendsFeedIds", JSONArray(s.recommendsFeedIds))
        put("recommendedByFeedIds", JSONArray(s.recommendedByFeedIds))
        if (s.funding != null) {
            put("funding", JSONObject().apply {
                put("url", s.funding.url)
                put("message", s.funding.message)
            })
        } else {
            put("funding", JSONObject.NULL)
        }
    }

    private fun episodeToJson(e: PodcastEpisode): JSONObject = JSONObject().apply {
        put("episodeId", e.episodeId)
        put("guid", e.guid)
        put("feedId", e.feedId)
        put("showTitle", e.showTitle)
        put("showAuthor", e.showAuthor)
        put("showImage", e.showImageUrl)
        put("title", e.title)
        put("description", e.description)
        put("published", e.publishedIso)
        put("durationSec", e.durationSec)
        put("audioUrl", e.audioUrl)
        put("audioType", e.audioType)
        put("audioLength", e.audioLength)
        put("image", e.imageUrl)
        put("link", e.link)
        put("hasValue", e.hasValue)
        if (e.funding != null) {
            put("funding", JSONObject().apply {
                put("url", e.funding.url)
                put("message", e.funding.message)
            })
        } else {
            put("funding", JSONObject.NULL)
        }
    }

    private fun parseFunding(obj: JSONObject?): FundingInfo? {
        if (obj == null) return null
        val url = obj.optString("url", "").trim()
        if (url.isEmpty()) return null
        return FundingInfo(url = url, message = obj.optString("message", "").trim())
    }

    private fun jsonArrayToStrings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun jsonArrayToLongs(arr: JSONArray?): List<Long> {
        if (arr == null) return emptyList()
        val out = mutableListOf<Long>()
        for (i in 0 until arr.length()) {
            out.add(arr.optLong(i))
        }
        return out
    }
}
