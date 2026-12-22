package com.eagertolisten.app.domain.suggest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

class TasteEngineTest {

    /** taste_vectors.json holds the answers of discover/src/Engine.js; see discover/test/vectors.test.js. */
    @Test
    fun `gives the same answers as the original engine`() {
        val v = JSONObject(javaClass.getResource("/taste_vectors.json")!!.readText())
        val matchers = v.getJSONArray("topics").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { TopicMatcher(it.getString("name"), it.getString("keywords").split(',')) }
        }
        val pool = v.getJSONArray("pool").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { c ->
            val e = c.getJSONObject("episode")
            val s = c.getJSONObject("show")
            val features = TasteEngine.episodeFeatures(
                matchers, e.getString("title"), e.getString("description"), e.getLong("durationSec"), e.getString("fundingUrl").isNotEmpty(),
                s.getString("feedUrl"), s.getString("title"), s.getString("categories"), s.getString("description")
            )
            assertSame(e.getString("title"), numbers(c.getJSONObject("features")), features)
            CandidateFacts(e.getString("guid"), e.getString("audioUrl"), s.getString("feedUrl"), s.getString("categories"), e.getLong("published"), features)
        }
        val feedback = v.getJSONArray("events").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .map { Feedback(it.getString("pick"), Signal.fromCode(it.getString("signal"))!!, it.get("value").toString().toDoubleOrNull()) }
        val taste = TasteEngine.learn(TasteEngine.observations(pool.associate { it.episodeId to it.features }, feedback), numbers(v.getJSONObject("priors")))
        val weights = numbers(v.getJSONObject("weights"))
        assertSame("weights", weights, weights.mapValues { taste.weight(it.key) })

        val random = v.getJSONArray("random").let { a -> (0 until a.length()).map { a.getDouble(it) } }.iterator()
        val seen = HashSet<String>()
        val recent = ArrayDeque<PastPick>()
        val draws = v.getJSONArray("draws")
        for (i in 0 until draws.length()) {
            val expected = draws.getJSONObject(i)
            val draw = TasteEngine.draw(pool, taste, recent, seen, v.getLong("now"), random::next) { it }!!
            val c = pool[draw.index]
            assertEquals("draw $i", expected.getString("id"), c.episodeId)
            assertEquals(expected.getDouble("expected"), draw.expected, 1e-9)
            assertEquals(expected.getBoolean("wildcard"), draw.isWildcard)
            assertEquals(expected.getString("why"), draw.why)
            seen += c.episodeId
            recent.addFirst(PastPick(c.showKey, c.features))
        }
        assertFalse("the original drew exactly as many random numbers", random.hasNext())
    }

    @Test
    fun `learns made-up listeners' tastes, with and without reasons`() {
        fun share(mode: String) = (0 until 40).flatMap { simulate(it, mode).drop(30) }.average()
        val random = share("random")
        val thumbs = share("thumbs")
        val reasons = share("reasons")
        assertTrue("random $random, thumbs $thumbs", thumbs > random + 0.2)
        assertTrue("random $random, reasons $reasons", reasons > random + 0.2)
    }

    /** One listener with fixed hidden tastes and 60 picks: 1 for each they liked, else 0. */
    private fun simulate(seed: Int, mode: String): List<Int> {
        val r = Random(seed)
        val gauss = { sqrt(-2 * ln(1 - r.nextDouble())) * cos(2 * PI * r.nextDouble()) }
        val topics = List(8) { gauss() * 0.6 }
        val hosts = List(60) { gauss() * 0.45 }
        val showTopics = List(60) { listOf(it % 8, r.nextInt(8)).distinct() }
        val picks = linkedMapOf<String, Features>()
        val feedback = mutableListOf<Feedback>()
        val recent = ArrayDeque<PastPick>()
        return List(60) { round ->
            val shows = List(80) { r.nextInt(60) }
            val pool = shows.mapIndexed { i, s ->
                CandidateFacts("$round-$i", "a$round-$i", "s$s", "", 0, linkedMapOf("bias" to 1.0, "show:s$s" to 1.0) + showTopics[s].associate { "topic:$it" to 0.7 })
            }
            val index = if (mode == "random") r.nextInt(80) else TasteEngine.draw(
                pool, TasteEngine.learn(TasteEngine.observations(picks, feedback), emptyMap()), recent, emptySet(), 0, r::nextDouble
            ) { it }!!.index
            val s = shows[index]
            val fit = showTopics[s].sumOf { topics[it] * 0.7 }
            val liked = fit + hosts[s] + gauss() * 0.3 > 0
            picks[pool[index].episodeId] = pool[index].features
            recent.addFirst(PastPick("s$s", pool[index].features))
            feedback += Feedback(
                pool[index].episodeId,
                when {
                    liked -> Signal.LIKE
                    mode == "reasons" -> if (fit > hosts[s]) Signal.WRONG_SHOW else Signal.WRONG_TOPIC
                    else -> Signal.DISLIKE
                }
            )
            if (liked) 1 else 0
        }
    }

    @Test
    fun `nothing to choose from gives nothing`() {
        assertNull(TasteEngine.draw(emptyList(), TasteEngine.learn(emptyList(), emptyMap()), emptyList(), emptySet(), 0, { 0.5 }) { it })
    }

    @Test
    fun `a show in the topic's category counts even when no keyword is mentioned`() {
        val history = Topic.byId("history")!!.matcher
        assertTrue("history" in TopicMatcher.match(listOf(history), show = "The Rest", categories = "Society, History"))
        assertTrue(TopicMatcher.match(listOf(history), show = "The Rest", categories = "Society").isEmpty())
    }

    @Test
    fun `typed topics are cleaned up and survive being saved by id`() {
        val topic = Topic.custom("  Fly   fishing* ( ")!!
        assertEquals("Fly fishing", topic.label)
        assertEquals("fly fishing", Topic.byId(topic.id)!!.keywords.single())
        assertTrue(topic.id in TopicMatcher.match(listOf(topic.matcher), title = "Fly fishing in Montana"))
        assertNull(Topic.custom(" ()* "))
        // Characters that mean something to a regular expression or a search query stay harmless
        assertEquals(1, TopicMatcher.match(listOf(Topic.custom("c++")!!.matcher), title = "Why C++ won").size)
    }

    @Test
    fun `every built-in topic is distinct and finds itself`() {
        assertEquals(Topic.BUILT_IN.size, Topic.BUILT_IN.map { it.id }.toSet().size)
        Topic.BUILT_IN.forEach { t -> assertTrue(t.id, t.id in TopicMatcher.match(listOf(t.matcher), title = t.keywords.first().removeSuffix("*"))) }
    }

    private fun numbers(o: JSONObject): Map<String, Double> = o.keys().asSequence().associateWith { o.getDouble(it) }

    private fun assertSame(what: String, expected: Map<String, Double>, actual: Map<String, Double>) {
        assertEquals(what, expected.keys, actual.keys)
        expected.forEach { (k, x) -> assertEquals("$what $k", x, actual.getValue(k), 1e-9) }
    }
}
