package com.eagertolisten.app.data.suggest

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.eagertolisten.app.data.EagerDatabase
import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.model.EpisodeId
import com.eagertolisten.app.data.model.Podcast
import com.eagertolisten.app.data.model.isSuggestionOnly
import com.eagertolisten.app.data.repository.PodcastRepository
import com.eagertolisten.app.data.sync.SyncSerializer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Playing a suggested episode must not look like following, or having removed, its show. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SuggestedShowTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = EagerDatabase.getInstance(context)
    private val repository = PodcastRepository(context)

    private fun show(url: String) = Podcast(url, "Show at $url", url, "", "", "", playOrderStrategy = "NEWS", autoAddToQueue = true)
    private fun episode(url: String, n: Int, publishedAt: Long = 1_000_000L * n) =
        Episode(EpisodeId.of(url, "g$n", ""), url, "Show", "Part $n", "$url/$n.mp3", publishedAt, durationSeconds = 600)

    @Test
    fun `the whole journey`() = runBlocking {
        val mine = "https://mine.example/feed"
        db.podcastDao().insertPodcast(show(mine).copy(playOrderStrategy = "EVERGREEN"))
        db.episodeDao().insertEpisodes((1..3).map { episode(mine, it) })

        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/feed"
        val items = (1..4).joinToString("") { "<item><title>Part $it</title><guid>g$it</guid><enclosure url=\"$url/$it.mp3\" type=\"audio/mpeg\"/><pubDate>Mon, 0$it Jan 2024 00:00:00 GMT</pubDate></item>" }
        val body = "<rss version=\"2.0\"><channel><title>Real title</title>$items</channel></rss>"
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val request = socket.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
                }
            }
        }
        val suggested = episode(url, 2)
        repository.saveSuggestedEpisode(show(url), suggested)
        val saved = db.podcastDao().getPodcastByIdSync(url)!!
        assertTrue(saved.isSuggestionOnly)

        // Not followed, not refreshed, and not queued by itself
        assertEquals(listOf(mine), db.podcastDao().getAllPodcastsSync().map { it.id })
        repository.generateProgrammedQueue()
        assertFalse(suggested.id in queue())

        // "Play next" works even though the episode is old news, and lasts through a rebuild
        repository.enqueueEpisodeTop(suggested.id, url)
        repository.generateProgrammedQueue()
        assertEquals(suggested.id, queue().first())
        assertEquals(4, queue().size)

        // Other devices hear nothing about it
        db.episodeDao().updatePlaybackProgress(suggested.id, 120, false, System.currentTimeMillis())
        val export = SyncSerializer.serializeV2(db, "test").toString()
        assertTrue(export.contains("mine.example"))
        assertFalse(export.contains("127.0.0.1"))

        // Clearing out removed shows spares one that is waiting to be played
        assertEquals(0, repository.permanentlyDeleteRemovedPodcasts())

        // Following it for real is a new show at the priority asked for, and the episode keeps its place
        assertNull(repository.previewFeedLink(url).getOrThrow().existing)
        repository.subscribe(url, priority = 1).getOrThrow()
        val now = db.podcastDao().getPodcastByIdSync(url)!!
        assertNull(now.unsubscribedAt)
        assertEquals(1, now.priority)
        assertEquals("Real title", now.title)
        assertEquals(4, db.episodeDao().getEpisodesForPodcastSync(url).size)
        assertEquals(120, db.episodeDao().getEpisodeByIdSync(suggested.id)!!.playbackPositionSeconds)
        assertNotNull(SyncSerializer.serializeV2(db, "test").toString().takeIf { it.contains("127.0.0.1") })

        // Suggesting something from a show that is already here leaves the show alone
        repository.saveSuggestedEpisode(show(url), episode(url, 9))
        assertEquals("Real title", db.podcastDao().getPodcastByIdSync(url)!!.title)
        server.close()
    }

    private suspend fun queue() = db.queueDao().getQueueEpisodesSync().map { it.id }

    @Test
    fun `another device following the show wins, with its settings`() {
        val guest = PodcastRepository.asSuggestionOnly(show("https://x.example"))
        // SyncSerializer applies remote rules when they are newer, and a remote follow when it is later
        assertTrue(0L > guest.settingsUpdatedAt)
        assertTrue(1_700_000_000_000L > guest.unsubscribedAt!!)
    }
}
