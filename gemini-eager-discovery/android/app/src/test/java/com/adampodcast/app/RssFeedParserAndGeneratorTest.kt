package com.adampodcast.app

import com.adampodcast.app.data.RssFeedGenerator
import com.adampodcast.app.data.RssFeedParser
import com.adampodcast.app.model.FundingInfo
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import com.adampodcast.app.model.RankedEpisode
import com.adampodcast.app.model.UserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RssFeedParserAndGeneratorTest {
    @Test
    fun parsesFundingTagAndEmptyFallback() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"
                 xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
                 xmlns:podcast="https://podcastindex.org/namespace/1.0">
              <channel>
                <title>Test Show</title>
                <link>https://example.org</link>
                <description>Desc</description>
                <itunes:author>Host Name</itunes:author>
                <itunes:image href="https://example.org/art.jpg" />
                <podcast:funding url="https://example.org/support">Support the Show!</podcast:funding>
                <item>
                  <title>Ep 1</title>
                  <guid>g1</guid>
                  <pubDate>Fri, 11 Dec 2026 20:00:00 GMT</pubDate>
                  <itunes:duration>01:02:03</itunes:duration>
                  <enclosure url="https://example.org/ep1.mp3" length="999" type="audio/mpeg" />
                </item>
                <item>
                  <title>Ep 2</title>
                  <guid>g2</guid>
                  <podcast:funding url="https://example.org/blank"></podcast:funding>
                  <enclosure url="https://example.org/ep2.mp3" length="555" type="audio/mpeg" />
                </item>
              </channel>
            </rss>
        """.trimIndent()

        val parsed = RssFeedParser.parse(xml, "https://example.org/feed.xml")
        assertEquals("Test Show", parsed.show.title)
        assertNotNull(parsed.show.funding)
        assertEquals("Support the Show!", parsed.show.funding!!.displayLabel())
        assertEquals(2, parsed.episodes.size)
        assertEquals(3723, parsed.episodes[0].durationSec)
        assertEquals("Donate", parsed.episodes[1].funding!!.displayLabel())
    }

    @Test
    fun generatesValidRss20WithFunding() {
        val show = PodcastShow(
            feedId = 41504L,
            title = "No Agenda Show",
            author = "Adam Curry",
            feedUrl = "http://feed.nashownotes.com/rss.xml",
            funding = FundingInfo("https://noagendadonations.com", "")
        )
        val ep = PodcastEpisode(
            episodeId = 123L,
            guid = "na-123",
            feedId = 41504L,
            title = "Episode 1916",
            audioUrl = "https://example.org/na.mp3",
            durationSec = 5400,
            funding = show.funding
        )
        val xml = RssFeedGenerator.generate(
            listOf(RankedEpisode(ep, show, 12.5, listOf("seed show"))),
            UserPreferences()
        )
        assertTrue(xml.contains("<rss version=\"2.0\""))
        assertTrue(xml.contains("<podcast:funding url=\"https://noagendadonations.com\">Donate</podcast:funding>"))
        val reparsed = RssFeedParser.parse(xml, "http://localhost:8765/recommendations.xml")
        assertEquals(1, reparsed.episodes.size)
        assertEquals("https://example.org/na.mp3", reparsed.episodes[0].audioUrl)
    }
}
