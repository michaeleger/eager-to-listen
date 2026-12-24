package com.adampodcast.app.data

import com.adampodcast.app.model.RankedEpisode
import com.adampodcast.app.model.UserPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object RssFeedGenerator {
    fun generate(ranked: List<RankedEpisode>, prefs: UserPreferences): String {
        val rfc = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val nowStr = rfc.format(Date())
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"ascii\"?>\n")
        sb.append("<rss version=\"2.0\" ")
        sb.append("xmlns:itunes=\"http://www.itunes.com/dtds/podcast-1.0.dtd\" ")
        sb.append("xmlns:podcast=\"https://podcastindex.org/namespace/1.0\" ")
        sb.append("xmlns:atom=\"http://www.w3.org/2005/Atom\">\n")
        sb.append("  <channel>\n")
        sb.append("    <title>Eager Discovery - Recommended Podcasts</title>\n")
        sb.append("    <link>http://localhost:8765/recommendations.xml</link>\n")
        sb.append("    <description>On-device CPU-ranked podcast recommendations with thumbs-up and thumbs-down learning.</description>\n")
        sb.append("    <language>").append(xmlEscape(prefs.language.ifBlank { "en" })).append("</language>\n")
        sb.append("    <lastBuildDate>").append(nowStr).append("</lastBuildDate>\n")
        sb.append("    <generator>Eager Discovery Android 1.0</generator>\n")

        ranked.forEachIndexed { idx, item ->
            val ep = item.episode
            val show = item.show
            val funding = ep.funding ?: show.funding
            sb.append("    <item>\n")
            sb.append("      <title>").append(xmlEscape("[${show.title}] ${ep.title}")).append("</title>\n")
            val link = ep.link.ifBlank { show.link.ifBlank { show.feedUrl } }
            if (link.isNotBlank()) {
                sb.append("      <link>").append(xmlEscape(link)).append("</link>\n")
            }
            sb.append("      <guid isPermaLink=\"false\">")
                .append(xmlEscape("eager-rec:${show.feedId}:${ep.episodeId}:${ep.guid.ifBlank { idx.toString() }}"))
                .append("</guid>\n")
            sb.append("      <pubDate>").append(nowStr).append("</pubDate>\n")

            val reasons = item.reasons.joinToString(", ").ifBlank { "ranked by preferences" }
            val desc = buildString {
                append("Rank #${idx + 1} | Score: ${String.format(Locale.US, "%.2f", item.score)} | Show: ${show.title}\n")
                append("Why recommended: $reasons")
                if (funding != null && funding.url.isNotBlank()) {
                    append("\nSupport (${funding.displayLabel()}): ${funding.url}")
                }
                if (ep.description.isNotBlank()) {
                    append("\n\n").append(ep.description.take(400))
                }
            }
            sb.append("      <description>").append(xmlEscape(desc)).append("</description>\n")
            if (show.author.isNotBlank()) {
                sb.append("      <itunes:author>").append(xmlEscape(show.author)).append("</itunes:author>\n")
            }
            if (ep.durationSec > 0) {
                sb.append("      <itunes:duration>").append(formatDuration(ep.durationSec)).append("</itunes:duration>\n")
            }
            val img = ep.imageUrl.ifBlank { show.imageUrl }
            if (img.isNotBlank()) {
                sb.append("      <itunes:image href=\"").append(xmlEscape(img)).append("\" />\n")
            }
            if (ep.audioUrl.isNotBlank()) {
                sb.append("      <enclosure url=\"").append(xmlEscape(ep.audioUrl))
                    .append("\" length=\"").append(ep.audioLength.coerceAtLeast(0L))
                    .append("\" type=\"").append(xmlEscape(ep.audioType.ifBlank { "audio/mpeg" }))
                    .append("\" />\n")
            }
            if (funding != null && funding.url.isNotBlank()) {
                sb.append("      <podcast:funding url=\"").append(xmlEscape(funding.url)).append("\">")
                    .append(xmlEscape(funding.displayLabel()))
                    .append("</podcast:funding>\n")
            }
            sb.append("    </item>\n")
        }

        sb.append("  </channel>\n")
        sb.append("</rss>\n")
        return toAscii(sb.toString())
    }

    private fun formatDuration(sec: Int): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    private fun xmlEscape(raw: String): String {
        return toAscii(raw)
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    private fun toAscii(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch.code in 0..127) {
                sb.append(ch)
            } else {
                when (ch) {
                    '\u2018', '\u2019' -> sb.append('\'')
                    '\u201c', '\u201d' -> sb.append('"')
                    '\u2013', '\u2014' -> sb.append('-')
                    '\u2026' -> sb.append("...")
                    '\u00a0' -> sb.append(' ')
                }
            }
        }
        return sb.toString()
    }
}
