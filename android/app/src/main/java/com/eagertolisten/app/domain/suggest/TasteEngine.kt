package com.eagertolisten.app.domain.suggest

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Feature name to strength, e.g. "topic:history" to 0.8. Order matters only for reproducible tests. */
typealias Features = Map<String, Double>

/** Something the listener did with a suggestion. [code] is what gets saved. */
enum class Signal(val code: String, internal val group: Group) {
    LIKE("like", Group.VERDICT),
    DISLIKE("dislike", Group.VERDICT),
    WRONG_TOPIC("not_topic", Group.VERDICT),
    WRONG_SHOW("not_show", Group.VERDICT),
    WRONG_LENGTH("too_long", Group.VERDICT),
    HEARD("heard", Group.VERDICT),
    FOLLOW("follow", Group.FOLLOW),
    FINISHED("finished", Group.PROGRESS),
    LEFT("left", Group.PROGRESS);

    internal enum class Group { VERDICT, FOLLOW, PROGRESS }

    val isVerdict: Boolean get() = group == Group.VERDICT

    companion object {
        fun fromCode(code: String?): Signal? = entries.firstOrNull { it.code == code }
    }
}

/** [fraction] is how much was played, 0 to 1; only used by [Signal.LEFT]. */
data class Feedback(val pickId: String, val signal: Signal, val fraction: Double? = null)

data class Observation(val features: Features, val reward: Double, val weight: Double)

/** What the engine needs to know about an episode it might suggest. */
data class CandidateFacts(
    val episodeId: String,
    val audioUrl: String,
    val showKey: String,
    val categories: String,
    val publishedAt: Long,
    val features: Features
)

data class PastPick(val showKey: String, val features: Features)

data class Draw(val index: Int, val expected: Double, val isWildcard: Boolean, val why: String)

/**
 * Picks one episode at a time and learns from what the listener says about it. Pure functions: no
 * Android, network, storage or clock, so it can be tested against the original in /discover.
 *
 * How it learns: Bayesian linear regression over features of an episode (its topics, show and
 * length). Each pick is a Thompson sample: draw one plausible version of the listener's taste from
 * what is known so far, then take the best episode for that version. Uncertain things get tried now
 * and then; disproved things fade.
 *
 * This is a port of `discover/src/Engine.js`, which also holds the simulations behind the numbers
 * here. `TasteEngineTest` checks both give the same answers: change them together.
 */
object TasteEngine {
    private const val NOISE_VARIANCE = 0.25
    private const val DAY_MS = 86_400_000L

    /** 1 is textbook Thompson sampling, 0 always plays safe. See discover/test/simulation.js. */
    const val EXPLORATION = 0.2
    const val SHOW_COOLDOWN_PICKS = 6
    const val NEWS_MAX_AGE_DAYS = 7

    /** How far each kind of feature may drift from its starting weight before any feedback. */
    private fun priorSd(feature: String): Double = when (feature.substringBefore(':')) {
        "topic", "show" -> 0.35
        "len" -> 0.2
        "src" -> 0.12
        "fmt" -> 0.15
        "bias" -> 0.25
        else -> 0.15
    }

    // ---------- Features ----------

