package com.adampodcast.app.model

data class FundingInfo(
    val url: String,
    val message: String = ""
) {
    fun displayLabel(): String = message.trim().ifEmpty { "Donate" }
}

data class PodcastShow(
    val feedId: Long,
    val podcastGuid: String = "",
    val title: String,
    val author: String = "",
    val feedUrl: String = "",
    val link: String = "",
    val description: String = "",
    val imageUrl: String = "",
    val language: String = "en",
    val categories: List<String> = emptyList(),
    val popularity: Int = 0,
    val funding: FundingInfo? = null,
    val hasValue: Boolean = false,
    val recommendsFeedIds: List<Long> = emptyList(),
    val recommendedByFeedIds: List<Long> = emptyList()
)

data class PodcastEpisode(
    val episodeId: Long,
    val guid: String = "",
    val feedId: Long,
    val showTitle: String = "",
    val showAuthor: String = "",
    val showImageUrl: String = "",
    val title: String,
    val description: String = "",
    val publishedIso: String = "",
    val durationSec: Int = 0,
    val audioUrl: String = "",
    val audioType: String = "audio/mpeg",
    val audioLength: Long = 0L,
    val imageUrl: String = "",
    val link: String = "",
    val funding: FundingInfo? = null,
    val hasValue: Boolean = false
)

data class UserPreferences(
    val userName: String = "Adam / Michael",
    val topics: List<String> = listOf("podcasting", "open source", "linux", "technology", "news", "bitcoin", "indie"),
    val preferredCategories: List<String> = listOf("Technology", "News", "Politics", "Comedy", "Business"),
    val seedFeedIds: List<Long> = listOf(920666L, 41504L),
    val language: String = "en",
    val preferFunding: Boolean = true,
    val preferV4v: Boolean = true,
    val maxRecommendations: Int = 25,
    val maxPerShow: Int = 2,
    val hideDownvotedEpisodes: Boolean = true,
    val audioEnhancementEnabled: Boolean = false,
    val audioPresetName: String = AudioEnhancementPreset.VOICE_BOOST.name
)

data class FeedbackVote(
    val episodeId: Long?,
    val feedId: Long,
    val title: String,
    val showTitle: String,
    val author: String,
    val categories: List<String>,
    val tokens: List<String>,
    val vote: String,
    val timestamp: String
)

data class LearnedWeights(
    val shows: Map<String, Double> = emptyMap(),
    val categories: Map<String, Double> = emptyMap(),
    val authors: Map<String, Double> = emptyMap(),
    val tokens: Map<String, Double> = emptyMap()
)

data class FeedbackState(
    val votes: List<FeedbackVote> = emptyList(),
    val learnedWeights: LearnedWeights = LearnedWeights()
)

data class RankedEpisode(
    val episode: PodcastEpisode,
    val show: PodcastShow,
    val score: Double,
    val reasons: List<String>,
    val directVote: String? = null
)

data class CatalogData(
    val shows: List<PodcastShow> = emptyList(),
    val episodes: List<PodcastEpisode> = emptyList(),
    val podrollEdges: List<Pair<Long, Long>> = emptyList(),
    val sourceName: String = "Podcast Robot MCP"
)

enum class AudioEnhancementPreset(
    val label: String,
    val description: String,
    val loudnessGainMb: Int
) {
    OFF(
        label = "Off",
        description = "Bypass DSP enhancement.",
        loudnessGainMb = 0
    ),
    VOICE_BOOST(
        label = "Voice Boost",
        description = "+4.5 dB loudness, rumble cut, 1-4 kHz vocal clarity boost.",
        loudnessGainMb = 450
    ),
    LOUDNESS_NORMALIZE(
        label = "Loudness",
        description = "+8.0 dB loudness leveling with gentle speech presence.",
        loudnessGainMb = 800
    ),
    DE_MUD_CRISP(
        label = "De-Mud / Crisp",
        description = "+3.5 dB loudness, 200-500 Hz mud cut, 3-8 kHz air boost.",
        loudnessGainMb = 350
    );

    companion object {
        fun fromName(name: String): AudioEnhancementPreset =
            entries.firstOrNull { it.name == name } ?: VOICE_BOOST
    }
}
