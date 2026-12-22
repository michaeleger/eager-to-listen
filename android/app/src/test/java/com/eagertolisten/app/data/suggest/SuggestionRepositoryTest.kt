package com.eagertolisten.app.data.suggest

import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.model.EpisodeId
import com.eagertolisten.app.data.model.Podcast
import com.eagertolisten.app.domain.suggest.Signal
import com.eagertolisten.app.domain.suggest.Topic
import com.eagertolisten.app.parser.ParsedFeed
import com.eagertolisten.app.ui.viewmodel.SearchResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class SuggestionRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val history = Topic.byId("history")!!
    private val food = Topic.byId("food")!!

    private val catalog = (1..20).map { result("History Show $it", "history", "https://h$it.example/feed") } +
        (1..20).map { result("Food Show $it", "food", "https://f$it.example/feed") }
    private var online = true
    private val feedsRead = mutableListOf<String>()
    private var followed = emptyList<Podcast>()
    private var languageOf: (String) -> String = { "en-us" }

    private fun result(title: String, category: String, url: String) = SearchResult(title, "By $title", url, "", listOf(category))

    private fun show(url: String, title: String, category: String = "") =
        Podcast(id = url, title = title, feedUrl = url, artworkUrl = "", author = "", description = "", category = category)

    private fun episode(show: Podcast, n: Int, title: String = "Part $n", ageDays: Long = n.toLong(), seconds: Long = 1800) = Episode(
        id = EpisodeId.of(show.id, "g$n", ""), podcastId = show.id, podcastTitle = show.title, title = title,
        audioUrl = "${show.id}/$n.mp3", publishedAt = now - ageDays * day, durationSeconds = seconds, valueJson = "{\"type\":\"lightning\"}", link = "https://x.example/$n"
    )

    private fun finder() = CandidateFinder(
        lookUp = { topic -> catalog.filter { it.genres.single() == topic.id } },
        readFeed = { url ->
            feedsRead += url
            val listed = catalog.first { it.feedUrl == url }
            val show = show(url, listed.title, listed.genres.single())
            if (online) ParsedFeed(show, (1..12).map { episode(show, it) }, language = languageOf(url)) else null
        },
        languages = setOf("en"),
        random = Random(3)
    )

    private fun TestScope.repository(file: File = File(folder.root, "s/state.json")) = SuggestionRepository(
        file, finder(), knownShows = { followed }, now = { now }, random = Random(5), scope = this
    )

    @Test
    fun `asks nothing of the network until topics are chosen`() = runTest {
        val r = repository()
        r.load()
        r.nextPick()
        advanceUntilIdle()
        assertTrue(feedsRead.isEmpty())
        assertNull(r.state.value!!.current)
    }

    @Test
    fun `suggests playable episodes, never the same one twice, and reads few feeds at a time`() = runTest {
        val r = repository()
        r.setTopics(listOf(history))
        r.nextPick()
        assertTrue("${feedsRead.size}", feedsRead.size <= CandidateFinder.SHOWS_PER_SEARCH)
        val first = r.state.value!!.current!!
        assertEquals("Matches your interest in history.", first.why)
        assertEquals(first.episodeId, first.candidate!!.episode.id)
        repeat(30) { r.nextPick(); advanceUntilIdle() }
        val s = r.state.value!!
        assertEquals(31, s.picks.map { it.episodeId }.toSet().size)
        assertTrue(s.picks.all { "topic:history" in it.features })
        assertTrue("only the current one is kept whole", s.picks.drop(1).all { it.candidate == null })
        assertTrue(s.pool.size <= 40)
    }

    @Test
    fun `everything survives a restart`() = runTest {
        val file = File(folder.root, "s/state.json")
        val r = repository(file)
        r.setTopics(listOf(history, Topic.custom("Fly fishing")!!))
        r.nextPick()
        r.record(r.state.value!!.current!!.id, Signal.LEFT, 0.25)
        r.record(r.state.value!!.current!!.id, Signal.WRONG_LENGTH)
        advanceUntilIdle()
        val before = r.state.value!!
        // updatedAt is when the episode row was made, which isn't kept or needed
        fun SuggestionState.normal() = copy(
            pool = pool.map { it.normal() }, picks = picks.map { p -> p.copy(candidate = p.candidate?.normal()) }
        )
        assertEquals(before.normal(), repository(file).load().normal())
        assertEquals("Fly fishing".lowercase(), before.topics[1].label.lowercase())
    }

    private fun Candidate.normal() = copy(show = show.copy(subscribedAt = 0), episode = episode.copy(updatedAt = 0))

    @Test
    fun `a damaged file starts over instead of crashing`() = runTest {
        val file = File(folder.root, "state.json").apply { writeText("{\"topics\": [\"hist") }
        assertEquals(SuggestionState(), repository(file).load())
    }

    @Test
    fun `followed and removed shows are never suggested`() = runTest {
        followed = catalog.filter { it.genres.single() == "history" }.drop(4).mapIndexed { i, s ->
            show(s.feedUrl.replace("https", "http") + "/", s.title).copy(unsubscribedAt = if (i % 2 == 0) 5L else null)
        }
        val r = repository()
        r.setTopics(listOf(history))
        repeat(12) { r.nextPick(); advanceUntilIdle() }
        val allowed = (1..4).map { "h$it.example/feed" }.toSet()
        assertTrue(r.state.value!!.picks.all { it.showKey in allowed })
        assertTrue(feedsRead.all { it.removePrefix("https://") in allowed })
    }

    @Test
    fun `a show marked wrong never comes back`() = runTest {
        val r = repository()
        r.setTopics(listOf(history))
        r.nextPick()
        val refused = r.state.value!!.current!!
        r.record(refused.id, Signal.WRONG_SHOW)
        repeat(40) { r.nextPick(); advanceUntilIdle() }
        assertEquals(1, r.state.value!!.picks.count { it.showKey == refused.showKey })
    }

    @Test
    fun `disliking a topic makes it rarer`() = runTest {
        val r = repository()
        r.setTopics(listOf(history, food))
        repeat(30) {
            r.nextPick()
            advanceUntilIdle()
            val p = r.state.value!!.current!!
            r.record(p.id, if ("topic:food" in p.features) Signal.WRONG_TOPIC else Signal.LIKE)
        }
        val late = r.state.value!!.picks.take(15)
        assertTrue("${late.count { "topic:food" in it.features }} of 15", late.count { "topic:food" in it.features } <= 3)
        val (more, less) = r.learnedSoFar()
        assertEquals(listOf(history), more)
        assertEquals(listOf(food), less)
    }

    @Test
    fun `listening counts for suggested episodes only, and finishing sticks`() = runTest {
        val r = repository()
        r.setTopics(listOf(history))
        r.nextPick()
        val p = r.state.value!!.current!!
        r.recordListening(episode(show("https://other.example", "Other"), 1), null)
        assertTrue(r.state.value!!.feedback.isEmpty())
        r.recordListening(p.candidate!!.episode, 450)
        assertEquals(0.25, r.state.value!!.feedback.single().fraction!!, 1e-9)
        r.recordListening(p.candidate!!.episode, null)
        r.recordListening(p.candidate!!.episode, 20)
        assertEquals(Signal.FINISHED, r.state.value!!.feedback.single().signal)
    }

    @Test
    fun `offline says so, and holds nothing against the shows`() = runTest {
        online = false
        val r = repository()
        r.setTopics(listOf(history))
        r.nextPick()
        advanceUntilIdle()
        assertTrue(r.problem.value!!.contains("connection"))
        assertFalse(r.isLooking.value)
        assertTrue(r.state.value!!.visited.isEmpty())
        online = true
        r.nextPick()
        assertNull(r.problem.value)
        assertNotNull(r.state.value!!.current)
    }

    @Test
    fun `shows in a language the listener doesn't use are left out`() = runTest {
        languageOf = { if (it.contains("//h1")) "en" else "de" }
        val r = repository()
        r.setTopics(listOf(history))
        repeat(10) { r.nextPick(); advanceUntilIdle() }
        assertTrue(r.state.value!!.picks.all { it.showKey.startsWith("h1") })
    }

    @Test
    fun `a topic with one show keeps going on its back catalog`() = runTest {
        followed = catalog.filter { it.genres.single() == "history" }.drop(1).map { show(it.feedUrl, it.title) }
        val r = repository()
        r.setTopics(listOf(history))
        repeat(8) { r.nextPick(); advanceUntilIdle() }
        assertEquals(8, r.state.value!!.picks.map { it.episodeId }.toSet().size)
    }

    @Test
    fun `changing topics drops what no longer fits`() = runTest {
        val r = repository()
        r.setTopics(listOf(history))
        r.nextPick()
        advanceUntilIdle()
        r.setTopics(listOf(food))
        r.nextPick()
        assertTrue("topic:food" in r.state.value!!.current!!.features)
    }

    @Test
    fun `forgetting leaves nothing behind`() = runTest {
        val file = File(folder.root, "s/state.json")
        val r = repository(file)
        r.setTopics(listOf(history))
        r.nextPick()
        advanceUntilIdle()
        assertTrue(file.exists())
        r.forget()
        assertFalse(file.exists())
        assertEquals(SuggestionState(), r.state.value)
    }

    @Test
    fun `skips trailers, short clips, live streams and old news`() {
        val s = show("https://a.example", "A")
        val f = finder()
        val chosen = f.chooseEpisodes(
            listOf(
                episode(s, 1, "Season 2 Trailer"), episode(s, 2, seconds = 90), episode(s, 3).copy(isLive = true),
                episode(s, 4, ageDays = -1), episode(s, 5).copy(audioUrl = ""), episode(s, 6, seconds = 0)
            ), "history", now
        )
        assertEquals(listOf("Part 6"), chosen.map { it.title })
        assertEquals(listOf("Part 1", "Part 2"), f.chooseEpisodes((1..12).map { episode(s, it) }, "news", now).map { it.title })
        assertTrue(f.chooseEpisodes(listOf(episode(s, 9)), "news, politics", now).isEmpty())
    }

    @Test
    fun `one publisher's near-copies don't fill the list`() {
        val copies = (1..50).map { result("City $it News", "news", "https://c$it.example/feed").copy(author = "One Network") }
        val finder = CandidateFinder({ copies + catalog.take(3).map { it.copy(genres = listOf("news")) } }, { null }, setOf("en"), Random(1))
        val chosen = finder.chooseShows(listOf(Topic.byId("news")!!), com.eagertolisten.app.domain.suggest.TasteEngine.learn(emptyList(), emptyMap()), emptySet())
        assertEquals(4, chosen.size)
        assertEquals(1, chosen.count { it.author == "One Network" })
    }

    @Test
    fun `topics are guessed from followed shows`() = runTest {
        followed = listOf(show("https://1", "Cooking with Ann", "Food"), show("https://2", "Chef Talk", "Arts, Food"), show("https://3", "Old Kings", "History"))
        val guessed = repository().topicsFromFollowedShows()
        assertEquals(food, guessed.first())
        assertTrue(history in guessed)
    }

    @Test
    fun `saved state holds a verdict once, whatever the order of taps`() {
        val s = SuggestionState().with(com.eagertolisten.app.domain.suggest.Feedback("p", Signal.LIKE))
            .with(com.eagertolisten.app.domain.suggest.Feedback("p", Signal.FOLLOW))
            .with(com.eagertolisten.app.domain.suggest.Feedback("p", Signal.DISLIKE))
        assertEquals(listOf(Signal.FOLLOW, Signal.DISLIKE), s.feedback.map { it.signal })
        assertNotEquals(s, SuggestionState())
        assertEquals(s, SuggestionState.fromJson(JSONObject(s.toJson().toString())))
    }
}
