package com.adampodcast.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adampodcast.app.data.LocalStore
import com.adampodcast.app.data.PodcastRobotMcpClient
import com.adampodcast.app.data.RssFeedGenerator
import com.adampodcast.app.data.RssFeedParser
import com.adampodcast.app.engine.RecommendationEngine
import com.adampodcast.app.model.AudioEnhancementPreset
import com.adampodcast.app.model.CatalogData
import com.adampodcast.app.model.FeedbackState
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import com.adampodcast.app.model.RankedEpisode
import com.adampodcast.app.model.UserPreferences
import com.adampodcast.app.player.PlaybackUiState
import com.adampodcast.app.player.PodcastPlayerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class AppUiState(
    val catalog: CatalogData = CatalogData(),
    val preferences: UserPreferences = UserPreferences(),
    val feedback: FeedbackState = FeedbackState(),
    val subscriptions: Set<Long> = emptySet(),
    val rankedEpisodes: List<RankedEpisode> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<PodcastShow> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: String = "Loaded local MCP-seeded catalog.",
    val lastExportedRssPath: String? = null,
    val selectedShowId: Long? = null
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val store = LocalStore(application.applicationContext)
    private val mcp = PodcastRobotMcpClient()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    val player = PodcastPlayerManager(application.applicationContext, viewModelScope)
    val playbackState: StateFlow<PlaybackUiState> = player.state

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    init {
        val catalog = store.loadBundledCatalog()
        val prefs = store.loadPreferences()
        val feedback = store.loadFeedback()
        val subs = store.loadSubscriptions()
        val ranked = RecommendationEngine.rank(catalog, prefs, feedback, subs)

        val preset = AudioEnhancementPreset.fromName(prefs.audioPresetName)
        player.setAudioEnhancement(prefs.audioEnhancementEnabled, preset)
        ranked.firstOrNull()?.let {
            player.selectEpisodeWithoutPlaying(it.episode, it.show)
        }

        _uiState.value = AppUiState(
            catalog = catalog,
            preferences = prefs,
            feedback = feedback,
            subscriptions = subs,
            rankedEpisodes = ranked,
            statusMessage = "${catalog.shows.size} shows, ${catalog.episodes.size} episodes (local CPU engine)"
        )
    }

    private fun recompute(
        catalog: CatalogData = _uiState.value.catalog,
        prefs: UserPreferences = _uiState.value.preferences,
        feedback: FeedbackState = _uiState.value.feedback,
        subs: Set<Long> = _uiState.value.subscriptions,
        message: String? = null
    ) {
        val ranked = RecommendationEngine.rank(catalog, prefs, feedback, subs)
        _uiState.update {
            it.copy(
                catalog = catalog,
                preferences = prefs,
                feedback = feedback,
                subscriptions = subs,
                rankedEpisodes = ranked,
                statusMessage = message ?: it.statusMessage
            )
        }
    }

    fun selectShow(feedId: Long?) {
        _uiState.update { it.copy(selectedShowId = feedId) }
    }

    fun toggleSubscribe(feedId: Long) {
        val current = _uiState.value.subscriptions
        val updated = if (feedId in current) current - feedId else current + feedId
        store.saveSubscriptions(updated)
        val showTitle = _uiState.value.catalog.shows.firstOrNull { it.feedId == feedId }?.title ?: "Show"
        val verb = if (feedId in updated) "Subscribed to" else "Unsubscribed from"
        recompute(subs = updated, message = "$verb $showTitle")
    }

    fun voteEpisode(vote: String, episode: PodcastEpisode, show: PodcastShow) {
        val updated = RecommendationEngine.recordVote(_uiState.value.feedback, vote, episode, show)
        store.saveFeedback(updated)
        recompute(
            feedback = updated,
            message = "Saved feedback (${updated.votes.size} votes). Rankings updated."
        )
        exportRecommendationsRss(silent = true)
    }

    fun resetFeedback() {
        val empty = FeedbackState()
        store.saveFeedback(empty)
        recompute(feedback = empty, message = "Cleared feedback weights.")
        exportRecommendationsRss(silent = true)
    }

    fun updateSearchQuery(q: String) {
        _uiState.update { it.copy(searchQuery = q) }
    }

    fun searchViaMcp(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = "Searching Podcast Robot MCP...") }
            try {
                val found = mcp.searchPodcasts(trimmed, maxResults = 8)
                val newShows = ArrayList<PodcastShow>()
                val newEpisodes = ArrayList<PodcastEpisode>()
                for (rawShow in found.take(4)) {
                    val funding = rawShow.funding ?: mcp.fetchFeedFunding(rawShow.feedId)
                    val s = if (funding != null) rawShow.copy(funding = funding) else rawShow
                    newShows.add(s)
                    runCatching { mcp.getEpisodes(s.feedId, s, maxResults = 3) }
                        .getOrNull()?.let { newEpisodes.addAll(it) }
                }
                val merged = mergeIntoCatalog(newShows + found.drop(4), newEpisodes)
                _uiState.update { it.copy(searchResults = newShows + found.drop(4), isBusy = false) }
                recompute(
                    catalog = merged,
                    message = "MCP found ${found.size} shows for '$trimmed'."
                )
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, statusMessage = "MCP search failed: ${e.message}")
                }
            }
        }
    }

    fun refreshTrendingFromMcp() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = "Refreshing from Podcast Robot MCP...") }
            try {
                val shows = mcp.trending(_uiState.value.preferences.language, maxResults = 6)
                val enrichedShows = mutableListOf<PodcastShow>()
                val fetchedEps = mutableListOf<PodcastEpisode>()
                for (raw in shows.take(4)) {
                    val funding = raw.funding ?: mcp.fetchFeedFunding(raw.feedId)
                    val s = if (funding != null) raw.copy(funding = funding) else raw
                    enrichedShows.add(s)
                    runCatching { mcp.getEpisodes(s.feedId, s, maxResults = 2) }
                        .getOrNull()?.let { fetchedEps.addAll(it) }
                }
                val merged = mergeIntoCatalog(enrichedShows, fetchedEps)
                _uiState.update { it.copy(isBusy = false) }
                recompute(
                    catalog = merged,
                    message = "Refreshed ${enrichedShows.size} shows, ${fetchedEps.size} episodes via MCP."
                )
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, statusMessage = "MCP refresh failed: ${e.message}")
                }
            }
        }
    }

    fun subscribeAndFetchRss(feedUrl: String) {
        val url = feedUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            _uiState.update { it.copy(statusMessage = "Enter a valid http:// or https:// RSS URL.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = "Fetching RSS feed...") }
            try {
                val xml = withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(url).header("User-Agent", "EagerDiscoveryAndroid/1.0").build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                        resp.body?.string().orEmpty()
                    }
                }
                val parsed = RssFeedParser.parse(xml, url)
                val merged = mergeIntoCatalog(listOf(parsed.show), parsed.episodes)
                val newSubs = _uiState.value.subscriptions + parsed.show.feedId
                store.saveSubscriptions(newSubs)
                _uiState.update { it.copy(isBusy = false) }
                recompute(
                    catalog = merged,
                    subs = newSubs,
                    message = "Subscribed to ${parsed.show.title} (${parsed.episodes.size} episodes)."
                )
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, statusMessage = "RSS fetch failed: ${e.message}")
                }
            }
        }
    }

    fun refreshShowRss(show: PodcastShow) {
        if (show.feedUrl.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = "Refreshing ${show.title}...") }
            try {
                val xml = withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(show.feedUrl).header("User-Agent", "EagerDiscoveryAndroid/1.0").build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                        resp.body?.string().orEmpty()
                    }
                }
                val parsed = RssFeedParser.parse(xml, show.feedUrl, forcedFeedId = show.feedId)
                val mergedShow = show.copy(
                    description = parsed.show.description.ifBlank { show.description },
                    imageUrl = parsed.show.imageUrl.ifBlank { show.imageUrl },
                    funding = parsed.show.funding ?: show.funding,
                    hasValue = parsed.show.hasValue || show.hasValue
                )
                val merged = mergeIntoCatalog(listOf(mergedShow), parsed.episodes.take(10))
                _uiState.update { it.copy(isBusy = false) }
                recompute(
                    catalog = merged,
                    message = "Refreshed ${show.title} (${parsed.episodes.size} feed items)."
                )
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, statusMessage = "Feed refresh failed: ${e.message}")
                }
            }
        }
    }

    fun addTopic(raw: String) {
        val topic = raw.trim().lowercase()
        if (topic.isEmpty()) return
        val prefs = _uiState.value.preferences
        if (topic in prefs.topics) return
        val updated = prefs.copy(topics = prefs.topics + topic)
        store.savePreferences(updated)
        recompute(prefs = updated, message = "Added topic '$topic'.")
    }

    fun removeTopic(topic: String) {
        val prefs = _uiState.value.preferences
        val updated = prefs.copy(topics = prefs.topics.filterNot { it == topic })
        store.savePreferences(updated)
        recompute(prefs = updated, message = "Removed topic '$topic'.")
    }

    fun updatePreferenceToggles(
        preferFunding: Boolean = _uiState.value.preferences.preferFunding,
        preferV4v: Boolean = _uiState.value.preferences.preferV4v,
        hideDownvoted: Boolean = _uiState.value.preferences.hideDownvotedEpisodes
    ) {
        val updated = _uiState.value.preferences.copy(
            preferFunding = preferFunding,
            preferV4v = preferV4v,
            hideDownvotedEpisodes = hideDownvoted
        )
        store.savePreferences(updated)
        recompute(prefs = updated)
    }

    fun setAudioEnhancement(enabled: Boolean, preset: AudioEnhancementPreset) {
        val updated = _uiState.value.preferences.copy(
            audioEnhancementEnabled = enabled,
            audioPresetName = preset.name
        )
        store.savePreferences(updated)
        player.setAudioEnhancement(enabled, preset)
        _uiState.update {
            it.copy(
                preferences = updated,
                statusMessage = if (enabled) "Audio enhancement: ${preset.label}" else "Audio enhancement off"
            )
        }
    }

    fun exportRecommendationsRss(silent: Boolean = false) {
        val state = _uiState.value
        val xml = RssFeedGenerator.generate(state.rankedEpisodes, state.preferences)
        val file = store.writeRecommendationsXml(xml)
        _uiState.update {
            it.copy(
                lastExportedRssPath = file.absolutePath,
                statusMessage = if (silent) it.statusMessage else "Exported RSS: ${file.name} (${state.rankedEpisodes.size} items)"
            )
        }
    }

    private fun mergeIntoCatalog(
        showsToAdd: List<PodcastShow>,
        episodesToAdd: List<PodcastEpisode>
    ): CatalogData {
        val current = _uiState.value.catalog
        val showMap = LinkedHashMap<Long, PodcastShow>()
        current.shows.forEach { showMap[it.feedId] = it }
        showsToAdd.forEach { incoming ->
            val old = showMap[incoming.feedId]
            showMap[incoming.feedId] = if (old == null) incoming else old.copy(
                funding = incoming.funding ?: old.funding,
                imageUrl = incoming.imageUrl.ifBlank { old.imageUrl },
                description = incoming.description.ifBlank { old.description },
                hasValue = incoming.hasValue || old.hasValue
            )
        }
        val epMap = LinkedHashMap<Long, PodcastEpisode>()
        current.episodes.forEach { epMap[it.episodeId] = it }
        episodesToAdd.forEach { epMap[it.episodeId] = it }

        val updated = CatalogData(
            shows = showMap.values.toList(),
            episodes = epMap.values.toList(),
            podrollEdges = current.podrollEdges,
            sourceName = current.sourceName
        )
        store.saveCustomCatalog(showsToAdd, episodesToAdd)
        return updated
    }

    override fun onCleared() {
        player.release()
        super.onCleared()
    }
}
