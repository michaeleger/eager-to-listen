package com.adampodcast.app

import com.adampodcast.app.engine.RecommendationEngine
import com.adampodcast.app.model.CatalogData
import com.adampodcast.app.model.FeedbackState
import com.adampodcast.app.model.FundingInfo
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import com.adampodcast.app.model.UserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationEngineTest {
    private fun makeCatalog(): CatalogData {
        val linuxShow = PodcastShow(
            feedId = 100L,
            title = "Linux Lab",
            author = "Tux",
            categories = listOf("Technology", "News"),
            popularity = 40,
            funding = FundingInfo("https://example.org/linux", "Support Linux Lab"),
            hasValue = true,
            recommendsFeedIds = listOf(200L)
        )
        val gardenShow = PodcastShow(
            feedId = 200L,
            title = "Garden Hour",
            author = "Flora",
            categories = listOf("Leisure"),
            popularity = 5,
            funding = FundingInfo("https://example.org/garden", ""),
            recommendedByFeedIds = listOf(100L)
        )
        val cookShow = PodcastShow(
            feedId = 300L,
            title = "Cooking Basics",
            author = "Bob",
            categories = listOf("Food"),
            popularity = 5
        )
        return CatalogData(
            shows = listOf(linuxShow, gardenShow, cookShow),
            episodes = listOf(
                PodcastEpisode(
                    episodeId = 1001L,
                    feedId = 100L,
                    title = "Open Source Kernel 7",
                    publishedIso = "2026-12-20T12:00:00Z",
                    audioUrl = "https://example.org/1001.mp3",
                    funding = linuxShow.funding
                ),
                PodcastEpisode(
                    episodeId = 2001L,
                    feedId = 200L,
                    title = "Winter Compost",
                    publishedIso = "2026-12-19T12:00:00Z",
                    audioUrl = "https://example.org/2001.mp3",
                    funding = gardenShow.funding
                ),
                PodcastEpisode(
                    episodeId = 3001L,
                    feedId = 300L,
                    title = "Soup Night",
                    publishedIso = "2026-12-21T12:00:00Z",
                    audioUrl = "https://example.org/3001.mp3"
                )
            ),
            podrollEdges = listOf(100L to 200L)
        )
    }

    @Test
    fun fundingDisplayLabelFallback() {
        assertEquals("Support Linux Lab", FundingInfo("https://a.org", "Support Linux Lab").displayLabel())
        assertEquals("Donate", FundingInfo("https://a.org", "").displayLabel())
        assertEquals("Donate", FundingInfo("https://a.org", "   ").displayLabel())
    }

    @Test
    fun rankUsesTopicsAndPodroll() {
        val cat = makeCatalog()
        val prefs = UserPreferences(
            topics = listOf("linux", "open source"),
            preferredCategories = listOf("Technology"),
            seedFeedIds = listOf(100L),
            maxPerShow = 1
        )
        val ranked = RecommendationEngine.rank(cat, prefs, FeedbackState())
        assertEquals(1001L, ranked[0].episode.episodeId)
        assertEquals(2001L, ranked[1].episode.episodeId)
        assertEquals(3001L, ranked[2].episode.episodeId)
    }

    @Test
    fun thumbsUpAndDownAdjustRankings() {
        val cat = makeCatalog()
        val prefs = UserPreferences(
            topics = listOf("linux", "open source"),
            preferredCategories = listOf("Technology"),
            seedFeedIds = listOf(100L),
            hideDownvotedEpisodes = false,
            maxPerShow = 2
        )
        var fb = FeedbackState()
        val cookShow = cat.shows.first { it.feedId == 300L }
        val cookEp = cat.episodes.first { it.episodeId == 3001L }
        val linuxShow = cat.shows.first { it.feedId == 100L }
        val linuxEp = cat.episodes.first { it.episodeId == 1001L }

        val before = RecommendationEngine.rank(cat, prefs, fb).associateBy { it.episode.episodeId }
        fb = RecommendationEngine.recordVote(fb, "up", cookEp, cookShow)
        fb = RecommendationEngine.recordVote(fb, "down", linuxEp, linuxShow)
        val afterList = RecommendationEngine.rank(cat, prefs, fb)
        val after = afterList.associateBy { it.episode.episodeId }

        assertTrue(after[3001L]!!.score > before[3001L]!!.score)
        assertTrue(after[1001L]!!.score < before[1001L]!!.score)
        assertEquals(3001L, afterList[0].episode.episodeId)
    }

    @Test
    fun hideDownvotedEpisodeRemovesIt() {
        val cat = makeCatalog()
        val prefs = UserPreferences(hideDownvotedEpisodes = true)
        val gardenShow = cat.shows.first { it.feedId == 200L }
        val gardenEp = cat.episodes.first { it.episodeId == 2001L }
        val fb = RecommendationEngine.recordVote(FeedbackState(), "down", gardenEp, gardenShow)
        val ids = RecommendationEngine.rank(cat, prefs, fb).map { it.episode.episodeId }
        assertFalse(ids.contains(2001L))
    }
}
