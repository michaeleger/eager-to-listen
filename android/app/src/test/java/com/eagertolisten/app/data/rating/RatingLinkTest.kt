package com.eagertolisten.app.data.rating

import androidx.work.ListenableWorker.Result
import com.eagertolisten.app.parser.FeedParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RatingLinkTest {

    private val base = "https://script.google.com/macros/s/EXAMPLE/exec?a=r&p=ab12cd34&t=TOKEN-_1"

    /** suggestion_feed.xml is written by the real engine: see discover/test/contract.test.js. */
    private fun suggestedEpisode() = FeedParser()
        .parse(javaClass.classLoader!!.getResourceAsStream("suggestion_feed.xml")!!, "https://example.com/feed")
        .episodes.single()

    @Test
    fun findsTheRatingLinkInARealSuggestionFeed() {
        val link = RatingLink.find(suggestedEpisode().description)!!
        assertEquals("$base&s=like&o=json", link.urlFor(Rating.LIKE))
        assertEquals("$base&s=not_show&o=json", link.urlFor(Rating.WRONG_SHOW))
        assertEquals("$base&s=finished&f=1&o=json", link.finishedUrl())
        assertEquals("https://script.google.com/macros/s/EXAMPLE/exec", link.service)
    }

    @Test
    fun suggestedEpisodesKeepTheCreatorsAudioAndSupportLink() {
        val episode = suggestedEpisode()
        assertEquals("https://cdn.show.example/1.mp3?a=1&b=2", episode.audioUrl)
        assertEquals("https://show.example/support", episode.fundingUrl)
        assertEquals(3723L, episode.durationSeconds)
    }

    @Test
    fun ordinaryOrUnsafeNotesHaveNoRating() {
        assertNull(RatingLink.find(null))
        assertNull(RatingLink.find("<a href=\"https://example.com/?s=like\">Rate us</a>"))
        assertNull(RatingLink.find("Text that only mentions #etl-rate"))
        assertNull(RatingLink.find("<a href=\"http://example.com/?t=1&s=like#etl-rate\">not https</a>"))
        assertNull(RatingLink.find("<a href=\"https://example.com/?s=like#etl-rate\">no episode code</a>"))
    }

    @Test
    fun progressIsAPlainFractionInEveryLanguage() {
        val link = RatingLink("$base")
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("$base&s=left&f=0.07&o=json", link.leftUrl(0.0799))
            assertEquals("$base&s=left&f=1.00&o=json", link.leftUrl(1.4))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun eachEpisodeRemembersItsOwnRating() {
        assertNotEquals(RatingLink("https://x.example/?t=1").key, RatingLink("https://x.example/?t=2").key)
        assertEquals(Rating.WRONG_TOPIC, Rating.fromCode("not_topic"))
        assertNull(Rating.fromCode("nonsense"))
    }

    @Test
    fun onlyAJsonYesCountsAsDelivered() {
        assertEquals(Result.success(), RatingWorker.outcome(200, """{"ok":true,"message":"Not for me"}""", 0))
        assertEquals(Result.failure(), RatingWorker.outcome(200, """{"ok":false}""", 0))
        assertEquals("Google's error page is a 200 too", Result.retry(), RatingWorker.outcome(200, "<!DOCTYPE html><title>Error</title>", 0))
        assertEquals(Result.retry(), RatingWorker.outcome(503, "", 3))
        assertEquals(Result.failure(), RatingWorker.outcome(503, "", 99))
    }
}
