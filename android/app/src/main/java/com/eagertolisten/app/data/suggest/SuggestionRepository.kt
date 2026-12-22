package com.eagertolisten.app.data.suggest

import android.content.Context
import android.util.Log
import com.eagertolisten.app.data.EagerDatabase
import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.model.FeedUrl
import com.eagertolisten.app.data.model.Podcast
import com.eagertolisten.app.data.model.isSuggestionOnly
import com.eagertolisten.app.data.podcastindex.LocalPodcastCatalog
import com.eagertolisten.app.data.repository.PodcastRepository
import com.eagertolisten.app.domain.suggest.CandidateFacts
import com.eagertolisten.app.domain.suggest.Feedback
import com.eagertolisten.app.domain.suggest.Observation
import com.eagertolisten.app.domain.suggest.PastPick
import com.eagertolisten.app.domain.suggest.Signal
import com.eagertolisten.app.domain.suggest.TasteEngine
import com.eagertolisten.app.domain.suggest.Topic
import com.eagertolisten.app.domain.suggest.TopicMatcher
import com.eagertolisten.app.parser.FeedParser
import com.eagertolisten.app.parser.ParsedFeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Suggestions made on the phone: one episode at a time, learning from what the listener says about it.
 * Topics, ratings and everything worked out from them stay in [file]; nothing here sends them anywhere.
 * Feeds are only read when the listener asks for a suggestion.
 */
