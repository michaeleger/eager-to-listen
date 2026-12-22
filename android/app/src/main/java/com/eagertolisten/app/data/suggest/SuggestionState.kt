package com.eagertolisten.app.data.suggest

import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.model.FeedUrl
import com.eagertolisten.app.data.model.Podcast
import com.eagertolisten.app.domain.suggest.Feedback
import com.eagertolisten.app.domain.suggest.Features
import com.eagertolisten.app.domain.suggest.Signal
import com.eagertolisten.app.domain.suggest.Topic
import org.json.JSONArray
import org.json.JSONObject

/** An episode that could be suggested, with everything needed to play it. */
data class Candidate(val show: Podcast, val episode: Episode, val categories: String) {
    val showKey: String get() = FeedUrl.matchKey(show.feedUrl)
}

/** An episode that was suggested. Only the current one keeps its [candidate]; older ones are just memory. */
data class Pick(
    val id: String,
    val pickedAt: Long,
    val episodeId: String,
    val audioUrl: String,
    val showKey: String,
    val features: Features,
    val why: String,
    val candidate: Candidate? = null
)

/**
 * Everything the suggestions know, kept in one file on this phone. What the listener likes is worked
 * out from [feedback] each time, so there is no other profile, and deleting the file forgets it all.
 */
data class SuggestionState(
    val topicIds: List<String> = emptyList(),
    /** Newest first. */
    val picks: List<Pick> = emptyList(),
    /** Oldest first; at most one verdict, one follow and one progress report per pick. */
    val feedback: List<Feedback> = emptyList(),
    val pool: List<Candidate> = emptyList(),
    /** When each show's feed was last read, by show key. */
    val visited: Map<String, Long> = emptyMap()
) {
    val topics: List<Topic> get() = topicIds.mapNotNull(Topic::byId)
    val isSetUp: Boolean get() = topicIds.isNotEmpty()
    val current: Pick? get() = picks.firstOrNull()?.takeIf { it.candidate != null }

    fun verdictOn(pick: Pick): Signal? = feedback.lastOrNull { it.pickId == pick.id && it.signal.isVerdict }?.signal

    fun has(pick: Pick, signal: Signal): Boolean = feedback.any { it.pickId == pick.id && it.signal == signal }

    /** Adds [new], replacing what it overrules. */
    fun with(new: Feedback): SuggestionState {
        val sameKind = { f: Feedback -> f.pickId == new.pickId && kind(f.signal) == kind(new.signal) }
        // Finishing an episode and then dipping back in doesn't undo having finished it
        if (new.signal == Signal.LEFT && feedback.any { sameKind(it) && it.signal == Signal.FINISHED }) return this
        return copy(feedback = feedback.filterNot(sameKind) + new)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("topics", JSONArray(topicIds))
        put("picks", JSONArray().also { a -> picks.forEach { a.put(pickToJson(it)) } })
        put("feedback", JSONArray().also { a ->
            feedback.forEach { f -> a.put(JSONObject().put("pick", f.pickId).put("signal", f.signal.code).putOpt("fraction", f.fraction)) }
        })
        put("pool", JSONArray().also { a -> pool.forEach { a.put(candidateToJson(it)) } })
        put("visited", JSONObject(visited))
    }

    companion object {
        private const val VERSION = 1

        private fun kind(signal: Signal): Int = when {
            signal.isVerdict -> 0
            signal == Signal.FOLLOW -> 1
            else -> 2
        }

        fun fromJson(json: JSONObject): SuggestionState = SuggestionState(
            topicIds = json.optJSONArray("topics").strings(),
            picks = json.optJSONArray("picks").objects().map(::pickFromJson),
            feedback = json.optJSONArray("feedback").objects().mapNotNull { f ->
                Signal.fromCode(f.optString("signal"))?.let { Feedback(f.getString("pick"), it, if (f.has("fraction")) f.getDouble("fraction") else null) }
            },
            pool = json.optJSONArray("pool").objects().map(::candidateFromJson),
            visited = json.optJSONObject("visited")?.let { v -> v.keys().asSequence().associateWith { v.getLong(it) } }.orEmpty()
        )

        private fun pickToJson(p: Pick) = JSONObject()
            .put("id", p.id).put("at", p.pickedAt).put("episode", p.episodeId).put("audio", p.audioUrl).put("show", p.showKey)
            .put("why", p.why).put("features", JSONObject(p.features)).putOpt("candidate", p.candidate?.let(::candidateToJson))

        private fun pickFromJson(j: JSONObject) = Pick(
            id = j.getString("id"), pickedAt = j.getLong("at"), episodeId = j.getString("episode"), audioUrl = j.getString("audio"),
            showKey = j.getString("show"), why = j.optString("why"),
            features = j.getJSONObject("features").let { f -> f.keys().asSequence().associateWith { f.getDouble(it) } },
            candidate = j.optJSONObject("candidate")?.let(::candidateFromJson)
        )

        private fun candidateToJson(c: Candidate): JSONObject {
            val s = c.show
            val e = c.episode
            return JSONObject().put("categories", c.categories)
                .put("show", JSONObject()
                    .put("id", s.id).put("title", s.title).put("feedUrl", s.feedUrl).put("artwork", s.artworkUrl).put("author", s.author)
                    .put("description", s.description).put("category", s.category).putOpt("funding", s.fundingUrl)
                    .putOpt("fundingMessage", s.fundingMessage).putOpt("value", s.valueJson).putOpt("guid", s.podcastGuid))
                .put("episode", JSONObject()
                    .put("id", e.id).put("title", e.title).put("audio", e.audioUrl).put("published", e.publishedAt)
                    .put("duration", e.durationSeconds).put("description", e.description).putOpt("artwork", e.artworkUrl)
                    .putOpt("transcript", e.transcriptUrl).putOpt("transcriptType", e.transcriptType).putOpt("chapters", e.chaptersUrl)
                    .putOpt("persons", e.personsJson).putOpt("soundbites", e.soundbitesJson).putOpt("funding", e.fundingUrl)
                    .putOpt("value", e.valueJson).put("order", e.feedOrder).putOpt("link", e.link))
        }

        private fun candidateFromJson(j: JSONObject): Candidate {
            val s = j.getJSONObject("show")
            val e = j.getJSONObject("episode")
            val show = Podcast(
                id = s.getString("id"), title = s.getString("title"), feedUrl = s.getString("feedUrl"), artworkUrl = s.optString("artwork"),
                author = s.optString("author"), description = s.optString("description"), category = s.optString("category", "General"),
                fundingUrl = s.text("funding"), fundingMessage = s.text("fundingMessage"), valueJson = s.text("value"), podcastGuid = s.text("guid")
            )
            return Candidate(
                show = show,
                episode = Episode(
                    id = e.getString("id"), podcastId = show.id, podcastTitle = show.title, title = e.getString("title"), audioUrl = e.getString("audio"),
                    publishedAt = e.getLong("published"), durationSeconds = e.optLong("duration"), description = e.optString("description"),
                    artworkUrl = e.text("artwork"), transcriptUrl = e.text("transcript"), transcriptType = e.text("transcriptType"),
                    chaptersUrl = e.text("chapters"), personsJson = e.text("persons"), soundbitesJson = e.text("soundbites"),
                    fundingUrl = e.text("funding"), valueJson = e.text("value"), feedOrder = e.optInt("order"), link = e.text("link")
                ),
                categories = j.optString("categories")
            )
        }

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else getString(key)
        private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
    }
}
