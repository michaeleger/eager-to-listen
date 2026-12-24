package com.adampodcast.app.data

import com.adampodcast.app.model.FundingInfo
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import kotlin.math.abs

data class ParsedRssFeed(
    val show: PodcastShow,
    val episodes: List<PodcastEpisode>
)

object RssFeedParser {
    private const val NS_ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
    private const val NS_PODCAST = "https://podcastindex.org/namespace/1.0"

    fun parse(xmlText: String, feedUrl: String, forcedFeedId: Long? = null): ParsedRssFeed {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xmlText))

        val feedId = forcedFeedId ?: (abs(feedUrl.hashCode().toLong()) + 900_000_000L)

        var channelTitle = ""
        var channelAuthor = ""
        var channelLink = ""
        var channelDesc = ""
        var channelImage = ""
        var channelLang = "en"
        var channelFunding: FundingInfo? = null
        var channelHasValue = false
        val channelCats = mutableListOf<String>()

        var inChannel = false
        var inItem = false
        var inChannelImageTag = false

        var itemTitle = ""
        var itemGuid = ""
        var itemDesc = ""
        var itemPubDate = ""
        var itemDuration = 0
        var itemAudioUrl = ""
        var itemAudioType = "audio/mpeg"
        var itemAudioLen = 0L
        var itemImage = ""
        var itemLink = ""
        var itemFunding: FundingInfo? = null
        var itemHasValue = false

        val episodes = mutableListOf<PodcastEpisode>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.orEmpty().lowercase()
                    val ns = parser.namespace.orEmpty()
                    val isPodcastNs = ns == NS_PODCAST || parser.prefix?.lowercase() == "podcast"
                    val isItunesNs = ns == NS_ITUNES || parser.prefix?.lowercase() == "itunes"

                    if (name == "channel") {
                        inChannel = true
                    } else if (name == "item") {
                        inItem = true
                        itemTitle = ""
                        itemGuid = ""
                        itemDesc = ""
                        itemPubDate = ""
                        itemDuration = 0
                        itemAudioUrl = ""
                        itemAudioType = "audio/mpeg"
                        itemAudioLen = 0L
                        itemImage = ""
                        itemLink = ""
                        itemFunding = null
                        itemHasValue = false
                    } else if (inItem) {
                        when {
                            name == "title" -> itemTitle = safeNextText(parser)
                            name == "guid" -> itemGuid = safeNextText(parser)
                            name == "description" -> itemDesc = safeNextText(parser)
                            name == "pubdate" -> itemPubDate = safeNextText(parser)
                            name == "link" -> itemLink = safeNextText(parser)
                            name == "enclosure" -> {
                                itemAudioUrl = parser.getAttributeValue(null, "url").orEmpty().trim()
                                itemAudioType = parser.getAttributeValue(null, "type").orEmpty().ifBlank { "audio/mpeg" }
                                itemAudioLen = parser.getAttributeValue(null, "length")?.toLongOrNull() ?: 0L
                            }
                            name == "duration" && isItunesNs -> {
                                itemDuration = parseDurationSeconds(safeNextText(parser))
                            }
                            name == "image" && isItunesNs -> {
                                val href = parser.getAttributeValue(null, "href").orEmpty().trim()
                                if (href.isNotEmpty()) itemImage = href
                            }
                            name == "funding" && isPodcastNs -> {
                                val url = parser.getAttributeValue(null, "url").orEmpty().trim()
                                val text = safeNextText(parser).trim()
                                if (isHttpUrl(url)) {
                                    itemFunding = FundingInfo(url = url, message = text)
                                }
                            }
                            name == "value" && isPodcastNs -> {
                                itemHasValue = true
                            }
                        }
                    } else if (inChannel) {
                        when {
                            name == "image" && isItunesNs -> {
                                val href = parser.getAttributeValue(null, "href").orEmpty().trim()
                                if (href.isNotEmpty()) channelImage = href
                            }
                            name == "image" && !isItunesNs -> inChannelImageTag = true
                            inChannelImageTag && name == "url" -> {
                                val url = safeNextText(parser).trim()
                                if (channelImage.isEmpty()) channelImage = url
                            }
                            !inChannelImageTag && name == "title" -> channelTitle = safeNextText(parser)
                            !inChannelImageTag && name == "link" -> {
                                if (channelLink.isEmpty()) channelLink = safeNextText(parser)
                            }
                            !inChannelImageTag && name == "description" -> channelDesc = safeNextText(parser)
                            !inChannelImageTag && name == "language" -> channelLang = safeNextText(parser).lowercase().ifBlank { "en" }
                            name == "author" && isItunesNs -> channelAuthor = safeNextText(parser)
                            name == "category" && isItunesNs -> {
                                val cat = parser.getAttributeValue(null, "text").orEmpty().trim()
                                if (cat.isNotEmpty() && !channelCats.contains(cat)) {
                                    channelCats.add(cat)
                                }
                            }
                            name == "funding" && isPodcastNs -> {
                                val url = parser.getAttributeValue(null, "url").orEmpty().trim()
                                val text = safeNextText(parser).trim()
                                if (isHttpUrl(url) && channelFunding == null) {
                                    channelFunding = FundingInfo(url = url, message = text)
                                }
                            }
                            name == "value" && isPodcastNs -> {
                                channelHasValue = true
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val name = parser.name.orEmpty().lowercase()
                    if (name == "image" && inChannelImageTag) {
                        inChannelImageTag = false
                    } else if (name == "item" && inItem) {
                        inItem = false
                        if (itemAudioUrl.isNotEmpty()) {
                            val stableKey = "${feedId}:${itemGuid.ifBlank { itemAudioUrl }}"
                            val epId = abs(stableKey.hashCode().toLong()) + 1000L
                            episodes.add(
                                PodcastEpisode(
                                    episodeId = epId,
                                    guid = itemGuid.ifBlank { itemAudioUrl },
                                    feedId = feedId,
                                    showTitle = channelTitle.ifBlank { "Podcast" },
                                    showAuthor = channelAuthor,
                                    showImageUrl = channelImage,
                                    title = itemTitle.ifBlank { "Untitled Episode" },
                                    description = stripHtml(itemDesc),
                                    publishedIso = itemPubDate,
                                    durationSec = itemDuration,
                                    audioUrl = itemAudioUrl,
                                    audioType = itemAudioType,
                                    audioLength = itemAudioLen,
                                    imageUrl = itemImage.ifBlank { channelImage },
                                    link = itemLink.ifBlank { channelLink },
                                    funding = itemFunding ?: channelFunding,
                                    hasValue = itemHasValue || channelHasValue
                                )
                            )
                        }
                    } else if (name == "channel") {
                        inChannel = false
                    }
                }
            }
            event = parser.next()
        }

        val show = PodcastShow(
            feedId = feedId,
            title = channelTitle.ifBlank { feedUrl },
            author = channelAuthor,
            feedUrl = feedUrl,
            link = channelLink,
            description = stripHtml(channelDesc),
            imageUrl = channelImage,
            language = channelLang,
            categories = channelCats,
            funding = channelFunding,
            hasValue = channelHasValue
        )
        val normalizedEpisodes = episodes.map {
            it.copy(
                showTitle = show.title,
                showAuthor = show.author,
                showImageUrl = show.imageUrl,
                imageUrl = it.imageUrl.ifBlank { show.imageUrl },
                funding = it.funding ?: show.funding
            )
        }
        return ParsedRssFeed(show = show, episodes = normalizedEpisodes)
    }

    private fun safeNextText(parser: XmlPullParser): String {
        return try {
            parser.nextText().orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://") || url.startsWith("https://")

    private fun stripHtml(input: String): String =
        input.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    fun parseDurationSeconds(raw: String): Int {
        val text = raw.trim()
        if (text.isEmpty()) return 0
        text.toIntOrNull()?.let { return it }
        val parts = text.split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            1 -> parts[0]
            else -> 0
        }
    }
}