    private val TAGS = Regex("<[^>]+>")
    private val SCRIPTS = Regex("<(script|style)[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE)
    private val ENTITIES = Regex("&(#x[0-9a-f]+|#\\d+|amp|lt|gt|quot|apos|nbsp);", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("\\s+")
    private val INTERVIEW = Regex(
        "\\b(interview|joins (us|me)|sits down with|talks? (with|to)|in conversation with|my guest|guest:)",
        RegexOption.IGNORE_CASE
    )
    private val NEWS_SHOW = Regex("\\b(news|daily|sports)\\b", RegexOption.IGNORE_CASE)

    fun plainText(html: String): String =
        ENTITIES.replace(TAGS.replace(SCRIPTS.replace(html, " "), " ")) { m ->
            val e = m.groupValues[1].lowercase()
            when {
                e.startsWith("#") -> {
                    val code = if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull()
                    if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else ""
                }
                else -> when (e) { "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; else -> " " }
            }
        }.replace(SPACES, " ").trim()

    fun lengthBucket(seconds: Long): String? {
        if (seconds <= 0) return null
        val minutes = seconds / 60.0
        return when {
            minutes < 20 -> "under20"
            minutes < 45 -> "20to45"
            minutes < 90 -> "45to90"
            else -> "over90"
        }
    }

    fun isNewsShow(categories: String): Boolean = NEWS_SHOW.containsMatchIn(categories)

    fun showFeatures(topics: List<TopicMatcher>, showKey: String, title: String, author: String, categories: String, description: String): Features =
        linkedMapOf("bias" to 1.0).apply {
            TopicMatcher.match(topics, show = "$title $author", showText = "$categories $description", categories = categories)
                .forEach { (id, strength) -> put("topic:$id", strength) }
            put("show:$showKey", 1.0)
        }

    fun episodeFeatures(
        topics: List<TopicMatcher>,
        title: String,
        notes: String,
        durationSeconds: Long,
        listenerSupported: Boolean,
        showKey: String,
        showTitle: String,
        categories: String,
        showDescription: String
    ): Features = linkedMapOf("bias" to 1.0).apply {
        TopicMatcher.match(
            topics, title = title, text = plainText(notes).take(1500),
            show = showTitle, showText = "$categories $showDescription", categories = categories
        ).forEach { (id, strength) -> put("topic:$id", strength) }
        put("show:$showKey", 1.0)
        lengthBucket(durationSeconds)?.let { put("len:$it", 1.0) }
        if (INTERVIEW.containsMatchIn("$title $notes")) put("fmt:interview", 1.0)
        if (listenerSupported) put("fmt:listener_supported", 1.0)
    }

    // ---------- Learning ----------

    private class Lesson(val scope: String?, val reward: Double, val weight: Double)

    /** A reason is a dislike plus detail: extra blame on the part named, a little credit to the rest. */
    private fun lessonsFor(feedback: Feedback): List<Lesson> {
        val dislike = Lesson(null, -0.7, 0.7)
        return when (feedback.signal) {
            Signal.LIKE -> listOf(Lesson(null, 1.0, 1.0))
            Signal.DISLIKE -> listOf(dislike)
            Signal.WRONG_TOPIC -> listOf(dislike, Lesson("topic", -0.7, 1.0), Lesson("show", 0.0, 0.3))
            Signal.WRONG_SHOW -> listOf(dislike, Lesson("show", -0.7, 1.0), Lesson("topic", 0.0, 0.3))
            Signal.WRONG_LENGTH -> listOf(dislike, Lesson("len", -0.7, 1.0), Lesson("topic", 0.0, 0.3))
            Signal.HEARD -> listOf(Lesson("topic", 0.4, 0.4))
            Signal.FOLLOW -> listOf(Lesson(null, 1.0, 1.0), Lesson("show", 1.0, 1.0))
            Signal.FINISHED -> listOf(Lesson(null, 0.6, 0.5))
            Signal.LEFT -> {
                val f = feedback.fraction ?: return emptyList()
                listOf(
                    when {
                        f < 0.1 -> Lesson(null, -0.2, 0.2) // barely started: maybe just the wrong moment
                        f < 0.5 -> Lesson(null, -0.4, 0.4)
                        f < 0.9 -> Lesson(null, 0.1, 0.2)
                        else -> Lesson(null, 0.6, 0.5)
                    }
                )
            }
        }
    }

    /**
     * Turns saved feedback (oldest first) into evidence. Per pick, the latest verdict counts, following
     * the show counts on top, and listening progress only speaks when the listener hasn't.
     */
    fun observations(picks: Map<String, Features>, feedback: List<Feedback>): List<Observation> {
        val byPick = linkedMapOf<String, MutableMap<Signal.Group, Feedback>>()
        feedback.forEach { if (it.pickId in picks) byPick.getOrPut(it.pickId) { mutableMapOf() }[it.signal.group] = it }
        return byPick.flatMap { (id, said) ->
            val spoken = listOfNotNull(said[Signal.Group.VERDICT], said[Signal.Group.FOLLOW])
            spoken.ifEmpty { listOfNotNull(said[Signal.Group.PROGRESS]) }.flatMap(::lessonsFor).mapNotNull { lesson ->
                val scoped = picks.getValue(id).filterKeys { lesson.scope == null || it.substringBefore(':') == lesson.scope }
                if (scoped.isEmpty()) null else Observation(scoped, lesson.reward, lesson.weight)
            }
        }
    }

    /** What is known about the listener's taste: a best guess per feature, and how sure it is. */
    class Taste internal constructor(
        private val names: List<String>,
        private val index: Map<String, Int>,
        private val cholesky: Array<DoubleArray>,
        private val mean: DoubleArray,
        private val priors: Map<String, Double>
    ) {
        fun weight(feature: String): Double = index[feature]?.let { mean[it] } ?: priors[feature] ?: 0.0

        /** How far feedback has moved this feature from where it started. */
        fun shift(feature: String): Double = weight(feature) - (priors[feature] ?: 0.0)

        /** One plausible version of the listener's taste, as feature to weight. */
        fun sample(random: () -> Double, exploration: Double = EXPLORATION): (String) -> Double {
            val offsets = backSolve(cholesky, DoubleArray(names.size) { exploration * gaussian(random) })
            val untried = HashMap<String, Double>()
            return { f ->
                index[f]?.let { mean[it] + offsets[it] }
                    ?: untried.getOrPut(f) { (priors[f] ?: 0.0) + exploration * priorSd(f) * gaussian(random) }
            }
        }
    }

    /** [priors] is the starting weight of each feature the listener asked for. */
    fun learn(observations: List<Observation>, priors: Map<String, Double>): Taste {
        val index = linkedMapOf<String, Int>()
        observations.forEach { o -> o.features.keys.forEach { index.getOrPut(it) { index.size } } }
        val names = index.keys.toList()
        val a = Array(names.size) { DoubleArray(names.size) }
        val b = DoubleArray(names.size)
        names.forEachIndexed { i, name ->
            val precision = 1 / (priorSd(name) * priorSd(name))
            a[i][i] = precision
            b[i] = precision * (priors[name] ?: 0.0)
        }
        observations.forEach { o ->
            val k = o.weight / NOISE_VARIANCE
            o.features.forEach { (f, x) ->
                val row = index.getValue(f)
                b[row] += k * o.reward * x
                o.features.forEach { (g, y) -> a[row][index.getValue(g)] += k * x * y }
            }
        }
        val l = cholesky(a)
        return Taste(names, index, l, backSolve(l, forwardSolve(l, b)), priors)
    }

    fun score(features: Features, weight: (String) -> Double): Double {
        var sum = 0.0
        features.forEach { (f, x) -> sum += x * weight(f) }
        return sum
    }

    // ---------- Picking ----------

    /**
     * Draws one episode from [pool], or null if nothing is left. [recent] is past picks, newest first;
     * [seen] holds episode IDs and audio addresses already suggested.
     */
    fun draw(
        pool: List<CandidateFacts>,
        taste: Taste,
        recent: List<PastPick>,
        seen: Set<String>,
        now: Long,
        random: () -> Double,
        topicLabel: (String) -> String
    ): Draw? {
        val cooling = recent.take(SHOW_COOLDOWN_PICKS).mapTo(HashSet()) { it.showKey }
        val tired = HashMap<String, Double>()
        recent.take(3).forEach { p -> p.features.keys.filter { it.startsWith("topic:") }.forEach { tired[it] = (tired[it] ?: 0.0) + 0.1 } }

        val open = pool.indices.filter { i ->
            val c = pool[i]
            c.episodeId !in seen && c.audioUrl !in seen &&
                !(isNewsShow(c.categories) && now - c.publishedAt > NEWS_MAX_AGE_DAYS * DAY_MS)
        }
        // Rather than run dry, bring back a recent show when nothing else is left
        val choices = open.filter { pool[it].showKey !in cooling }.ifEmpty { open }
        if (choices.isEmpty()) return null

        val mood = taste.sample(random)
        // One after the other: the sample draws random numbers as it meets new features
        val sampled = choices.map { i ->
            val features = pool[i].features
            score(features, mood) - score(features) { tired[it] ?: 0.0 }
        }
        val expected = choices.map { score(pool[it].features, taste::weight) }
        val best = sampled.indices.maxByOrNull { sampled[it] } ?: return null
        val wildcard = choices.size >= 8 && expected.count { it > expected[best] } > choices.size * 0.5
        val picked = choices[best]
        return Draw(picked, expected[best], wildcard, explain(pool[picked].features, taste, wildcard, topicLabel))
    }

    private fun explain(features: Features, taste: Taste, wildcard: Boolean, topicLabel: (String) -> String): String {
        val drivers = features.filterKeys { it.startsWith("topic:") }
            .map { (f, x) -> f to x * taste.weight(f) }
            .filter { it.second > 0.03 }.sortedByDescending { it.second }.take(2)
        // Name only what drove the pick
        val named = if (drivers.size == 2 && drivers[1].second < drivers[0].second * 0.6) drivers.take(1) else drivers
        return when {
            wildcard -> "Wild card: not an obvious match, so your answer teaches it a lot."
            named.isNotEmpty() -> "Matches your interest in " + named.joinToString(" and ") { topicLabel(it.first.removePrefix("topic:")) } + "."
            else -> "Something new, to find out if it fits."
        }
    }

    // ---------- Arithmetic ----------

    private fun gaussian(random: () -> Double): Double = sqrt(-2 * ln(1 - random())) * cos(2 * PI * random())

    private fun cholesky(a: Array<DoubleArray>): Array<DoubleArray> {
        val l = Array(a.size) { DoubleArray(a.size) }
        for (i in a.indices) for (j in 0..i) {
            var s = a[i][j]
            for (k in 0 until j) s -= l[i][k] * l[j][k]
            l[i][j] = if (i == j) sqrt(max(s, 1e-9)) else s / l[j][j]
        }
        return l
    }

    private fun forwardSolve(l: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val y = DoubleArray(b.size)
        for (i in b.indices) {
            var s = b[i]
            for (k in 0 until i) s -= l[i][k] * y[k]
            y[i] = s / l[i][i]
        }
        return y
    }

    private fun backSolve(l: Array<DoubleArray>, y: DoubleArray): DoubleArray {
        val x = DoubleArray(y.size)
        for (i in y.indices.reversed()) {
            var s = y[i]
            for (k in i + 1 until y.size) s -= l[k][i] * x[k]
            x[i] = s / l[i][i]
        }
        return x
    }
}

/** Recognises one topic in a show or episode. Built from [Topic]. */
class TopicMatcher(val id: String, keywords: List<String>, categories: List<String> = emptyList()) {
    private val words: Regex? = keywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
        ?.joinToString("|") { k ->
            // A trailing * matches any word ending
            k.removeSuffix("*").trim().split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) } + if (k.endsWith("*")) "[a-z0-9]*" else ""
        }?.let { Regex("(?:^|[^a-z0-9])($it)(?![a-z0-9])", RegexOption.IGNORE_CASE) }
    private val categories = categories.map { it.lowercase() }

    /** Distinct keywords found, so one repeated word can't dominate. */
    private fun hits(text: String): Int =
        if (words == null || text.isEmpty()) 0 else words.findAll(text).mapTo(HashSet()) { it.groupValues[1].lowercase() }.size

    private fun strength(title: String, text: String, show: String, showText: String, showCategories: List<String>): Double {
        val inCategory = if (categories.any { it in showCategories }) IN_CATEGORY else 0.0
        return min(
            hits(title) + min(hits(text) * 0.35, 1.0) + hits(show) * 0.6 + max(min(hits(showText) * 0.25, 0.5), inCategory),
            1.0
        )
    }

    companion object {
        /** One passing mention in the notes is not a topic. */
        private const val THRESHOLD = 0.4
        private const val IN_CATEGORY = 0.5

        /** Topic strengths, scaled so a long, buzzword-heavy text gains nothing. */
        fun match(
            topics: List<TopicMatcher>,
            title: String = "",
            text: String = "",
            show: String = "",
            showText: String = "",
            categories: String = ""
        ): Map<String, Double> {
            val listed = categories.lowercase().split(',', '|').map { it.trim() }.filter { it.isNotEmpty() }
            val found = linkedMapOf<String, Double>()
            topics.forEach { t -> t.strength(title, text, show, showText, listed).let { if (it >= THRESHOLD) found[t.id] = it } }
            val norm = max(1.0, sqrt(found.values.sumOf { it * it }))
            return found.mapValues { it.value / norm }
        }
    }
}
