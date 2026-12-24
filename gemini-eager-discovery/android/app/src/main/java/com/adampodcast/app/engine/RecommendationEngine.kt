package com.adampodcast.app.engine

import com.adampodcast.app.model.CatalogData
import com.adampodcast.app.model.FeedbackState
import com.adampodcast.app.model.FeedbackVote
import com.adampodcast.app.model.LearnedWeights
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import com.adampodcast.app.model.RankedEpisode
import com.adampodcast.app.model.UserPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

object RecommendationEngine {
    private val STOPWORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "are", "was", "were",
        "have", "has", "had", "not", "but", "you", "your", "our", "out", "all",
        "can", "will", "just", "about", "into", "more", "what", "when", "where",
        "who", "how", "why", "its", "their", "they", "them", "been", "being",
        "also", "than", "then", "now", "one", "two", "new", "episode", "show",
        "podcast", "week", "today", "part", "live", "full", "notes"
    )

    fun tokenize(text: String): List<String> {
        val seen = LinkedHashSet<String>()
        Regex("[a-z0-9]{3,}").findAll(text.lowercase(Locale.US)).forEach { match ->
            val tok = match.value
            if (tok !in STOPWORDS && tok.any { it.isLetter() }) {
                seen.add(tok)
            }
        }
        return seen.toList()
    }

    fun recomputeWeights(votes: List<FeedbackVote>): FeedbackState {
        val shows = LinkedHashMap<String, Double>()
        val categories = LinkedHashMap<String, Double>()
        val authors = LinkedHashMap<String, Double>()
        val tokens = LinkedHashMap<String, Double>()

        for (v in votes) {
            val dir = when (v.vote) {
                "up" -> 1.0
                "down" -> -1.0
                else -> 0.0
            }
            if (dir == 0.0) continue
            val showKey = v.feedId.toString()
            shows[showKey] = (shows[showKey] ?: 0.0) + dir
            for (cat in v.categories) {
                val ck = cat.trim().lowercase(Locale.US)
                if (ck.isNotEmpty()) categories[ck] = (categories[ck] ?: 0.0) + dir
            }
            val ak = v.author.trim().lowercase(Locale.US)
            if (ak.isNotEmpty()) authors[ak] = (authors[ak] ?: 0.0) + dir
            for (tok in v.tokens) {
                val tk = tok.trim().lowercase(Locale.US)
                if (tk.isNotEmpty()) tokens[tk] = (tokens[tk] ?: 0.0) + (0.5 * dir)
            }
        }

        return FeedbackState(
            votes = votes,
            learnedWeights = LearnedWeights(
                shows = shows,
                categories = categories,
                authors = authors,
                tokens = tokens
            )
        )
    }

    fun recordVote(
        current: FeedbackState,
        vote: String,
        episode: PodcastEpisode,
        show: PodcastShow
    ): FeedbackState {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val existing = current.votes.firstOrNull { it.episodeId == episode.episodeId }
        val filtered = current.votes.filterNot { it.episodeId == episode.episodeId }
        // Tapping the same vote again toggles it off
        if (existing != null && existing.vote == vote) {
            return recomputeWeights(filtered)
        }

        val entry = FeedbackVote(
            episodeId = episode.episodeId,
            feedId = show.feedId,
            title = episode.title,
            showTitle = show.title,
            author = show.author,
            categories = show.categories,
            tokens = tokenize("${episode.title} ${show.title}").take(12),
            vote = vote,
            timestamp = iso
        )
        return recomputeWeights(filtered + entry)
    }

    fun rank(
        catalog: CatalogData,
        prefs: UserPreferences,
        feedback: FeedbackState,
        subscribedFeedIds: Set<Long> = emptySet(),
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): List<RankedEpisode> {
        val showsById = catalog.shows.associateBy { it.feedId }
        val seeds = (prefs.seedFeedIds + subscribedFeedIds).toSet()

        val recBySeeds = HashSet<Long>()
        val recSeeds = HashSet<Long>()
        catalog.podrollEdges.forEach { (src, dst) ->
            if (src in seeds && dst !in seeds) recBySeeds.add(dst)
            if (dst in seeds && src !in seeds) recSeeds.add(src)
        }
        catalog.shows.forEach { show ->
            show.recommendsFeedIds.forEach { dst ->
                if (show.feedId in seeds && dst !in seeds) recBySeeds.add(dst)
                if (dst in seeds && show.feedId !in seeds) recSeeds.add(show.feedId)
            }
        }

        val voteByEp = feedback.votes.mapNotNull { v -> v.episodeId?.let { it to v.vote } }.toMap()
        val prefCats = prefs.preferredCategories.map { it.trim().lowercase(Locale.US) }.toSet()

        val scored = ArrayList<RankedEpisode>(catalog.episodes.size)
        for (ep in catalog.episodes) {
            val show = showsById[ep.feedId] ?: continue
            val directVote = voteByEp[ep.episodeId]
            if (prefs.hideDownvotedEpisodes && directVote == "down") continue

            val reasons = mutableListOf<String>()
            val titleText = "${ep.title} ${show.title}".lowercase(Locale.US)
            val catText = show.categories.joinToString(" ").lowercase(Locale.US)
            val descText = "${ep.description} ${show.description}".lowercase(Locale.US)

            var topicScore = 0.0
            val matchedTopics = mutableListOf<String>()
            for (tRaw in prefs.topics) {
                val t = tRaw.trim().lowercase(Locale.US)
                if (t.isEmpty()) continue
                if (t in titleText || t in catText) {
                    topicScore += 1.6
                    matchedTopics.add(t)
                } else if (t in descText) {
                    topicScore += 0.9
                    matchedTopics.add(t)
                }
            }
            topicScore = min(topicScore, 6.0)
            if (matchedTopics.isNotEmpty()) {
                reasons.add("topics: " + matchedTopics.take(3).joinToString(", "))
            }

            val matchedCats = show.categories.filter { it.trim().lowercase(Locale.US) in prefCats }
            if (matchedCats.isNotEmpty()) {
                topicScore += 1.2 * matchedCats.size
                reasons.add("category: " + matchedCats.take(2).joinToString(", "))
            }

            var graphScore = 0.0
            when {
                show.feedId in seeds -> {
                    graphScore += 3.0
                    reasons.add(if (show.feedId in subscribedFeedIds) "subscribed" else "seed show")
                }
                show.feedId in recBySeeds -> {
                    graphScore += 2.5
                    reasons.add("in podroll")
                }
                show.feedId in recSeeds -> {
                    graphScore += 1.5
                    reasons.add("recommends seed")
                }
            }
            if (show.popularity > 0) {
                graphScore += 0.35 * ln(1.0 + show.popularity.toDouble())
            }

            var p20Score = 0.0
            val funding = ep.funding ?: show.funding
            if (prefs.preferFunding && funding != null && funding.url.isNotBlank()) {
                p20Score += 0.8
                reasons.add("funding tag")
            }
            if (prefs.preferV4v && (show.hasValue || ep.hasValue)) {
                p20Score += 0.5
                reasons.add("value4value")
            }

            var recencyScore = 0.0
            val pubSec = parseTimestampSec(ep.publishedIso)
            if (pubSec != null) {
                val ageDays = max(0.0, (nowEpochSec - pubSec) / 86400.0)
                recencyScore = clamp(2.0 * exp(-ageDays / 30.0), 0.0, 2.0)
            }

            var feedbackScore = 0.0
            if (directVote == "up") {
                feedbackScore += 4.0
                reasons.add("liked")
            } else if (directVote == "down") {
                feedbackScore -= 12.0
                reasons.add("disliked")
            }

            val lw = feedback.learnedWeights
            val showW = lw.shows[show.feedId.toString()] ?: 0.0
            if (showW != 0.0) {
                feedbackScore += clamp(2.5 * showW, -8.0, 8.0)
                reasons.add(String.format(Locale.US, "show fb (%+.1f)", showW))
            }
            val catW = show.categories.sumOf { lw.categories[it.trim().lowercase(Locale.US)] ?: 0.0 }
            if (catW != 0.0) {
                feedbackScore += clamp(1.2 * catW, -6.0, 6.0)
            }
            val authorW = lw.authors[show.author.trim().lowercase(Locale.US)] ?: 0.0
            if (authorW != 0.0) {
                feedbackScore += clamp(1.5 * authorW, -4.0, 4.0)
            }
            val epTokens = tokenize("${ep.title} ${show.title}")
            val tokW = epTokens.sumOf { lw.tokens[it] ?: 0.0 }
            if (tokW != 0.0) {
                feedbackScore += clamp(0.45 * tokW, -4.0, 4.0)
            }

            val total = topicScore + graphScore + p20Score + recencyScore + feedbackScore
            scored.add(
                RankedEpisode(
                    episode = ep,
                    show = show,
                    score = total,
                    reasons = reasons,
                    directVote = directVote
                )
            )
        }

        scored.sortWith(
            compareByDescending<RankedEpisode> { it.score }
                .thenByDescending { parseTimestampSec(it.episode.publishedIso) ?: 0L }
                .thenBy { it.episode.episodeId }
        )

        val maxPerShow = max(1, prefs.maxPerShow)
        val maxTotal = max(1, prefs.maxRecommendations)
        val counts = HashMap<Long, Int>()
        val selected = mutableListOf<RankedEpisode>()
        for (item in scored) {
            val c = counts[item.show.feedId] ?: 0
            if (c >= maxPerShow) continue
            counts[item.show.feedId] = c + 1
            selected.add(item)
            if (selected.size >= maxTotal) break
        }
        return selected
    }

    private fun parseTimestampSec(raw: String): Long? {
        if (raw.isBlank()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss z"
        )
        for (pat in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pat, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(raw)?.time?.div(1000L)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun clamp(v: Double, lo: Double, hi: Double): Double = max(lo, min(hi, v))
}