class SuggestionRepository internal constructor(
    private val file: File,
    private val finder: CandidateFinder,
    /** Shows the listener follows or used to follow. Neither is suggested. */
    private val knownShows: suspend () -> List<Podcast>,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val stateLock = Mutex()
    private val pickLock = Mutex()
    private val searchLock = Mutex()

    private val _state = MutableStateFlow<SuggestionState?>(null)
    /** Null until it has been read from storage. */
    val state: StateFlow<SuggestionState?> = _state.asStateFlow()

    private val _isLooking = MutableStateFlow(false)
    val isLooking: StateFlow<Boolean> = _isLooking.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    /** Why there is no suggestion, in words for the listener. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    suspend fun load(): SuggestionState = update { it }

    suspend fun setTopics(topics: List<Topic>) {
        // Shows already read were chosen for the old topics; the ones that still fit score well anyway
        update { it.copy(topicIds = topics.map(Topic::id).distinct()) }
    }

    /** Topics that fit the shows the listener follows, best first. */
    suspend fun topicsFromFollowedShows(): List<Topic> = withContext(Dispatchers.Default) {
        val matchers = Topic.BUILT_IN.map { it.matcher }
        followed().flatMap { topicsOf(it, matchers).keys }.groupingBy { it }.eachCount().entries
            .sortedByDescending { it.value }.take(MAX_TOPICS_FROM_SHOWS).mapNotNull { Topic.byId(it.key) }
    }

    /** Draws the next suggestion, reading a few feeds first when there is too little to choose from. */
    suspend fun nextPick() = pickLock.withLock {
        _isLooking.value = true
        _problem.value = null
        try {
            // Off the main thread: someone who follows hundreds of shows has a lot of text to match
            withContext(Dispatchers.Default) {
                var reached = true
                if (usablePool(load()).distinctBy { it.showKey }.size < MIN_SHOWS_TO_DRAW) reached = search()
                if (!drawFromPool()) {
                    _problem.value = if (reached) {
                        "Nothing new for these topics right now. Try again, or add a topic."
                    } else {
                        "Couldn't reach any podcast feeds. Check your connection and try again."
                    }
                }
            }
        } finally {
            _isLooking.value = false
        }
        // Have some ready, so the next tap doesn't have to wait
        scope.launch {
            try {
                if (usablePool(load()).distinctBy { it.showKey }.size < SHOWS_TO_KEEP_READY) search()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not look ahead: ${e.message}")
            }
        }
        Unit
    }

    suspend fun record(pickId: String, signal: Signal, fraction: Double? = null) {
        update { s -> if (s.picks.any { it.id == pickId }) s.with(Feedback(pickId, signal, fraction)) else s }
    }

    /** An episode ended ([positionSeconds] null) or was left at [positionSeconds]. Ignored unless it was suggested. */
    suspend fun recordListening(episode: Episode, positionSeconds: Long?) {
        val pick = load().picks.firstOrNull { it.episodeId == episode.id } ?: return
        when {
            positionSeconds == null -> record(pick.id, Signal.FINISHED)
            episode.durationSeconds > 0 ->
                record(pick.id, Signal.LEFT, (positionSeconds.toDouble() / episode.durationSeconds).coerceIn(0.0, 1.0))
        }
    }

    /** Topics whose weight ratings have clearly moved, as (more of, less of). */
    suspend fun learnedSoFar(): Pair<List<Topic>, List<Topic>> = withContext(Dispatchers.Default) {
        val s = load()
        val taste = TasteEngine.learn(evidence(s), priors(s))
        val moved = s.picks.flatMap { it.features.keys }.filter { it.startsWith("topic:") }.distinct()
            .mapNotNull { f -> Topic.byId(f.removePrefix("topic:"))?.let { it to taste.shift(f) } }
        moved.filter { it.second > CLEARLY_MOVED }.sortedByDescending { it.second }.take(3).map { it.first } to
            moved.filter { it.second < -CLEARLY_MOVED }.sortedBy { it.second }.take(3).map { it.first }
    }

    /** Back to the start: topics, ratings, suggestions and all. */
    suspend fun forget() = pickLock.withLock {
        _problem.value = null
        update { SuggestionState() }
        Unit
    }

    // ---------- Choosing ----------

    private suspend fun drawFromPool(): Boolean {
        val s = load()
        val pool = usablePool(s)
        val quiet = followedEvidence(s)
        val picked = run {
            val matchers = matchers(s)
            val facts = pool.map { c ->
                CandidateFacts(
                    c.episode.id, c.episode.audioUrl, c.showKey, c.categories, c.episode.publishedAt,
                    TasteEngine.episodeFeatures(
                        matchers, c.episode.title, c.episode.description, c.episode.durationSeconds,
                        listenerSupported = c.episode.fundingUrl != null || c.episode.valueJson != null,
                        c.showKey, c.show.title, c.categories, c.show.description
                    )
                )
            }
            val draw = TasteEngine.draw(
                facts, TasteEngine.learn(evidence(s) + quiet, priors(s)), s.picks.map { PastPick(it.showKey, it.features) },
                seen(s), now(), random::nextDouble
            ) { id -> Topic.byId(id)?.inSentence ?: id } ?: return false
            Pick(
                UUID.randomUUID().toString().take(8), now(), pool[draw.index].episode.id, pool[draw.index].episode.audioUrl,
                pool[draw.index].showKey, facts[draw.index].features, draw.why, pool[draw.index]
            )
        }
        update { latest ->
            // Forgotten or switched off in the meantime
            if (!latest.isSetUp) return@update latest
            val picks = (listOf(picked) + latest.picks.map { it.copy(candidate = null) }).take(MAX_PICKS)
            val kept = picks.mapTo(HashSet()) { it.id }
            latest.copy(
                picks = picks,
                feedback = latest.feedback.filter { it.pickId in kept },
                pool = latest.pool.filterNot { it.episode.id == picked.episodeId }
            )
        }
        return true
    }

    /** Reads a few more feeds. False when none could be reached. */
    private suspend fun search(): Boolean = searchLock.withLock {
        val s = load()
        if (!s.isSetUp) return true
        val at = now()
        val quiet = followedEvidence(s)
        val taste = TasteEngine.learn(evidence(s) + quiet, priors(s))
        val offLimits = offLimits(s)
        val found = withContext(Dispatchers.IO) {
            val fresh = finder.find(s.topics, taste, offLimits + s.visited.filterValues { at - it < REVISIT_AFTER_MS }.keys, at)
            // A narrow topic runs out of new shows: go back to the ones already read for other episodes
            if (fresh.visited.isEmpty()) finder.find(s.topics, taste, offLimits, at) else fresh
        }
        if (found.visited.isEmpty()) return true
        // With no connection at all, don't hold it against the shows
        if (!found.reachedAny) return false
        update { latest ->
            if (!latest.isSetUp) return@update latest
            val seen = seen(latest)
            latest.copy(
                pool = (found.candidates + latest.pool).distinctBy { it.episode.id }
                    .filterNot { it.episode.id in seen || it.episode.audioUrl in seen }.take(MAX_POOL),
                visited = (latest.visited.filterValues { at - it < REVISIT_AFTER_MS } + found.visited.associateWith { at })
            )
        }
        return true
    }

    private suspend fun usablePool(s: SuggestionState): List<Candidate> {
        val seen = seen(s)
        val offLimits = offLimits(s)
        val oldestNews = now() - TasteEngine.NEWS_MAX_AGE_DAYS * 86_400_000L
        val matchers = s.topics.map { it.matcher }
        return s.pool.filter {
            it.showKey !in offLimits && it.episode.id !in seen && it.episode.audioUrl !in seen &&
                !(TasteEngine.isNewsShow(it.categories) && it.episode.publishedAt < oldestNews) &&
                // Topics may have been changed since this show was read
                TopicMatcher.match(
                    matchers, title = it.episode.title, show = "${it.show.title} ${it.show.author}",
                    showText = "${it.categories} ${it.show.description}", categories = it.categories
                ).isNotEmpty()
        }
    }

    private fun seen(s: SuggestionState): Set<String> = s.picks.flatMapTo(HashSet()) { listOf(it.episodeId, it.audioUrl) }

    /** Shows never to suggest: known ones, and any the listener marked as the wrong show. */
    private suspend fun offLimits(s: SuggestionState): Set<String> {
        val refused = s.feedback.filter { it.signal == Signal.WRONG_SHOW }.mapTo(HashSet()) { it.pickId }
        return knownShows().mapTo(HashSet()) { FeedUrl.matchKey(it.feedUrl) } + s.picks.filter { it.id in refused }.map { it.showKey }
    }

    // ---------- What it knows ----------

    private fun matchers(s: SuggestionState): List<TopicMatcher> =
        Topic.BUILT_IN.map { it.matcher } + s.topics.filter { it.isCustom }.map { it.matcher }

    private fun priors(s: SuggestionState): Map<String, Double> = s.topicIds.associate { "topic:$it" to CHOSEN_TOPIC_WEIGHT }

    private fun evidence(s: SuggestionState): List<Observation> =
        TasteEngine.observations(s.picks.associate { it.id to it.features }, s.feedback)

    /** The shows someone follows are quiet evidence about topics, but not about any other feature. */
    private suspend fun followedEvidence(s: SuggestionState): List<Observation> {
        val matchers = matchers(s)
        return followed().map { topicsOf(it, matchers) }.filter { it.isNotEmpty() }
            .map { topics -> Observation(topics.mapKeys { "topic:${it.key}" }, reward = 0.5, weight = 0.15) }
    }

    private suspend fun followed(): List<Podcast> = knownShows().filter { it.unsubscribedAt == null }

    private fun topicsOf(show: Podcast, matchers: List<TopicMatcher>): Map<String, Double> = TopicMatcher.match(
        matchers, show = "${show.title} ${show.author}", showText = "${show.category} ${TasteEngine.plainText(show.description).take(600)}", categories = show.category
    )

    // ---------- Storage ----------

    private suspend fun update(change: (SuggestionState) -> SuggestionState): SuggestionState = stateLock.withLock {
        val before = _state.value ?: withContext(Dispatchers.IO) { read() }
        val after = change(before)
        if (after != before) withContext(Dispatchers.IO) { write(after) }
        _state.value = after
        after
    }

    private fun read(): SuggestionState = try {
        if (file.exists()) SuggestionState.fromJson(JSONObject(file.readText())) else SuggestionState()
    } catch (e: Exception) {
        Log.w(TAG, "Suggestions file could not be read; starting over: ${e.message}")
        SuggestionState()
    }

    private fun write(s: SuggestionState) {
        if (s == SuggestionState()) {
            file.delete()
            return
        }
        // Written next to it and then swapped in, so a crash halfway can't lose what was learned
        file.parentFile?.mkdirs()
        val fresh = File(file.path + ".new")
        fresh.writeText(s.toJson().toString())
        if (!fresh.renameTo(file)) throw IOException("Could not save suggestions")
    }

    companion object {
        private const val TAG = "Suggestions"
        private const val CHOSEN_TOPIC_WEIGHT = 0.4
        private const val CLEARLY_MOVED = 0.1
        private const val MAX_TOPICS_FROM_SHOWS = 5
        private const val MAX_PICKS = 400
        private const val MAX_POOL = 40
        private const val MIN_SHOWS_TO_DRAW = 3
        private const val SHOWS_TO_KEEP_READY = 5
        private const val REVISIT_AFTER_MS = 21L * 86_400_000L
        private const val SHOWS_PER_TOPIC_LOOKUP = 400
        private const val MAX_FEED_BYTES = 12L * 1024 * 1024

        @Volatile
        private var instance: SuggestionRepository? = null

        fun getInstance(context: Context): SuggestionRepository = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(context: Context): SuggestionRepository {
            val catalog = LocalPodcastCatalog(context)
            val dao = EagerDatabase.getInstance(context).podcastDao()
            val locales = context.resources.configuration.locales
            return SuggestionRepository(
                // Excluded from Android's cloud backup in res/xml: this stays on the phone
                file = File(context.filesDir, "suggestions/state.json"),
                finder = CandidateFinder(
                    lookUp = { topic -> catalog.findShowsAbout(topic.keywords + topic.categories, SHOWS_PER_TOPIC_LOOKUP) },
                    readFeed = ::readFeed,
                    languages = (0 until locales.size()).mapTo(HashSet()) { locales[it].language.lowercase(Locale.ROOT) }
                ),
                knownShows = { dao.getAllPodcastsIncludingUnsubscribedSync().filterNot { it.isSuggestionOnly } }
            )
        }

        private val client by lazy { PodcastRepository.getOkHttpClient().newBuilder().callTimeout(20, TimeUnit.SECONDS).build() }

        private suspend fun readFeed(feedUrl: String): ParsedFeed? = withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(feedUrl)
                    .header("User-Agent", PodcastRepository.USER_AGENT)
                    .header("Accept", PodcastRepository.ACCEPT_HEADER)
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.takeIf { response.isSuccessful } ?: return@withContext null
                    FeedParser().parse(AtMost(body.byteStream(), MAX_FEED_BYTES), feedUrl, podcastId = feedUrl)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "Skipped a feed: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    /** Gives up on a feed that is far too big to read just to see if it fits. */
    private class AtMost(stream: InputStream, private var left: Long) : FilterInputStream(stream) {
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }
        private fun count(n: Int) {
            left -= n
            if (left < 0) throw IOException("Feed is too big")
        }
    }
}
