package com.eagertolisten.app.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "podcasts")
data class Podcast(
    @PrimaryKey
    val id: String, // Feed URL
    val title: String,
    val feedUrl: String,
    val artworkUrl: String,
    val author: String,
    val description: String,
    val subscribedAt: Long = System.currentTimeMillis(),
    
    // Radio U Customization Rules
    val priority: Int = 3, // 1 (Highest) to 5 (Lowest)
    val skipIntroSeconds: Int = 0, // 0 to 300 seconds
    val skipOutroSeconds: Int = 0, // 0 to 300 seconds
    val playbackSpeed: Float = 1.0f, // 0.8f to 2.5f
    val autoAddToQueue: Boolean = true,
    val maxEpisodesInQueue: Int = 5, // -1 for unlimited
    val category: String = "General",
    val fundingUrl: String? = null,
    val fundingMessage: String? = null,
    val customDonationUrl: String? = null,
    val valueJson: String? = null,

    // 4 Play Orders: CHRONOLOGICAL, REVERSE_CHRONOLOGICAL, NEWS, EVERGREEN
    val playOrderStrategy: String = PlayOrderStrategy.EVERGREEN.name,
    // News Retention Window in Days (for NEWS strategy)
    val newsRetentionDays: Int = 3,
    // Consecutive Episodes Limit (-1 = inherit global setting)
    val consecutivePlayLimit: Int = -1,

    // Soft-unsubscribe and sync metadata
    val unsubscribedAt: Long? = null,
    val settingsUpdatedAt: Long = 0L,
    val httpEtag: String? = null,
    val httpLastModified: String? = null,

    // Podcasting 2.0 <podcast:guid>: a permanent show ID that survives feed moves, used to spot the
    // same show subscribed from two different addresses. Null when the feed doesn't publish one.
    val podcastGuid: String? = null
)

/**
 * [Podcast.unsubscribedAt] of a show that is only here because a suggested episode of it was played or
 * queued (an episode can't be stored without its show). Any real follow or unfollow is newer than this.
 */
const val NEVER_FOLLOWED: Long = 1L

/** Not in the listener's shows and never was: hidden from the lists, and left out of sync. */
val Podcast.isSuggestionOnly: Boolean get() = unsubscribedAt == NEVER_FOLLOWED

enum class PlayOrderStrategy(val displayName: String, val description: String) {
    CHRONOLOGICAL("Chronological", "Serial stories & courses (oldest unplayed first)"),
    REVERSE_CHRONOLOGICAL("Reverse Chronological", "Always the newest unplayed episode"),
    NEWS("News", "Updates first, last X unplayed days in chronological order"),
    EVERGREEN("Evergreen / Knowledge", "Newest unplayed episode first, then next newest unplayed")
}

