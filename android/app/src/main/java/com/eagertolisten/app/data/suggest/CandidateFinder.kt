package com.eagertolisten.app.data.suggest

import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.model.FeedUrl
import com.eagertolisten.app.domain.suggest.TasteEngine
import com.eagertolisten.app.domain.suggest.Topic
import com.eagertolisten.app.parser.ParsedFeed
import com.eagertolisten.app.ui.viewmodel.SearchResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.random.Random

/**
 * Finds episodes worth suggesting: looks up a few shows per topic in the catalog that ships with the
 * app, then reads those shows' own feeds.
 *
 * @param lookUp shows about a topic, from the local catalog
 * @param readFeed reads one feed, or null if it can't be reached or read
 * @param languages the listener's languages, as two-letter codes
 */
class CandidateFinder(
    private val lookUp: (Topic) -> List<SearchResult>,
    private val readFeed: suspend (feedUrl: String) -> ParsedFeed?,
    private val languages: Set<String>,
    private val random: Random = Random.Default
) {
    /** [visited] is every show whose feed was tried; [reachedAny] is false when none could be read. */
    data class Found(val candidates: List<Candidate>, val visited: Set<String>, val reachedAny: Boolean)

    /** [skip] holds the keys of shows not to look at. */
    suspend fun find(topics: List<Topic>, taste: TasteEngine.Taste, skip: Set<String>, now: Long): Found {
        val shows = chooseShows(topics, taste, skip)
        val feeds = coroutineScope { shows.map { show -> async { show to readFeed(FeedUrl.normalize(show.feedUrl)) } }.awaitAll() }
        val candidates = feeds.flatMap { (show, feed) ->
            if (feed == null || !speaks(feed.language)) return@flatMap emptyList()
            val categories = show.genres.joinToString(", ").ifBlank { feed.podcast.category }
            chooseEpisodes(feed.episodes, categories, now).map { episode ->
                Candidate(
                    show = feed.podcast.copy(
                        artworkUrl = feed.podcast.artworkUrl.ifBlank { show.artworkUrl },
                        description = feed.podcast.description.take(MAX_SHOW_DESCRIPTION)
                    ),
                    episode = episode.copy(podcastTitle = feed.podcast.title),
                    categories = categories
                )
            }
        }
        return Found(candidates, shows.mapTo(LinkedHashSet()) { FeedUrl.matchKey(it.feedUrl) }, feeds.any { it.second != null })
    }

    /** The most promising shows, spread over the topics so the biggest one can't crowd out the rest. */
    internal fun chooseShows(topics: List<Topic>, taste: TasteEngine.Taste, skip: Set<String>): List<SearchResult> {
        // Leave out topics that ratings have turned against, unless that's all of them
        val wanted = topics.filter { taste.weight("topic:${it.id}") > 0 }.ifEmpty { topics }
        val matchers = wanted.map { it.matcher }
        val mood = taste.sample(random::nextDouble)
        val taken = HashSet(skip)
        val names = HashSet<String>()
        val ranked = wanted.associate { topic ->
            val listed = lookUp(topic)
            topic to listed.withIndex().filter { suitable(it.value, topic) }.shuffled(random).mapNotNull { (place, show) ->
                val features = TasteEngine.showFeatures(
                    matchers, FeedUrl.matchKey(show.feedUrl), show.title, show.author, show.genres.joinToString(", "), description = ""
                )
                // A word match in the catalog can still be a miss for the topic as a whole
                val nudge = BETTER_KNOWN * (1 - place.toDouble() / listed.size)
                if ("topic:${topic.id}" in features) show to TasteEngine.score(features, mood) + nudge else null
            }.sortedByDescending { it.second }.map { it.first }.iterator()
        }
        val chosen = mutableListOf<SearchResult>()
        val turns = wanted.shuffled(random).toMutableList()
        while (chosen.size < SHOWS_PER_SEARCH && turns.isNotEmpty()) {
            val topic = turns.removeAt(0)
            val options = ranked.getValue(topic)
            while (options.hasNext()) {
                val show = options.next()
                // One show per publisher at a time: some run a hundred near-copies, one per city or language
                val isNew = names.add(show.title.lowercase()) && (show.author.isBlank() || names.add("by " + show.author.lowercase()))
                if (isNew && taken.add(FeedUrl.matchKey(show.feedUrl))) {
                    chosen += show
                    turns += topic
                    break
                }
            }
        }
        return chosen
    }

    private fun suitable(show: SearchResult, topic: Topic): Boolean {
        val categories = show.genres.map { it.lowercase() }
        if ("sexuality" in categories) return false
        if ("kids" in categories && topic.id != "family") return false
        val text = "${show.title} ${show.author}".lowercase()
        if (SKIP_MENTIONING.any { it in text }) return false
        // The catalog doesn't say the language. For English speakers, letters like é or я are a fair hint
        return !(languages == setOf("en") && NON_ENGLISH_LETTERS.containsMatchIn(show.title))
    }

    private fun speaks(feedLanguage: String): Boolean =
        feedLanguage.isBlank() || languages.isEmpty() || feedLanguage.take(2).lowercase() in languages

    /** From one feed: the latest episodes, plus a dip into the back catalog. */
    internal fun chooseEpisodes(episodes: List<Episode>, categories: String, now: Long): List<Episode> {
        val usable = episodes.filter {
            it.audioUrl.startsWith("http", ignoreCase = true) && !it.isLive && it.liveStatus == null && it.publishedAt in 1..now &&
                !(it.durationSeconds in 1 until MIN_SECONDS) && !NOT_AN_EPISODE.containsMatchIn(it.title)
        }.sortedByDescending { it.publishedAt }
        if (TasteEngine.isNewsShow(categories)) {
            return usable.filter { now - it.publishedAt <= TasteEngine.NEWS_MAX_AGE_DAYS * DAY_MS }.take(2)
        }
        return usable.take(2) + usable.drop(2).shuffled(random).take(3)
    }

    companion object {
        const val SHOWS_PER_SEARCH = 6
        private const val DAY_MS = 86_400_000L
        /** The catalog lists popular shows first. A slight preference, so small shows still get their turn. */
        private const val BETTER_KNOWN = 0.1
        private const val MIN_SECONDS = 300L
        private const val MAX_SHOW_DESCRIPTION = 1_500
        private val NOT_AN_EPISODE = Regex("\\b(trailer|teaser)\\b", RegexOption.IGNORE_CASE)
        private val NON_ENGLISH_LETTERS = Regex("[\\u00c0-\\u1fff\\u2c00-\\ud7ff]")

        /** Machine-made shows and background noise that would otherwise match almost any topic. */
        private val SKIP_MENTIONING = listOf("jellypod", "podagen", "for sleep", "asmr", "2 min news")
    }
}
