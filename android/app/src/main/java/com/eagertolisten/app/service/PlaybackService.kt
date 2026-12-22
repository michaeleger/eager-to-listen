package com.eagertolisten.app.service

import android.app.PendingIntent
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.common.ForwardingPlayer
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import com.eagertolisten.app.EagerApp
import com.eagertolisten.app.MainActivity
import com.eagertolisten.app.data.EagerDatabase
import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.model.InspirationClip
import com.eagertolisten.app.data.model.Podcast
import com.eagertolisten.app.data.rating.RatingSender
import com.eagertolisten.app.data.repository.PodcastRepository
import com.eagertolisten.app.settings.PlayerSettings
import com.eagertolisten.app.settings.RemoteButtonAction
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var mediaLibrarySession: MediaLibrarySession? = null
    private lateinit var rawPlayer: ExoPlayer
    private lateinit var player: Player
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var progressJob: Job? = null

    private lateinit var database: EagerDatabase
    private val repository by lazy { EagerApp.instance.repository }
    private val coordinator by lazy {
        PlaybackCoordinator(
            onEpisodeFinished = { episodeId -> onEpisodeFinished(episodeId) },
            onEpisodeSkipped = { episodeId, pos -> onEpisodeSkipped(episodeId, pos) },
            onEpisodeLeft = { episodeId, pos -> onEpisodeLeft(episodeId, pos) }
        )
    }

    private var networkRetryCount = 0
    private var currentErrorEpisodeId: String? = null
    private var errorRetryJob: Job? = null
    private var eofReconnectCount = 0
    private var currentEofEpisodeId: String? = null
    private var hasPrefetchedUpcomingNews = false
    private val sessionSkippedEpisodeIds: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    private val localFallbackAttemptedIds: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    // Episode just started at an explicit position (e.g. a bookmark). The media-item transition
    // handler must not replace that position with the saved resume point or skip-intro.
    private var explicitStartEpisodeId: String? = null
    private var queueMirrorJob: Job? = null
    private var currentPodcastObserveJob: Job? = null
    private val playbackHistory = ArrayDeque<String>()

    private fun recordPlaybackHistory(episodeId: String?) {
        if (episodeId == null) return
        if (playbackHistory.isEmpty() || playbackHistory.last() != episodeId) {
            playbackHistory.addLast(episodeId)
            if (playbackHistory.size > 20) {
                playbackHistory.removeFirst()
            }
        }
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "Player is accessed on the wrong thread: ${Thread.currentThread().name}"
        }
    }

    companion object {
        const val ACTION_PLAY_EPISODE = "com.eagertolisten.app.PLAY_EPISODE"
        const val ACTION_REVERT_TO_MAIN_QUEUE = "com.eagertolisten.app.REVERT_TO_MAIN_QUEUE"
        const val ACTION_PLAY_FROM_SEARCH = "com.eagertolisten.app.PLAY_FROM_SEARCH"
        const val EXTRA_EPISODE_ID = "extra_episode_id"
        const val EXTRA_PODCAST_ID = "extra_podcast_id"
        /** Optional: start playback at this position (ms) instead of the saved position, e.g. a bookmark. */
        const val EXTRA_START_POSITION_MS = "extra_start_position_ms"
        const val EXTRA_SEARCH_QUERY = "extra_search_query"

        // Android Auto & Custom Transport Actions
        const val CUSTOM_ACTION_REWIND = "com.eagertolisten.app.ACTION_REWIND"
        const val CUSTOM_ACTION_FAST_FORWARD = "com.eagertolisten.app.ACTION_FAST_FORWARD"
        const val CUSTOM_ACTION_SKIP_NEXT = "com.eagertolisten.app.ACTION_SKIP_NEXT"
        const val CUSTOM_ACTION_SKIP_PREVIOUS = "com.eagertolisten.app.ACTION_SKIP_PREVIOUS"
        const val CUSTOM_ACTION_SAVE_INSPIRATION = "com.eagertolisten.app.ACTION_SAVE_INSPIRATION"

        // Android Auto Media Browsing Categories
        const val ROOT_ID = "root"
        const val CATEGORY_PENDING_QUEUE = "category_pending_queue"
        const val CATEGORY_HOT_LIST = "category_hot_list"
        const val CATEGORY_NEWS = "category_news"
        const val CATEGORY_SUBSCRIPTIONS = "category_subscriptions"

        private const val MAX_AUTO_BROWSE_ITEMS = 100

        /** How many queued episodes follow the current one in the player (Android Auto's "Up next"). */
        private const val UPCOMING_QUEUE_ITEMS = 10
    }

    override fun onCreate() {
        super.onCreate()
        PlayerSettings.init(applicationContext)
        database = EagerDatabase.getInstance(applicationContext)

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .setUsage(C.USAGE_MEDIA)
            .build()

        // 1. Configure deep audio buffer (30s min to 180s max, 180s back-buffer for instant rewinds)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 180_000,
                /* bufferForPlaybackMs = */ 3_000,
                /* bufferForPlaybackAfterRebufferMs = */ 15_000
            )
            .setBackBuffer(
                /* backBufferDurationMs = */ 180_000,
                /* retainBackBufferFromKeyframe = */ true
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        // 2. Configure resilient HTTP datasource with 30s connect and 60s read timeout
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(30_000)
            .setReadTimeoutMs(60_000)
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(PodcastRepository.USER_AGENT)

        val dataSourceFactory = DefaultDataSource.Factory(this, httpDataSourceFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        rawPlayer = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setSeekBackIncrementMs(PlayerSettings.current().seekBackMs)
            .setSeekForwardIncrementMs(PlayerSettings.current().seekForwardMs)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            // Streaming with the screen off: hold the CPU and Wi-Fi awake while playing, or the
            // stream can stall once the buffer runs out (released automatically when paused)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        // 3. Wrap in ForwardingPlayer to guarantee podcast transport controls:
        // - Keep COMMAND_SEEK_TO_NEXT / PREVIOUS advertised as available so Media3's
        //   MediaSessionStub & MediaSessionLegacyStub accept car steering wheel / Bluetooth AVRCP
        //   next/prev button presses instead of rejecting them.
        // - External Next/Previous (steering wheel, headset, Android Auto, lock screen) follow the
        //   user's "Car / headset Next & Previous" setting: JUMP (default) seeks forward/back by the
        //   configured skip times, SKIP_EPISODE navigates the queue. The in-app skip buttons send
        //   CUSTOM_ACTION_SKIP_NEXT / SKIP_PREVIOUS, so they always skip episodes.
        player = object : ForwardingPlayer(rawPlayer) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_FORWARD)
                    .add(Player.COMMAND_SEEK_BACK)
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                if (command == Player.COMMAND_SEEK_FORWARD ||
                    command == Player.COMMAND_SEEK_BACK ||
                    command == Player.COMMAND_SEEK_TO_NEXT ||
                    command == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ||
                    command == Player.COMMAND_SEEK_TO_PREVIOUS ||
                    command == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                ) {
                    return true
                }
                return super.isCommandAvailable(command)
            }

            override fun play() {
                errorRetryJob?.cancel()
                networkRetryCount = 0
                val currentMediaItem = rawPlayer.currentMediaItem
                if (currentMediaItem == null) {
                    loadAndPlayTopQueueItem()
                } else {
                    val mediaId = currentMediaItem.mediaId
                    val uri = currentMediaItem.localConfiguration?.uri
                    val missingLocalFile = uri?.scheme == "file" && uri.path?.let { !File(it).exists() || File(it).length() <= 1024L } == true
                    val stateEp = PlaybackStateManager.state.value.currentEpisode
                    val isEndedOrIdle = rawPlayer.playbackState == Player.STATE_IDLE || rawPlayer.playbackState == Player.STATE_ENDED
                    if (stateEp?.id == mediaId && (stateEp.isCompleted || stateEp.isDismissed)) {
                        loadAndPlayTopQueueItem()
                        return
                    }
                    if (!rawPlayer.isPlaying || missingLocalFile || isEndedOrIdle) {
                        serviceScope.launch(Dispatchers.IO) {
                            val dbEp = database.episodeDao().getEpisodeByIdSync(mediaId)
                            withContext(Dispatchers.Main) {
                                checkMainThread()
                                if (dbEp == null || dbEp.isCompleted || dbEp.isDismissed) {
                                    android.util.Log.i("PlaybackService", "play(): loaded episode '$mediaId' is already completed/dismissed. Advancing to top queue item.")
                                    loadAndPlayTopQueueItem()
                                } else if (missingLocalFile) {
                                    android.util.Log.w("PlaybackService", "play(): local file missing for '${dbEp.title}'; switching to streaming at saved position.")
                                    try {
                                        com.eagertolisten.app.data.download.PodcastDownloadManager(applicationContext).deleteDownloadedEpisode(dbEp.id)
                                    } catch (_: Exception) {}
                                    val resumeMs = maxOf(
                                        rawPlayer.currentPosition.coerceAtLeast(0L),
                                        PlaybackStateManager.state.value.currentPositionMs,
                                        dbEp.playbackPositionSeconds * 1000L
                                    )
                                    com.eagertolisten.app.diagnostics.CrashReporter.recordPlaybackError(
                                        context = applicationContext,
                                        eventType = "Missing / Truncated Local Download on Play",
                                        episodeTitle = dbEp.title,
                                        episodeId = dbEp.id,
                                        podcastTitle = dbEp.podcastTitle,
                                        podcastId = dbEp.podcastId,
                                        mediaUri = uri?.toString(),
                                        localFileStatus = uri?.path?.let { p -> val f = File(p); "exists=${f.exists()}, size=${if (f.exists()) f.length() else 0L}B" },
                                        errorCode = null,
                                        errorCodeName = "LOCAL_FILE_MISSING_OR_TRUNCATED",
                                        positionSec = resumeMs / 1000L,
                                        durationSec = dbEp.durationSeconds,
                                        recoveryAction = "Deleted missing/bad local file and switched to streaming at ${resumeMs / 1000L}s"
                                    )
                                    loadAndPlayEpisode(dbEp.id, dbEp.podcastId, startPositionOverrideMs = resumeMs)
                                } else {
                                    if (rawPlayer.playbackState == Player.STATE_IDLE) {
                                        rawPlayer.prepare()
                                    }
                                    rawPlayer.play()
                                }
                            }
                        }
                        return
                    }
                    super.play()
                }
            }

            // Android Auto routes steering-wheel next/prev and the on-screen next/prev slots through
            // the same seekToNext/seekToPrevious callbacks, so both follow the remote-button setting.
            // Skipping a whole episode is always available as the "Skip episode" custom action.
            override fun seekToNext() {
                handleRemoteNext()
            }

            override fun seekToNextMediaItem() {
                handleRemoteNext()
            }

            override fun seekToPrevious() {
                handleRemotePrevious()
            }

            override fun seekToPreviousMediaItem() {
                handleRemotePrevious()
            }

            override fun seekForward() {
                performSeekForward(PlayerSettings.current().seekForwardMs)
            }

            override fun seekBack() {
                performSeekBack(PlayerSettings.current().seekBackMs)
            }

            // Report the user's current skip times (ExoPlayer's builder values are fixed at creation).
            override fun getSeekForwardIncrement(): Long = PlayerSettings.current().seekForwardMs

            override fun getSeekBackIncrement(): Long = PlayerSettings.current().seekBackMs

            override fun seekToDefaultPosition(mediaItemIndex: Int) {
                super.seekToDefaultPosition(mediaItemIndex)
            }

            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                super.seekTo(mediaItemIndex, positionMs)
            }
        }

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, player, CustomMediaLibrarySessionCallback())
            .setSessionActivity(sessionActivityIntent)
            .setId("EagerToListenMediaLibrarySession")
            .build()

        // Keep the Android Auto / notification button labels ("Rewind 15s", "Forward 90s") in step
        // with the skip times chosen in Settings.
        serviceScope.launch {
            PlayerSettings.state
                .map { it.seekBackSeconds to it.seekForwardSeconds }
                .distinctUntilChanged()
                .collect {
                    try {
                        mediaLibrarySession?.setCustomLayout(buildCustomLayout())
                    } catch (e: Exception) {
                        android.util.Log.w("PlaybackService", "Could not refresh custom layout", e)
                    }
                }
        }

        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                super.onPositionDiscontinuity(oldPosition, newPosition, reason)
                val oldEpId = oldPosition.mediaItem?.mediaId
                val oldPosMs = oldPosition.positionMs
                val newEpId = newPosition.mediaItem?.mediaId
                val isAuto = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                val isSeek = reason == Player.DISCONTINUITY_REASON_SEEK

                coordinator.onPositionDiscontinuity(
                    oldEpisodeId = oldEpId,
                    oldPosMs = oldPosMs,
                    newEpisodeId = newEpId,
                    isAutoTransition = isAuto,
                    isSeek = isSeek
                )
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                super.onMediaItemTransition(mediaItem, reason)
                val episodeId = mediaItem?.mediaId ?: return
                val currentId = PlaybackStateManager.state.value.currentEpisode?.id
                if (currentId != null && currentId != episodeId) {
                    recordPlaybackHistory(currentId)
                }
                serviceScope.launch(Dispatchers.IO) {
                    val episode = database.episodeDao().getEpisodeByIdSync(episodeId) ?: return@launch
                    val podcast = database.podcastDao().getPodcastByIdSync(episode.podcastId)
                    val queueSnapshot = database.queueDao().getQueueEpisodesSync()

                    withContext(Dispatchers.Main) {
                        checkMainThread()
                        // A newer playlist may have been loaded while we read the database; don't
                        // apply this episode's settings, queue or resume point to some other item.
                        if (rawPlayer.currentMediaItem?.mediaId != episodeId) return@withContext

                        val explicitStart = explicitStartEpisodeId == episodeId
                        if (explicitStart) explicitStartEpisodeId = null

                        // Never auto-advance into a leftover episode that is already completed or dismissed
                        if (!explicitStart && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && (episode.isCompleted || episode.isDismissed)) {
                            android.util.Log.i("PlaybackService", "onMediaItemTransition: auto-transitioned into completed/dismissed '${episode.title}', advancing to next playable episode.")
                            playNextQueueEpisode(excludeId = episode.id)
                            return@withContext
                        }

                        applyShowSettings(episode, podcast)

                        // Refill "up next" from the queue whenever the playing episode changes
                        // (e.g. a single episode started from Android Auto's browse list). Only after an
                        // automatic advance or a skip do we leave out the episode we moved off (its
                        // finished/skipped write may not have landed yet). When a new playlist replaced
                        // it (the user picked something else), it's still in the queue and stays next.
                        val movedOn = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
                        val exclude = if (movedOn) setOfNotNull(currentId?.takeIf { it != episodeId }) else emptySet()
                        syncUpcomingItemsWithQueue(queueSnapshot, excludeIds = exclude)

                        // If freshly transitioning from beginning, apply saved position or skip intro
                        if (!explicitStart && player.currentPosition < 2000L) {
                            val startPosMs = computeSafeStartPositionMs(episode, podcast)
                            if (startPosMs > 0 && player.currentPosition < startPosMs) {
                                player.seekTo(player.currentMediaItemIndex, startPosMs)
                            }
                        }
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                PlaybackStateManager.setPlaying(isPlaying)
                LiveSessionManager.recordListeningHeartbeat(applicationContext)
                if (isPlaying) {
                    val currentEp = PlaybackStateManager.state.value.currentEpisode
                    if (currentEp?.isLive == true && LiveSessionManager.isLiveSessionExpired(applicationContext)) {
                        android.util.Log.i("PlaybackService", "Live session expired during pause (>= 90 minutes). Reverting to main queue.")
                        player.pause()
                        LiveSessionManager.clearLiveSession(applicationContext)
                        loadAndPlayTopQueueItem()
                        return
                    }
                    stopLiveInactivityWatchdog()
                    startProgressTracker()
                } else {
                    stopProgressTracker()
                    persistCurrentProgress()
                    val currentEp = PlaybackStateManager.state.value.currentEpisode
                    if (currentEp?.isLive == true) {
                        startLiveInactivityWatchdog()
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> PlaybackStateManager.setBuffering(true)
                    Player.STATE_READY -> PlaybackStateManager.setBuffering(false)
                    Player.STATE_ENDED -> {
                        PlaybackStateManager.setPlaying(false)
                        val currentEp = PlaybackStateManager.state.value.currentEpisode
                        if (currentEp?.isLive == true || currentEp?.liveStatus != null) {
                            android.util.Log.i("PlaybackService", "Live stream ended. Automatically reverting to main queue.")
                            LiveSessionManager.clearLiveSession(applicationContext)
                            serviceScope.launch(Dispatchers.IO) {
                                database.episodeDao().updatePlaybackProgress(
                                    episodeId = currentEp.id,
                                    positionSec = 0,
                                    isCompleted = true,
                                    updatedAt = System.currentTimeMillis()
                                )
                                database.queueDao().removeEpisodeFromQueue(currentEp.id)
                                database.queueDao().purgeLiveItemsFromQueue()
                                withContext(Dispatchers.Main) {
                                    loadAndPlayTopQueueItem()
                                }
                            }
                        } else {
                            handleEpisodeEnded()
                        }
                    }
                    else -> {}
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)
                android.util.Log.w("PlaybackService", "Player error encountered (${error.errorCodeName}): ${error.message}")
                val currentEp = PlaybackStateManager.state.value.currentEpisode
                if (currentEp?.isLive == true || currentEp?.liveStatus != null) {
                    android.util.Log.i("PlaybackService", "Live stream disconnected or error. Automatically reverting to main queue.")
                    LiveSessionManager.clearLiveSession(applicationContext)
                    serviceScope.launch(Dispatchers.IO) {
                        database.episodeDao().updatePlaybackProgress(
                            episodeId = currentEp.id,
                            positionSec = 0,
                            isCompleted = true,
                            updatedAt = System.currentTimeMillis()
                        )
                        database.queueDao().removeEpisodeFromQueue(currentEp.id)
                        database.queueDao().purgeLiveItemsFromQueue()
                        withContext(Dispatchers.Main) {
                            loadAndPlayTopQueueItem()
                        }
                    }
                } else if (currentEp != null) {
                    if (currentErrorEpisodeId != currentEp.id) {
                        currentErrorEpisodeId = currentEp.id
                        networkRetryCount = 0
                    }

                    val resumePosMs = maxOf(
                        rawPlayer.currentPosition.coerceAtLeast(0L),
                        PlaybackStateManager.state.value.currentPositionMs,
                        currentEp.playbackPositionSeconds * 1000L
                    )
                    persistCurrentProgress()

                    // 1. If a local downloaded file failed (for ANY reason: missing, truncated, corrupt, range error),
                    // immediately delete the bad local file and switch to streaming at the saved timestamp
                    // (or advance to the next episode if this episode was already completed).
                    // Only when the file itself failed: an audio output error (call, Bluetooth, car) on a
                    // good download must not delete it, or the car is left streaming with no signal.
                    val failedLocalFile = rawPlayer.currentMediaItem?.localConfiguration?.uri?.scheme == "file" &&
                        coordinator.isLocalFileSourceError(error.errorCode)
                    if (failedLocalFile && localFallbackAttemptedIds.add(currentEp.id)) {
                        errorRetryJob?.cancel()
                        serviceScope.launch(Dispatchers.IO) {
                            val dbEp = database.episodeDao().getEpisodeByIdSync(currentEp.id)
                            try {
                                com.eagertolisten.app.data.download.PodcastDownloadManager(applicationContext).deleteDownloadedEpisode(currentEp.id)
                                com.eagertolisten.app.data.download.PodcastDownloadManager.enqueueAutoDownload(applicationContext)
                            } catch (_: Exception) {}

                            withContext(Dispatchers.Main) {
                                checkMainThread()
                                if (dbEp == null || dbEp.isCompleted || dbEp.isDismissed) {
                                    android.util.Log.i("PlaybackService", "Local file failed on already-completed episode '${currentEp.title}'; advancing to next queue episode.")
                                    com.eagertolisten.app.diagnostics.CrashReporter.recordPlaybackError(
                                        context = applicationContext,
                                        eventType = "Local File Error on Completed Episode",
                                        episodeTitle = currentEp.title,
                                        episodeId = currentEp.id,
                                        podcastTitle = currentEp.podcastTitle,
                                        podcastId = currentEp.podcastId,
                                        mediaUri = currentEp.localFilePath ?: currentEp.audioUrl,
                                        localFileStatus = "Deleted leftover local file on completed episode",
                                        errorCode = error.errorCode,
                                        errorCodeName = error.errorCodeName,
                                        positionSec = resumePosMs / 1000L,
                                        durationSec = currentEp.durationSeconds,
                                        recoveryAction = "Episode already completed; advanced to next playable queue episode",
                                        throwable = error
                                    )
                                    playNextQueueEpisode(excludeId = currentEp.id)
                                } else {
                                    android.util.Log.w("PlaybackService", "Local file failed (${error.errorCodeName}); switching to streaming at ${resumePosMs / 1000}s for '${currentEp.title}'")
                                    com.eagertolisten.app.diagnostics.CrashReporter.recordPlaybackError(
                                        context = applicationContext,
                                        eventType = "Local Download Source Error -> Streaming Fallback",
                                        episodeTitle = currentEp.title,
                                        episodeId = currentEp.id,
                                        podcastTitle = currentEp.podcastTitle,
                                        podcastId = currentEp.podcastId,
                                        mediaUri = currentEp.localFilePath ?: currentEp.audioUrl,
                                        localFileStatus = "Deleted failed local file (${currentEp.localFilePath ?: "none"})",
                                        errorCode = error.errorCode,
                                        errorCodeName = error.errorCodeName,
                                        positionSec = resumePosMs / 1000L,
                                        durationSec = currentEp.durationSeconds,
                                        recoveryAction = "Deleted bad local download and switched to streaming at ${resumePosMs / 1000L}s",
                                        throwable = error
                                    )
                                    loadAndPlayEpisode(currentEp.id, currentEp.podcastId, startPositionOverrideMs = resumePosMs)
                                }
                            }
                        }
                        return
                    }

                    // 2. Classify remote / audio error and either retry briefly or skip for the current session
                    val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    when (val resolution = coordinator.classifyError(error.errorCode, networkRetryCount, httpStatus, online = isNetworkAvailable())) {
                        ErrorResolution.RETRY_NETWORK,
                        ErrorResolution.RETRY_OFFLINE,
                        ErrorResolution.RETRY_AUDIO_DEVICE -> {
                            networkRetryCount++
                            val backoffMs = coordinator.retryDelayMs(resolution, networkRetryCount)
                            android.util.Log.w("PlaybackService", "Recoverable error (${error.errorCodeName}, $resolution). Retry $networkRetryCount after ${backoffMs}ms at ${resumePosMs / 1000}s")
                            com.eagertolisten.app.diagnostics.CrashReporter.recordPlaybackError(
                                context = applicationContext,
                                eventType = "Source / Playback Error ($resolution)",
                                episodeTitle = currentEp.title,
                                episodeId = currentEp.id,
                                podcastTitle = currentEp.podcastTitle,
                                podcastId = currentEp.podcastId,
                                mediaUri = rawPlayer.currentMediaItem?.localConfiguration?.uri?.toString() ?: currentEp.audioUrl,
                                localFileStatus = currentEp.localFilePath?.let { p -> val f = File(p); "exists=${f.exists()}, size=${if (f.exists()) f.length() else 0L}B" },
                                errorCode = error.errorCode,
                                errorCodeName = error.errorCodeName,
                                httpStatus = httpStatus,
                                positionSec = resumePosMs / 1000L,
                                durationSec = currentEp.durationSeconds,
                                recoveryAction = "Retry $networkRetryCount/${when (resolution) {
                                    ErrorResolution.RETRY_OFFLINE -> PlaybackCoordinator.MAX_OFFLINE_RETRIES
                                    ErrorResolution.RETRY_AUDIO_DEVICE -> PlaybackCoordinator.MAX_AUDIO_DEVICE_RETRIES
                                    else -> PlaybackCoordinator.MAX_NETWORK_RETRIES
                                }} after ${backoffMs}ms at ${resumePosMs / 1000L}s",
                                throwable = error
                            )
                            errorRetryJob?.cancel()
                            errorRetryJob = serviceScope.launch(Dispatchers.Main) {
                                PlaybackStateManager.setBuffering(true)
                                val dbEp = withContext(Dispatchers.IO) {
                                    database.episodeDao().getEpisodeByIdSync(currentEp.id)
                                }
                                if (dbEp == null || dbEp.isCompleted || dbEp.isDismissed) {
                                    android.util.Log.i("PlaybackService", "Errored episode '${currentEp.title}' is already completed/dismissed; advancing to next queue episode.")
                                    PlaybackStateManager.setBuffering(false)
                                    playNextQueueEpisode(excludeId = currentEp.id)
                                    return@launch
                                }
                                delay(backoffMs)
                                val stillCurrent = PlaybackStateManager.state.value.currentEpisode?.id == currentEp.id
                                if (isActive && stillCurrent) {
                                    try {
                                        val safePosMs = computeSafeStartPositionMs(dbEp, null, resumePosMs)
                                        if (safePosMs > 0L && rawPlayer.currentPosition < safePosMs) {
                                            rawPlayer.seekTo(rawPlayer.currentMediaItemIndex, safePosMs)
                                        }
                                        rawPlayer.prepare()
                                        rawPlayer.play()
                                    } catch (e: Exception) {
                                        android.util.Log.e("PlaybackService", "Recovery prepare failed", e)
                                        PlaybackStateManager.setBuffering(false)
                                        sessionSkippedEpisodeIds.add(currentEp.id)
                                        playNextQueueEpisode(excludeId = currentEp.id)
                                    }
                                } else {
                                    PlaybackStateManager.setBuffering(false)
                                }
                            }
                        }
                        ErrorResolution.MAX_RETRIES_REACHED,
                        ErrorResolution.DISMISS_UNPLAYABLE -> {
                            errorRetryJob?.cancel()
                            serviceScope.launch(Dispatchers.IO) {
                                val dbEp = database.episodeDao().getEpisodeByIdSync(currentEp.id)
                                if (dbEp != null && !dbEp.isCompleted && !dbEp.isDismissed) {
                                    if (com.eagertolisten.app.data.local.LocalFolderFormat.isLocalFeed(currentEp.podcastId)) {
                                        database.episodeDao().markEpisodeDismissed(currentEp.id, com.eagertolisten.app.data.local.LocalFolderFormat.MISSING_REASON)
                                        database.queueDao().removeEpisodeFromQueue(currentEp.id)
                                    } else {
                                        var refreshedEp: Episode? = null
                                        try {
                                            withTimeout(5000L) {
                                                repository.refreshFeed(currentEp.podcastId)
                                            }
                                            refreshedEp = database.episodeDao().getEpisodeByIdSync(currentEp.id)
                                        } catch (_: Exception) {}

                                        if (refreshedEp != null && refreshedEp.audioUrl != currentEp.audioUrl) {
                                            android.util.Log.i("PlaybackService", "Enclosure URL changed after feed refresh. Retrying with new URL.")
                                            withContext(Dispatchers.Main) {
                                                loadAndPlayEpisode(refreshedEp.id, refreshedEp.podcastId, startPositionOverrideMs = resumePosMs)
                                            }
                                            return@launch
                                        }
                                    }
                                }

                                // Temporarily skip for the current drive, keeping it in the queue for next time
                                sessionSkippedEpisodeIds.add(currentEp.id)
                                android.util.Log.w("PlaybackService", "Temporarily skipping unreachable episode for this drive: '${currentEp.title}' (${error.errorCodeName})")
                                com.eagertolisten.app.diagnostics.CrashReporter.recordPlaybackError(
                                    context = applicationContext,
                                    eventType = "Unreachable Episode ($resolution)",
                                    episodeTitle = currentEp.title,
                                    episodeId = currentEp.id,
                                    podcastTitle = currentEp.podcastTitle,
                                    podcastId = currentEp.podcastId,
                                    mediaUri = currentEp.audioUrl,
                                    localFileStatus = currentEp.localFilePath?.let { p -> val f = File(p); "exists=${f.exists()}, size=${if (f.exists()) f.length() else 0L}B" },
                                    errorCode = error.errorCode,
                                    errorCodeName = error.errorCodeName,
                                    httpStatus = httpStatus,
                                    positionSec = resumePosMs / 1000L,
                                    durationSec = currentEp.durationSeconds,
                                    recoveryAction = "Temporarily skipped for current drive (kept in queue) -> advancing to next playable queue episode",
                                    throwable = error
                                )
                                withContext(Dispatchers.Main) {
                                    PlaybackStateManager.setBuffering(false)
                                    Toast.makeText(applicationContext, "Skipping unreachable episode for now: ${currentEp.title}", Toast.LENGTH_SHORT).show()
                                    playNextQueueEpisode(excludeId = currentEp.id)
                                }
                            }
                        }
                    }
                } else {
                    // No current episode in state; load top queue item
                    loadAndPlayTopQueueItem()
                }
            }
        })

        // Restore any episodes previously marked UNPLAYABLE so they are never permanently lost
        serviceScope.launch(Dispatchers.IO) {
            try {
                val restored = database.episodeDao().clearUnplayableDismissals()
                if (restored > 0) {
                    android.util.Log.i("PlaybackService", "Restored $restored previously UNPLAYABLE episode(s) back to library.")
                    repository.generateProgrammedQueue()
                }
            } catch (e: Exception) {
                android.util.Log.w("PlaybackService", "Could not clear unplayable dismissals", e)
            }
        }

        startQueueMirroring()

        // Prime the top queue item immediately on service creation so Android Auto and notification
        // displays are ready with the current episode and saved position as soon as connected.
        if (rawPlayer.currentMediaItem == null) {
            loadAndPrimeTopQueueItem()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_EPISODE -> {
                val episodeId = intent.getStringExtra(EXTRA_EPISODE_ID)
                val podcastId = intent.getStringExtra(EXTRA_PODCAST_ID)
                val startPositionMs = intent.getLongExtra(EXTRA_START_POSITION_MS, -1L).takeIf { it >= 0L }
                if (!episodeId.isNullOrBlank()) {
                    loadAndPlayEpisode(episodeId, podcastId, startPositionMs)
                }
            }
            ACTION_REVERT_TO_MAIN_QUEUE -> {
                loadAndPrimeTopQueueItem()
            }
            ACTION_PLAY_FROM_SEARCH,
            "android.media.action.MEDIA_PLAY_FROM_SEARCH",
            "android.intent.action.MEDIA_SEARCH",
            "com.google.android.gms.actions.SEARCH_ACTION" -> {
                val query = intent.getStringExtra(SearchManager.QUERY)
                    ?: intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE)
                    ?: intent.getStringExtra(EXTRA_SEARCH_QUERY)
                    ?: intent.getStringExtra("query")
                    ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                handleVoiceQueryAndPlay(query)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun handleVoiceQueryAndPlay(query: String?) {
        android.util.Log.i("PlaybackService", "handleVoiceQueryAndPlay received query: '$query'")
        serviceScope.launch(Dispatchers.IO) {
            val targetMediaItem = if (!query.isNullOrBlank()) {
                findPlayableItemForQuery(query)
            } else {
                null
            }

            val episodeToPlay = if (targetMediaItem != null) {
                database.episodeDao().getEpisodeByIdSync(targetMediaItem.mediaId)
            } else {
                database.queueDao().getQueueEpisodesSync().firstOrNull()
                    ?: database.episodeDao().getRecentUnplayedEpisodesSync(1).firstOrNull()
            }

            if (episodeToPlay != null) {
                android.util.Log.i("PlaybackService", "handleVoiceQueryAndPlay: playing episode '${episodeToPlay.title}' from podcast '${episodeToPlay.podcastTitle}'")
                launch(Dispatchers.Main) {
                    loadAndPlayEpisode(episodeToPlay.id, episodeToPlay.podcastId)
                }
            } else {
                android.util.Log.i("PlaybackService", "handleVoiceQueryAndPlay: no matching episode, falling back to top queue item")
                launch(Dispatchers.Main) {
                    loadAndPlayTopQueueItem()
                }
            }
        }
    }

    private fun computeSafeStartPositionMs(
        episode: Episode,
        podcast: Podcast?,
        overrideMs: Long? = null
    ): Long {
        if (episode.isLive) return 0L
        val skipIntroMs = (podcast?.skipIntroSeconds ?: 0).coerceAtLeast(0) * 1000L
        val rawStartMs = when {
            overrideMs != null && overrideMs >= 0L -> overrideMs
            episode.playbackPositionSeconds > 0L -> episode.playbackPositionSeconds * 1000L
            skipIntroMs > 0L -> skipIntroMs
            else -> 0L
        }
        val durationMs = episode.durationSeconds * 1000L
        // Never seek to or past the very end of the file (causes immediate EOF or READ_POSITION_OUT_OF_RANGE Source error)
        if (durationMs > 30_000L && rawStartMs >= durationMs - 3_000L) {
            return if (skipIntroMs > 0L && skipIntroMs < durationMs - 3_000L) skipIntroMs else 0L
        }
        return rawStartMs
    }

    private suspend fun buildPlaylistForCurrentEpisode(currentEp: Episode): List<MediaItem> {
        val currentItem = createPlayableEpisodeItem(currentEp)
        val upcomingEpisodes = database.queueDao().getQueueEpisodesSync()
            .filter { it.id != currentEp.id && it.id !in sessionSkippedEpisodeIds && !it.isCompleted && !it.isDismissed }
            .take(UPCOMING_QUEUE_ITEMS)
        val list = mutableListOf<MediaItem>()
        list.add(currentItem)
        for (ep in upcomingEpisodes) {
            list.add(createPlayableEpisodeItem(ep))
        }
        return list
    }

    private fun applyShowSettings(episode: Episode, podcast: Podcast?) {
        checkMainThread()
        val speed = if (episode.isLive) 1.0f else (podcast?.playbackSpeed ?: 1.0f)
        val skipIntro = if (episode.isLive) 0 else (podcast?.skipIntroSeconds ?: 0)
        val skipOutro = if (episode.isLive) 0 else (podcast?.skipOutroSeconds ?: 0)

        PlaybackStateManager.setEpisode(
            episode = episode,
            speed = speed,
            skipIntro = skipIntro,
            skipOutro = skipOutro,
            isPlaying = player.isPlaying
        )
        player.playbackParameters = PlaybackParameters(speed)
        hasPrefetchedUpcomingNews = false
        observeCurrentPodcast(episode.podcastId)
    }

    private fun observeCurrentPodcast(podcastId: String) {
        currentPodcastObserveJob?.cancel()
        currentPodcastObserveJob = serviceScope.launch {
            database.podcastDao().getPodcastById(podcastId).collect { podcast ->
                if (podcast != null) {
                    checkMainThread()
                    val currentEp = PlaybackStateManager.state.value.currentEpisode
                    if (currentEp != null && currentEp.podcastId == podcast.id && !currentEp.isLive) {
                        val newSpeed = podcast.playbackSpeed
                        if (player.playbackParameters.speed != newSpeed) {
                            player.playbackParameters = PlaybackParameters(newSpeed)
                            PlaybackStateManager.setSpeed(newSpeed)
                        }
                        val skipIntro = podcast.skipIntroSeconds
                        val skipOutro = podcast.skipOutroSeconds
                        PlaybackStateManager.update { state ->
                            state.copy(
                                playbackSpeed = newSpeed,
                                skipIntroSeconds = skipIntro,
                                skipOutroSeconds = skipOutro,
                                isPlaying = player.isPlaying
                            )
                        }
                    }
                }
            }
        }
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun startQueueMirroring() {
        queueMirrorJob?.cancel()
        queueMirrorJob = serviceScope.launch {
            database.queueDao().getQueueEpisodes()
                .debounce(300L)
                .collect { queueEpisodes ->
                    val currentEpId = rawPlayer.currentMediaItem?.mediaId
                    if (currentEpId != null && !rawPlayer.isPlaying) {
                        val dbEp = withContext(Dispatchers.IO) {
                            database.episodeDao().getEpisodeByIdSync(currentEpId)
                        }
                        if (dbEp != null && (dbEp.isCompleted || dbEp.isDismissed) && queueEpisodes.none { it.id == currentEpId }) {
                            android.util.Log.i("PlaybackService", "startQueueMirroring: loaded episode '${dbEp.title}' is now completed/dismissed. Priming next queue episode.")
                            loadAndPrimeTopQueueItem()
                            return@collect
                        }
                    }
                    syncUpcomingItemsWithQueue(queueEpisodes)
                }
        }
    }

    /**
     * Keeps the player's "up next" items (what Android Auto, the lock screen and Bluetooth head
     * units show as the queue) in step with the programmed queue: the next [UPCOMING_QUEUE_ITEMS]
     * episodes after whatever is playing. Called when the queue changes AND whenever the playing
     * episode changes, so starting a single episode from Android Auto still shows the rest of the
     * queue (all shows), not just that one episode.
     */
    private fun syncUpcomingItemsWithQueue(queueEpisodes: List<Episode>, excludeIds: Set<String> = emptySet()) {
        checkMainThread()
        val currentItem = rawPlayer.currentMediaItem ?: return
        if (PlaybackStateManager.state.value.currentEpisode?.isLive == true) return
        val currentEpId = currentItem.mediaId

        val upcoming = queueEpisodes
            .filter { it.id != currentEpId && it.id !in excludeIds && it.id !in sessionSkippedEpisodeIds && !it.isCompleted && !it.isDismissed && !it.isLive }
            .take(UPCOMING_QUEUE_ITEMS)

        val newUpcomingItems = upcoming.map { createPlayableEpisodeItem(it) }
        val currentIndex = rawPlayer.currentMediaItemIndex
        val totalCount = rawPlayer.mediaItemCount

        val existingUpcomingIds = mutableListOf<String>()
        for (i in (currentIndex + 1) until totalCount) {
            existingUpcomingIds.add(rawPlayer.getMediaItemAt(i).mediaId)
        }
        val newUpcomingIds = newUpcomingItems.map { it.mediaId }

        if (existingUpcomingIds != newUpcomingIds) {
            if (totalCount > currentIndex + 1) {
                rawPlayer.removeMediaItems(currentIndex + 1, totalCount)
            }
            if (newUpcomingItems.isNotEmpty()) {
                rawPlayer.addMediaItems(newUpcomingItems)
            }
        }
    }

    /** True when the phone has a working internet connection (or when it can't tell). */
    private fun isNetworkAvailable(): Boolean = try {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        caps != null &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Exception) {
        true
    }

    private suspend fun pickTopPlayableQueueEpisode(excludeIds: Set<String> = emptySet()): Episode? {
        val queue = database.queueDao().getQueueEpisodesSync()
            .filter { !it.isCompleted && !it.isDismissed && it.id !in excludeIds }
        val unskipped = queue.firstOrNull { it.id !in sessionSkippedEpisodeIds }
        if (unskipped != null) return unskipped
        if (queue.isNotEmpty()) {
            sessionSkippedEpisodeIds.clear()
            return queue.first()
        }
        return database.episodeDao().getRecentUnplayedEpisodesSync(5)
            .firstOrNull { !it.isCompleted && !it.isDismissed && it.id !in excludeIds }
    }

    private fun loadAndPrimeTopQueueItem() {
        serviceScope.launch(Dispatchers.IO) {
            database.queueDao().purgeLiveItemsFromQueue()
            val topEpisode = pickTopPlayableQueueEpisode() ?: return@launch
            val podcast = database.podcastDao().getPodcastByIdSync(topEpisode.podcastId)

            val playlist = buildPlaylistForCurrentEpisode(topEpisode)

            withContext(Dispatchers.Main) {
                checkMainThread()
                if (rawPlayer.isPlaying) return@withContext
                applyShowSettings(topEpisode, podcast)
                val startPosMs = computeSafeStartPositionMs(topEpisode, podcast)
                player.setMediaItems(playlist, 0, startPosMs)
                player.prepare()
                player.pause()
            }
        }
    }

    private fun loadAndPlayTopQueueItem() {
        errorRetryJob?.cancel()
        networkRetryCount = 0
        serviceScope.launch(Dispatchers.IO) {
            database.queueDao().purgeLiveItemsFromQueue()
            val topEpisode = pickTopPlayableQueueEpisode() ?: return@launch
            val podcast = database.podcastDao().getPodcastByIdSync(topEpisode.podcastId)

            stopLiveInactivityWatchdog()
            LiveSessionManager.clearLiveSession(applicationContext)

            val playlist = buildPlaylistForCurrentEpisode(topEpisode)

            withContext(Dispatchers.Main) {
                checkMainThread()
                applyShowSettings(topEpisode, podcast)
                val startPosMs = computeSafeStartPositionMs(topEpisode, podcast)
                player.setMediaItems(playlist, 0, startPosMs)
                player.prepare()
                player.play()
            }
        }
    }

    private var liveInactivityJob: Job? = null

    private fun startLiveInactivityWatchdog() {
        liveInactivityJob?.cancel()
        liveInactivityJob = serviceScope.launch {
            delay(LiveSessionManager.LIVE_INACTIVITY_TIMEOUT_MS)
            if (isActive) {
                val currentEp = PlaybackStateManager.state.value.currentEpisode
                if (currentEp?.isLive == true && !player.isPlaying) {
                    android.util.Log.i("PlaybackService", "Live station paused for >= 90 minutes. Reverting back to main playlist.")
                    LiveSessionManager.clearLiveSession(applicationContext)
                    loadAndPrimeTopQueueItem()
                }
            }
        }
    }

    private fun stopLiveInactivityWatchdog() {
        liveInactivityJob?.cancel()
        liveInactivityJob = null
    }

    private fun loadAndPlayEpisode(episodeId: String, podcastId: String?, startPositionOverrideMs: Long? = null) {
        errorRetryJob?.cancel()
        networkRetryCount = 0
        sessionSkippedEpisodeIds.remove(episodeId)
        val currentId = PlaybackStateManager.state.value.currentEpisode?.id
        if (currentId != null && currentId != episodeId) {
            recordPlaybackHistory(currentId)
        }
        serviceScope.launch(Dispatchers.IO) {
            val episode = database.episodeDao().getEpisodeByIdSync(episodeId) ?: return@launch
            val podcast = if (podcastId != null) database.podcastDao().getPodcastByIdSync(podcastId) else database.podcastDao().getPodcastByIdSync(episode.podcastId)

            stopLiveInactivityWatchdog()
            if (episode.isLive) {
                LiveSessionManager.recordPlaybackActive(applicationContext, episode)
            } else {
                LiveSessionManager.clearLiveSession(applicationContext)
            }

            val playlist = if (episode.isLive) listOf(createPlayableEpisodeItem(episode)) else buildPlaylistForCurrentEpisode(episode)

            withContext(Dispatchers.Main) {
                checkMainThread()
                applyShowSettings(episode, podcast)
                val startPosMs = computeSafeStartPositionMs(episode, podcast, startPositionOverrideMs)
                explicitStartEpisodeId = if (startPositionOverrideMs != null && !episode.isLive) episode.id else null
                player.setMediaItems(playlist, 0, startPosMs)
                player.prepare()
                player.play()
            }
        }
    }

    private fun startProgressTracker() {
        progressJob?.cancel()
        progressJob = serviceScope.launch {
            var tickCount = 0
            while (isActive) {
                checkMainThread()
                val currentPos = player.currentPosition
                val duration = player.duration
                val buffered = player.bufferedPosition

                PlaybackStateManager.setProgress(currentPos, duration, buffered)
                LiveSessionManager.recordListeningHeartbeat(applicationContext)

                // Pre-fetch upcoming NEWS feed at 90% progress
                if (!hasPrefetchedUpcomingNews && duration > 30_000L && currentPos >= (duration * 0.90)) {
                    hasPrefetchedUpcomingNews = true
                    prefetchUpcomingNewsIfEligible()
                }

                // Periodically persist playback progress every 10 seconds (20 ticks)
                tickCount++
                // 30 seconds of uninterrupted playback means the last error has recovered;
                // give the next interruption (call, tunnel, Bluetooth hop) a fresh retry budget
                if (tickCount == 60) {
                    networkRetryCount = 0
                }
                if (tickCount % 20 == 0) {
                    persistCurrentProgress()
                }

                // Check Skip Outro rule (only when episode is longer than skipOutro + 15s)
                val currentState = PlaybackStateManager.state.value
                val skipOutroMs = currentState.skipOutroSeconds * 1000L
                if (skipOutroMs > 0 && duration > skipOutroMs + 15_000L && (duration - currentPos) <= skipOutroMs) {
                    val epId = currentState.currentEpisode?.id
                    if (epId != null) {
                        onEpisodeFinished(epId)
                    }
                    playNextQueueEpisode(excludeId = epId)
                    break
                }

                delay(500)
            }
        }
    }

    private fun stopProgressTracker() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun persistCurrentProgress() {
        checkMainThread()
        val currentEpisode = PlaybackStateManager.state.value.currentEpisode ?: return
        val playerPosMs = player.currentPosition
        val statePosMs = PlaybackStateManager.state.value.currentPositionMs
        val savedPosMs = currentEpisode.playbackPositionSeconds * 1000L
        // If the player is idle/errored and reports 0, preserve the in-memory or saved position
        // so a Source error never overwrites the listener's saved timestamp with 0.
        val effectivePosMs = when {
            playerPosMs > 0L -> playerPosMs
            player.playbackState == Player.STATE_IDLE && statePosMs > 0L -> statePosMs
            player.playbackState == Player.STATE_IDLE && savedPosMs > 0L -> savedPosMs
            else -> playerPosMs.coerceAtLeast(0L)
        }
        val currentPosSec = (effectivePosMs / 1000L).coerceAtLeast(0L)
        if (currentPosSec == 0L && currentEpisode.playbackPositionSeconds > 0L && player.playbackState == Player.STATE_IDLE) {
            return
        }
        val rawDuration = player.duration
        val isCompleted = rawDuration > 30_000L && playerPosMs >= (rawDuration * 0.98)

        EagerApp.instance.appScope.launch(Dispatchers.IO) {
            repository.updatePlaybackProgress(currentEpisode.id, currentPosSec, isCompleted)
        }
    }

    private fun handleEpisodeEnded(forceEnd: Boolean = false) {
        checkMainThread()
        val currentEpisode = PlaybackStateManager.state.value.currentEpisode ?: return
        val currentPos = player.currentPosition
        val duration = player.duration
        val skipOutroMs = PlaybackStateManager.state.value.skipOutroSeconds * 1000L

        if (currentEofEpisodeId != currentEpisode.id) {
            currentEofEpisodeId = currentEpisode.id
            eofReconnectCount = 0
        }

        // Safety verification against premature stream severance (weak connection / dropped socket):
        // If duration is valid (> 30s) and playback stopped far before the actual ending:
        if (!forceEnd && duration > 30_000L && (duration - currentPos) > maxOf(20_000L, skipOutroMs) && eofReconnectCount < 3) {
            eofReconnectCount++
            android.util.Log.w(
                "PlaybackService",
                "handleEpisodeEnded: Premature EOF detected (attempt $eofReconnectCount/3) at ${currentPos / 1000}s / ${duration / 1000}s for '${currentEpisode.title}'. Attempting reconnect."
            )
            persistCurrentProgress()
            serviceScope.launch(Dispatchers.Main) {
                PlaybackStateManager.setBuffering(true)
                delay(1500)
                try {
                    player.prepare()
                    player.seekTo(currentPos)
                    player.play()
                } catch (e: Exception) {
                    android.util.Log.e("PlaybackService", "Failed to resume after premature EOF", e)
                    player.pause()
                }
            }
            return
        }

        android.util.Log.i("PlaybackService", "handleEpisodeEnded: finished '${currentEpisode.title}', advancing queue")
        onEpisodeFinished(currentEpisode.id)
        playNextQueueEpisode(excludeId = currentEpisode.id)
    }

    private fun onEpisodeFinished(episodeId: String) {
        EagerApp.instance.appScope.launch(Dispatchers.IO) {
            repository.markEpisodeFinished(episodeId)
            reportSuggestionProgress(episodeId, null)
            try {
                val syncMgr = com.eagertolisten.app.data.sync.SyncManager(applicationContext)
                if (syncMgr.state.value.folderUri != null && syncMgr.state.value.autoSyncEnabled) {
                    syncMgr.performSync()
                }
            } catch (e: Exception) {
                Log.w("PlaybackService", "Auto-sync after finish failed: ${e.message}")
            }
            try {
                com.eagertolisten.app.data.download.PodcastDownloadManager.enqueueAutoDownload(applicationContext)
            } catch (e: Exception) {
                Log.w("PlaybackService", "Auto-download after finish failed: ${e.message}")
            }
        }
    }

    private fun onEpisodeSkipped(episodeId: String, positionMs: Long) {
        val posSec = (positionMs / 1000L).coerceAtLeast(0L)
        EagerApp.instance.appScope.launch(Dispatchers.IO) {
            repository.markEpisodeSkipped(episodeId, posSec)
            reportSuggestionProgress(episodeId, posSec)
        }
    }

    /**
     * Does nothing for an episode that wasn't suggested. The app's own suggestions learn from this on
     * the phone; a suggestion feed is only told if the listener turned that on.
     */
    private suspend fun reportSuggestionProgress(episodeId: String, positionSeconds: Long?) {
        try {
            val episode = database.episodeDao().getEpisodeByIdSync(episodeId) ?: return
            com.eagertolisten.app.data.suggest.SuggestionRepository.getInstance(applicationContext).recordListening(episode, positionSeconds)
            RatingSender.reportProgress(applicationContext, episode, positionSeconds)
        } catch (e: Exception) {
            Log.w("PlaybackService", "Suggestion progress not saved: ${e.message}")
        }
    }

    private fun onEpisodeLeft(episodeId: String, positionMs: Long) {
        val posSec = (positionMs / 1000L).coerceAtLeast(0L)
        EagerApp.instance.appScope.launch(Dispatchers.IO) {
            // Through the repository so an episode already marked played (e.g. left in its last 2%)
            // is never flipped back to unplayed (invariant I2). The raw DAO write didn't check.
            repository.updatePlaybackProgress(episodeId, posSec, isCompleted = false)
            reportSuggestionProgress(episodeId, posSec)
        }
    }

    private fun playNextQueueEpisode(excludeId: String? = null) {
        checkMainThread()
        val currentId = PlaybackStateManager.state.value.currentEpisode?.id
        recordPlaybackHistory(currentId)
        val excluded = setOfNotNull(currentId, excludeId)
        serviceScope.launch(Dispatchers.IO) {
            val next = pickTopPlayableQueueEpisode(excludeIds = excluded)
            if (next != null) {
                playNextQueueEpisodeWithNewsCheck(next, excluded)
            } else {
                withContext(Dispatchers.Main) {
                    checkMainThread()
                    if (rawPlayer.hasNextMediaItem()) {
                        rawPlayer.seekToNextMediaItem()
                        if (rawPlayer.playbackState == Player.STATE_IDLE) {
                            rawPlayer.prepare()
                        }
                        rawPlayer.play()
                    } else {
                        rawPlayer.stop()
                        PlaybackStateManager.setPlaying(false)
                        PlaybackStateManager.setBuffering(false)
                    }
                }
            }
        }
    }

    private fun prefetchUpcomingNewsIfEligible() {
        serviceScope.launch(Dispatchers.IO) {
            val currentId = PlaybackStateManager.state.value.currentEpisode?.id
            val upcoming = database.queueDao().getQueueEpisodesSync().firstOrNull { it.id != currentId && !it.isCompleted } ?: return@launch
            val podcast = database.podcastDao().getPodcastByIdSync(upcoming.podcastId)
            if (podcast?.playOrderStrategy == "NEWS") {
                android.util.Log.i("PlaybackService", "Pre-fetching upcoming NEWS feed: ${podcast.title}")
                try {
                    withTimeout(8000L) {
                        repository.refreshFeed(podcast.id)
                    }
                    repository.purgeExpiredNewsEpisodes()
                } catch (e: Exception) {
                    android.util.Log.w("PlaybackService", "Pre-fetch of upcoming news failed", e)
                }
            }
        }
    }

    fun performSeekForward(incrementMs: Long = PlayerSettings.current().seekForwardMs) {
        checkMainThread()
        val currentEp = PlaybackStateManager.state.value.currentEpisode
        val rawDuration = rawPlayer.duration
        val fallbackDuration = (currentEp?.durationSeconds ?: 0L) * 1000L
        val durationMs = if (rawDuration > 0) rawDuration else fallbackDuration
        val currentPos = rawPlayer.currentPosition.coerceAtLeast(0L)
        val skipOutro = PlaybackStateManager.state.value.skipOutroSeconds

        val (result, targetPos) = coordinator.calculateSeekForward(
            currentPosMs = currentPos,
            durationMs = durationMs,
            skipOutroSeconds = skipOutro,
            incrementMs = incrementMs
        )

        if (result == SeekForwardResult.FINISH_EPISODE) {
            android.util.Log.i("PlaybackService", "performSeekForward: reached end of episode ($currentPos + $incrementMs >= $targetPos). Finishing and advancing.")
            if (currentEp != null) {
                onEpisodeFinished(currentEp.id)
            }
            playNextQueueEpisode()
        } else {
            rawPlayer.seekTo(targetPos)
            PlaybackStateManager.setProgress(targetPos, durationMs, rawPlayer.bufferedPosition)
            persistCurrentProgress()
        }
    }

    fun performSeekBack(decrementMs: Long = PlayerSettings.current().seekBackMs) {
        checkMainThread()
        val currentPos = rawPlayer.currentPosition.coerceAtLeast(0L)
        val skipIntro = PlaybackStateManager.state.value.skipIntroSeconds
        val targetPos = coordinator.calculateSeekBack(
            currentPosMs = currentPos,
            skipIntroSeconds = skipIntro,
            decrementMs = decrementMs
        )
        val duration = rawPlayer.duration
        rawPlayer.seekTo(targetPos)
        PlaybackStateManager.setProgress(targetPos, duration, rawPlayer.bufferedPosition)
        persistCurrentProgress()
    }

    /** Android Auto / notification custom buttons, labelled with the user's current skip times. */
    private fun buildCustomLayout(): List<CommandButton> {
        val settings = PlayerSettings.current()
        val customSkipBtn = CommandButton.Builder()
            .setDisplayName("Skip episode")
            .setSessionCommand(SessionCommand(CUSTOM_ACTION_SKIP_NEXT, Bundle.EMPTY))
            .setIconResId(android.R.drawable.ic_media_next)
            .build()

        val customRewindBtn = CommandButton.Builder()
            .setDisplayName("Rewind ${settings.seekBackSeconds}s")
            .setSessionCommand(SessionCommand(CUSTOM_ACTION_REWIND, Bundle.EMPTY))
            .setIconResId(android.R.drawable.ic_media_rew)
            .build()

        val customForwardBtn = CommandButton.Builder()
            .setDisplayName("Forward ${settings.seekForwardSeconds}s")
            .setSessionCommand(SessionCommand(CUSTOM_ACTION_FAST_FORWARD, Bundle.EMPTY))
            .setIconResId(android.R.drawable.ic_media_ff)
            .build()

        val customInspirationBtn = CommandButton.Builder()
            .setDisplayName("Save Idea")
            .setSessionCommand(SessionCommand(CUSTOM_ACTION_SAVE_INSPIRATION, Bundle.EMPTY))
            .setIconResId(android.R.drawable.btn_star_big_on)
            .build()

        return listOf(customSkipBtn, customRewindBtn, customForwardBtn, customInspirationBtn)
    }

    /**
     * Next from a steering wheel, headset, Android Auto or the lock screen.
     * Default (JUMP): seek forward by the configured skip time, so a stray press never drops the episode.
     */
    fun handleRemoteNext() {
        when (PlayerSettings.current().remoteButtonAction) {
            RemoteButtonAction.JUMP -> performSeekForward(PlayerSettings.current().seekForwardMs)
            RemoteButtonAction.SKIP_EPISODE -> skipCurrentEpisode()
        }
    }

    /** Previous from a steering wheel, headset, Android Auto or the lock screen. */
    fun handleRemotePrevious() {
        when (PlayerSettings.current().remoteButtonAction) {
            RemoteButtonAction.JUMP -> performSeekBack(PlayerSettings.current().seekBackMs)
            RemoteButtonAction.SKIP_EPISODE -> playPreviousEpisodeOrRestart()
        }
    }

    fun skipCurrentEpisode() {
        checkMainThread()
        val currentEp = PlaybackStateManager.state.value.currentEpisode
        if (currentEp == null) {
            loadAndPlayTopQueueItem()
            return
        }
        val currentPosMs = rawPlayer.currentPosition.coerceAtLeast(0L)
        val rawDuration = rawPlayer.duration
        val fallbackDuration = currentEp.durationSeconds * 1000L
        val durationMs = if (rawDuration > 0) rawDuration else fallbackDuration
        val skipOutro = PlaybackStateManager.state.value.skipOutroSeconds

        val handled = coordinator.onExplicitSkip(
            episodeId = currentEp.id,
            currentPosMs = currentPosMs,
            durationMs = durationMs,
            skipOutroSeconds = skipOutro,
            nowMs = SystemClock.elapsedRealtime()
        )
        if (!handled) {
            android.util.Log.i("PlaybackService", "skipCurrentEpisode ignored (debounced within 1000ms)")
            return
        }

        if (rawPlayer.hasNextMediaItem()) {
            rawPlayer.seekToNextMediaItem()
            if (rawPlayer.playbackState == Player.STATE_IDLE) {
                rawPlayer.prepare()
            }
            rawPlayer.play()
        } else {
            playNextQueueEpisode(excludeId = currentEp.id)
        }
    }
    fun playPreviousEpisodeOrRestart() {
        checkMainThread()
        val currentEp = PlaybackStateManager.state.value.currentEpisode
        val currentPos = rawPlayer.currentPosition
        // If playing more than 5 seconds into the episode, restart current episode
        if (currentPos > 5_000L) {
            val skipIntro = PlaybackStateManager.state.value.skipIntroSeconds
            val startPosMs = if (skipIntro > 0) skipIntro * 1000L else 0L
            rawPlayer.seekTo(startPosMs)
            PlaybackStateManager.setProgress(startPosMs, rawPlayer.duration, rawPlayer.bufferedPosition)
            return
        }

        // At or near start (<= 5s): navigate to previous episode
        if (rawPlayer.hasPreviousMediaItem()) {
            rawPlayer.seekToPreviousMediaItem()
            if (rawPlayer.playbackState == Player.STATE_IDLE) {
                rawPlayer.prepare()
            }
            rawPlayer.play()
            return
        }

        val previousId = playbackHistory.removeLastOrNull()
        if (previousId != null) {
            loadAndPlayEpisode(previousId, null)
        } else {
            rawPlayer.seekTo(0L)
            PlaybackStateManager.setProgress(0L, rawPlayer.duration, rawPlayer.bufferedPosition)
        }
    }


    /**
     * Requirement 6: When the next podcast is expected to be a NEWS one, update that podcast
     * feed before playing to make sure the content is timely and correct.
     */
    private suspend fun playNextQueueEpisodeWithNewsCheck(next: Episode, excludeIds: Set<String> = emptySet()) {
        val podcast = database.podcastDao().getPodcastByIdSync(next.podcastId)
        if (podcast?.playOrderStrategy == "NEWS") {
            android.util.Log.i("PlaybackService", "Next podcast is NEWS ('${podcast.title}'). Performing just-in-time feed update before playback...")
            try {
                val repo = PodcastRepository(applicationContext)
                withTimeout(6000L) {
                    repo.refreshFeed(podcast.id)
                }
                repo.purgeExpiredNewsEpisodes()
            } catch (e: Exception) {
                android.util.Log.w("PlaybackService", "Just-in-time news feed update timed out or failed; playing existing queued episode", e)
            }

            // Pick the latest top queue episode after refresh, skipping the episode that just ended
            // (it can still be at the top of the queue until its "finished" write lands).
            val finishedId = PlaybackStateManager.state.value.currentEpisode?.id
            val allExcluded = excludeIds + setOfNotNull(finishedId)
            val refreshedNext = pickTopPlayableQueueEpisode(excludeIds = allExcluded) ?: next
            serviceScope.launch(Dispatchers.Main) {
                loadAndPlayEpisode(refreshedNext.id, refreshedNext.podcastId)
            }
        } else {
            serviceScope.launch(Dispatchers.Main) {
                loadAndPlayEpisode(next.id, next.podcastId)
            }
        }
    }

    /**
     * Requirement 7: Content creator inspiration bookmarking from Android Auto or app
     */
    /**
     * Save Idea: bookmark the moment you just heard. It starts BOOKMARK_LEAD_IN_SECONDS before the
     * tap and leaves the note empty for you to fill in; the source (car, player) goes in the tags.
     */
    fun saveCurrentInspiration(source: String = "Android Auto") {
        val currentEp = PlaybackStateManager.state.value.currentEpisode ?: return
        val posSec = (player.currentPosition / 1000L - com.eagertolisten.app.data.sync.BookmarkArchive.LEAD_IN_SECONDS).coerceAtLeast(0L)
        serviceScope.launch(Dispatchers.IO) {
            val clip = InspirationClip(
                episodeId = currentEp.id,
                podcastId = currentEp.podcastId,
                podcastTitle = currentEp.podcastTitle,
                episodeTitle = currentEp.title,
                timestampSeconds = posSec,
                audioUrl = currentEp.audioUrl,
                note = "",
                tags = "Inspiration, $source"
            )
            database.inspirationDao().insertInspiration(clip)
            android.util.Log.i("PlaybackService", "Saved bookmark for '${currentEp.title}' at ${posSec}s from $source")
        }
    }

    private fun getNewsRetentionDays(): Int {
        val prefs = applicationContext.getSharedPreferences("eager_settings", Context.MODE_PRIVATE)
        return prefs.getInt("default_news_days", 3)
    }

    private fun createCategoryItem(
        id: String,
        title: String,
        subtitle: String,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
    ): MediaItem {
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(mediaType)
                    .build()
            )
            .build()
    }

    private fun createPodcastFolderItem(podcast: Podcast): MediaItem {
        return MediaItem.Builder()
            .setMediaId("podcast_${podcast.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(podcast.title)
                    .setArtist(podcast.author ?: "Podcast")
                    .setArtworkUri(podcast.artworkUrl?.let { Uri.parse(it) })
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST)
                    .build()
            )
            .build()
    }

    private fun createPlayableEpisodeItem(episode: Episode, prefix: String = ""): MediaItem {
        val downloadPrefix = if (episode.isDownloaded) "💾 " else ""
        val titleText = if (prefix.isNotEmpty()) "$prefix$downloadPrefix${episode.title}" else "$downloadPrefix${episode.title}"
        val artistText = if (episode.isDownloaded) "✓ Downloaded • ${episode.podcastTitle}" else episode.podcastTitle
        val metadata = MediaMetadata.Builder()
            .setTitle(titleText)
            .setArtist(artistText)
            .setSubtitle(artistText)
            .setArtworkUri(episode.artworkUrl?.let { Uri.parse(it) })
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
            .build()

        val localFile = if (episode.isDownloaded && !episode.localFilePath.isNullOrBlank()) File(episode.localFilePath) else null
        val uri = if (localFile != null && localFile.exists() && localFile.length() > 1024L) {
            android.util.Log.i("PlaybackService", "Playing offline local file: ${episode.localFilePath}")
            Uri.fromFile(localFile)
        } else {
            Uri.parse(episode.audioUrl)
        }

        return MediaItem.Builder()
            .setMediaId(episode.id)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun isSystemBrowseId(mediaId: String): Boolean {
        return mediaId == ROOT_ID ||
                mediaId == CATEGORY_PENDING_QUEUE ||
                mediaId == CATEGORY_HOT_LIST ||
                mediaId == CATEGORY_NEWS ||
                mediaId == CATEGORY_SUBSCRIPTIONS ||
                mediaId.startsWith("podcast_")
    }

    private fun cleanVoiceQuery(query: String): String {
        var s = query.lowercase().trim()

        // Strip app target phrases
        s = s.replace(" on eager to listen", "")
            .replace(" in eager to listen", "")
            .replace(" with eager to listen", "")
            .replace(" using eager to listen", "")

        // Strip common voice command prefixes
        val prefixes = listOf(
            "play the podcast ",
            "play podcast ",
            "listen to the podcast ",
            "listen to podcast ",
            "play the show ",
            "listen to the show ",
            "play ",
            "listen to ",
            "resume ",
            "start ",
            "open "
        )
        for (prefix in prefixes) {
            if (s.startsWith(prefix)) {
                s = s.substring(prefix.length).trim()
                break
            }
        }

        // Strip noise suffixes
        val suffixes = listOf(
            " podcast",
            " show",
            " episodes",
            " episode"
        )
        for (suffix in suffixes) {
            if (s.endsWith(suffix)) {
                s = s.removeSuffix(suffix).trim()
            }
        }

        // Clean punctuation
        s = s.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()
        s = s.replace(Regex("\\s+"), " ")

        return s
    }

    private suspend fun getPlayOrderSortedEpisodesForPodcast(podcastId: String): List<Episode> {
        val podcast = database.podcastDao().getPodcastByIdSync(podcastId)
        val allEpisodes = database.episodeDao().getEpisodesForPodcastSync(podcastId)
            .filter { !it.isLive && it.liveStatus == null }
        if (allEpisodes.isEmpty()) return emptyList()

        val (unplayed, completed) = allEpisodes.partition { !it.isCompleted }
        val strategy = try {
            com.eagertolisten.app.data.model.PlayOrderStrategy.valueOf(podcast?.playOrderStrategy ?: "EVERGREEN")
        } catch (_: Exception) {
            com.eagertolisten.app.data.model.PlayOrderStrategy.EVERGREEN
        }

        val sortedUnplayed = when (strategy) {
            com.eagertolisten.app.data.model.PlayOrderStrategy.CHRONOLOGICAL -> {
                unplayed.sortedBy { it.publishedAt }
            }
            com.eagertolisten.app.data.model.PlayOrderStrategy.NEWS -> {
                val defaultDays = getNewsRetentionDays()
                val retentionDays = if (podcast != null && podcast.newsRetentionDays > 0) podcast.newsRetentionDays else defaultDays
                val cutoff = System.currentTimeMillis() - (retentionDays.toLong() * 86_400_000L)
                val fresh = unplayed.filter { it.publishedAt >= cutoff }.sortedBy { it.publishedAt }
                fresh.ifEmpty { unplayed.sortedByDescending { it.publishedAt } }
            }
            com.eagertolisten.app.data.model.PlayOrderStrategy.REVERSE_CHRONOLOGICAL,
            com.eagertolisten.app.data.model.PlayOrderStrategy.EVERGREEN -> {
                unplayed.sortedByDescending { it.publishedAt }
            }
        }

        return sortedUnplayed + completed.sortedByDescending { it.publishedAt }
    }

    private suspend fun findPlayableItemForQuery(rawQuery: String): MediaItem? {
        val clean = cleanVoiceQuery(rawQuery)
        android.util.Log.i("PlaybackService", "findPlayableItemForQuery: raw='$rawQuery', clean='$clean'")

        // Check A: App-level or resume queries (empty, "eager to listen", "my podcast", "queue", "playlist")
        if (clean.isEmpty() ||
            clean == "eager to listen" ||
            clean == "eager" ||
            clean == "my podcast" ||
            clean == "podcasts" ||
            clean == "queue" ||
            clean == "pending playlist" ||
            clean == "playlist" ||
            clean == "continue" ||
            clean == "resume") {
            val top = database.queueDao().getQueueEpisodesSync().firstOrNull()
                ?: database.episodeDao().getRecentUnplayedEpisodesSync(1).firstOrNull()
            if (top != null) return createPlayableEpisodeItem(top)
        }

        // Check B: Flagship podcast ("Eager to Be Healthy")
        if (clean.contains("eager to be healthy") ||
            clean.contains("eagertobehealthy") ||
            clean.contains("eager healthy") ||
            clean.contains("health and happiness") ||
            clean == "eager") {
            val podcasts = database.podcastDao().searchPodcastsSync("Eager to Be Healthy", 5)
            val eagerPodcast = podcasts.firstOrNull { 
                it.title.contains("Healthy", ignoreCase = true) || it.feedUrl.contains("eagertobehealthy", ignoreCase = true)
            } ?: podcasts.firstOrNull()
            
            if (eagerPodcast != null) {
                val targetEp = getPlayOrderSortedEpisodesForPodcast(eagerPodcast.id).firstOrNull()
                if (targetEp != null) return createPlayableEpisodeItem(targetEp)
            }
        }

        // Check C: Search Podcasts by title or author
        val matchingPodcasts = database.podcastDao().searchPodcastsSync(clean, 5)
        if (matchingPodcasts.isNotEmpty()) {
            val podcast = matchingPodcasts.first()
            val targetEp = getPlayOrderSortedEpisodesForPodcast(podcast.id).firstOrNull()
            if (targetEp != null) return createPlayableEpisodeItem(targetEp)
        }

        // Check D: Token search for podcast name
        val stopWords = setOf("the", "a", "an", "and", "or", "in", "on", "at", "to", "for", "with", "by", "of")
        val tokens = clean.split(" ").filter { it.length > 2 && it !in stopWords }
        for (token in tokens) {
            val tokenPodcasts = database.podcastDao().searchPodcastsSync(token, 3)
            if (tokenPodcasts.isNotEmpty()) {
                val podcast = tokenPodcasts.first()
                val targetEp = getPlayOrderSortedEpisodesForPodcast(podcast.id).firstOrNull()
                if (targetEp != null) return createPlayableEpisodeItem(targetEp)
            }
        }

        // Check E: Search Episodes by title or podcastTitle
        val matchingEpisodes = database.episodeDao().searchEpisodesSync(clean, 5)
        if (matchingEpisodes.isNotEmpty()) {
            val targetEp = matchingEpisodes.firstOrNull { !it.isCompleted } ?: matchingEpisodes.first()
            return createPlayableEpisodeItem(targetEp)
        }

        // Check F: Episode search by tokens
        for (token in tokens) {
            val tokenEpisodes = database.episodeDao().searchEpisodesSync(token, 5)
            if (tokenEpisodes.isNotEmpty()) {
                val targetEp = tokenEpisodes.firstOrNull { !it.isCompleted } ?: tokenEpisodes.first()
                return createPlayableEpisodeItem(targetEp)
            }
        }

        return null
    }

    private fun <T> coroutineFuture(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch(Dispatchers.IO) {
            try {
                val result = block()
                future.set(result)
            } catch (e: Throwable) {
                future.setException(e)
            }
        }
        return future
    }

    private inner class CustomMediaLibrarySessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT))
                .add(SessionCommand(SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN))
                .add(SessionCommand(SessionCommand.COMMAND_CODE_LIBRARY_GET_ITEM))
                .add(SessionCommand(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH))
                .add(SessionCommand(SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT))
                .add(SessionCommand(CUSTOM_ACTION_REWIND, Bundle.EMPTY))
                .add(SessionCommand(CUSTOM_ACTION_FAST_FORWARD, Bundle.EMPTY))
                .add(SessionCommand(CUSTOM_ACTION_SKIP_NEXT, Bundle.EMPTY))
                .add(SessionCommand(CUSTOM_ACTION_SKIP_PREVIOUS, Bundle.EMPTY))
                .add(SessionCommand(CUSTOM_ACTION_SAVE_INSPIRATION, Bundle.EMPTY))
                .build()

            // Keep COMMAND_SEEK_TO_NEXT / PREVIOUS enabled so Media3's MediaSessionStub and
            // MediaSessionLegacyStub accept car steering wheel / Bluetooth AVRCP next/prev buttons
            // and route them into ForwardingPlayer.seekToNext() / seekToPrevious(), which follow the
            // remote-button setting (handleRemoteNext / handleRemotePrevious).
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .add(Player.COMMAND_SEEK_FORWARD)
                .add(Player.COMMAND_SEEK_BACK)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .build()

            val autoCustomLayout = buildCustomLayout()
            session.setCustomLayout(autoCustomLayout)

            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(playerCommands)
                .setCustomLayout(autoCustomLayout)
                .build()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val rootItem = MediaItem.Builder()
                .setMediaId(ROOT_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Eager to Listen")
                        .setIsPlayable(false)
                        .setIsBrowsable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = coroutineFuture {
            val items = mutableListOf<MediaItem>()
            when (parentId) {
                ROOT_ID -> {
                    items.add(createCategoryItem(CATEGORY_PENDING_QUEUE, "Pending Playlist", "Your programmed queue", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS))
                    items.add(createCategoryItem(CATEGORY_HOT_LIST, "Hot List", "Priority 1 Podcasts", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS))
                    items.add(createCategoryItem(CATEGORY_NEWS, "Daily News", "Fresh & Timely Updates", MediaMetadata.MEDIA_TYPE_FOLDER_NEWS))
                    items.add(createCategoryItem(CATEGORY_SUBSCRIPTIONS, "Podcasts", "All Subscribed Feeds", MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS))
                }
                CATEGORY_PENDING_QUEUE -> {
                    val episodes = database.queueDao().getQueueEpisodesSync().take(MAX_AUTO_BROWSE_ITEMS)
                    episodes.forEachIndexed { index, ep ->
                        val badge = if (index == 0) "#1 NEXT: " else "#${index + 1}: "
                        items.add(createPlayableEpisodeItem(ep, prefix = badge))
                    }
                }
                CATEGORY_HOT_LIST -> {
                    val episodes = database.episodeDao().getHotListEpisodesSync(50)
                    episodes.forEach { ep ->
                        items.add(createPlayableEpisodeItem(ep))
                    }
                }
                CATEGORY_NEWS -> {
                    val retentionDays = getNewsRetentionDays()
                    val cutoff = System.currentTimeMillis() - (retentionDays.toLong() * 86_400_000L)
                    val episodes = database.episodeDao().getRecentNewsEpisodesSync(cutoff, 50)
                    episodes.forEach { ep ->
                        items.add(createPlayableEpisodeItem(ep))
                    }
                }
                CATEGORY_SUBSCRIPTIONS -> {
                    val podcasts = database.podcastDao().getAllPodcastsSync()
                    podcasts.forEach { p ->
                        items.add(createPodcastFolderItem(p))
                    }
                }
                else -> {
                    if (parentId.startsWith("podcast_")) {
                        val podcastId = parentId.removePrefix("podcast_")
                        val episodes = getPlayOrderSortedEpisodesForPodcast(podcastId).take(MAX_AUTO_BROWSE_ITEMS)
                        episodes.forEach { ep ->
                            items.add(createPlayableEpisodeItem(ep))
                        }
                    }
                }
            }

            // Support Media3 pagination when requested by Android Auto
            val pagedItems = if (pageSize in 1 until Int.MAX_VALUE && page >= 0) {
                val fromIndex = (page * pageSize).coerceAtMost(items.size)
                val toIndex = ((page + 1) * pageSize).coerceAtMost(items.size)
                items.subList(fromIndex, toIndex)
            } else {
                items
            }
            LibraryResult.ofItemList(ImmutableList.copyOf(pagedItems), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> = coroutineFuture {
            when (mediaId) {
                ROOT_ID -> LibraryResult.ofItem(
                    createCategoryItem(ROOT_ID, "Eager to Listen", "Podcast Library"),
                    null
                )
                CATEGORY_PENDING_QUEUE -> LibraryResult.ofItem(
                    createCategoryItem(CATEGORY_PENDING_QUEUE, "Pending Playlist", "Your programmed queue"),
                    null
                )
                CATEGORY_HOT_LIST -> LibraryResult.ofItem(
                    createCategoryItem(CATEGORY_HOT_LIST, "Hot List", "Priority 1 Podcasts"),
                    null
                )
                CATEGORY_NEWS -> LibraryResult.ofItem(
                    createCategoryItem(CATEGORY_NEWS, "Daily News", "Fresh & Timely Updates"),
                    null
                )
                CATEGORY_SUBSCRIPTIONS -> LibraryResult.ofItem(
                    createCategoryItem(CATEGORY_SUBSCRIPTIONS, "Podcasts", "All Subscribed Feeds"),
                    null
                )
                else -> {
                    if (mediaId.startsWith("podcast_")) {
                        val podcastId = mediaId.removePrefix("podcast_")
                        val podcast = database.podcastDao().getPodcastByIdSync(podcastId)
                        if (podcast != null) {
                            LibraryResult.ofItem(createPodcastFolderItem(podcast), null)
                        } else {
                            LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                        }
                    } else {
                        val episode = database.episodeDao().getEpisodeByIdSync(mediaId)
                        if (episode != null) {
                            LibraryResult.ofItem(createPlayableEpisodeItem(episode), null)
                        } else {
                            LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                        }
                    }
                }
            }
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = coroutineFuture {
            // Check if user was listening to a live show that has since expired (> 90 min inactivity)
            val liveExpired = LiveSessionManager.isLiveSessionExpired(applicationContext)
            if (liveExpired) {
                LiveSessionManager.clearLiveSession(applicationContext)
            }

            // 1. Check current playing/paused episode (only if not already completed, dismissed, or expired)
            val currentEp = PlaybackStateManager.state.value.currentEpisode
            if (!liveExpired && currentEp != null) {
                val freshEp = database.episodeDao().getEpisodeByIdSync(currentEp.id)
                if (freshEp != null && !freshEp.isCompleted && !freshEp.isDismissed && freshEp.id !in sessionSkippedEpisodeIds) {
                    val podcast = database.podcastDao().getPodcastByIdSync(freshEp.podcastId)
                    val memPosMs = PlaybackStateManager.state.value.currentPositionMs
                    val rawPosMs = if (memPosMs > 0L) memPosMs else freshEp.playbackPositionSeconds * 1000L
                    val currentPos = computeSafeStartPositionMs(freshEp, podcast, rawPosMs)
                    val playlist = buildPlaylistForCurrentEpisode(freshEp)
                    serviceScope.launch(Dispatchers.Main) {
                        applyShowSettings(freshEp, podcast)
                    }
                    return@coroutineFuture MediaSession.MediaItemsWithStartPosition(
                        playlist,
                        0,
                        currentPos
                    )
                }
            }

            // 2. Fall back to top playable pending playlist item
            val first = pickTopPlayableQueueEpisode()
            if (first != null) {
                val podcast = database.podcastDao().getPodcastByIdSync(first.podcastId)
                val posMs = computeSafeStartPositionMs(first, podcast)
                val playlist = buildPlaylistForCurrentEpisode(first)
                serviceScope.launch(Dispatchers.Main) {
                    applyShowSettings(first, podcast)
                }
                return@coroutineFuture MediaSession.MediaItemsWithStartPosition(
                    playlist,
                    0,
                    posMs
                )
            }

            throw UnsupportedOperationException("No playable media found for resumption")
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> = coroutineFuture {
            val clean = cleanVoiceQuery(query)
            val episodes = database.episodeDao().searchEpisodesSync(clean, 20)
            val podcasts = database.podcastDao().searchPodcastsSync(clean, 5)
            session.notifySearchResultChanged(browser, query, episodes.size + podcasts.size, params)
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = coroutineFuture {
            val results = mutableListOf<MediaItem>()
            val clean = cleanVoiceQuery(query)
            val podcasts = database.podcastDao().searchPodcastsSync(clean, 5)
            val episodes = database.episodeDao().searchEpisodesSync(clean, 30)

            podcasts.forEach { p ->
                results.add(createPodcastFolderItem(p))
            }
            episodes.forEach { ep ->
                results.add(createPlayableEpisodeItem(ep))
            }

            LibraryResult.ofItemList(ImmutableList.copyOf(results), params)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = coroutineFuture {
            val resolvedList = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                val resolved = resolveMediaItem(item)
                resolvedList.add(resolved)
            }
            MediaSession.MediaItemsWithStartPosition(resolvedList, startIndex, startPositionMs)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> = coroutineFuture {
            mediaItems.map { resolveMediaItem(it) }
        }

        private suspend fun resolveMediaItem(item: MediaItem): MediaItem {
            // 1. Check Voice Search Query (Google Assistant / Gemini / MediaStore)
            val rawQuery = item.requestMetadata.searchQuery
                ?: item.requestMetadata.extras?.getString(MediaStore.EXTRA_MEDIA_TITLE)
                ?: item.requestMetadata.extras?.getString(SearchManager.QUERY)
                ?: item.requestMetadata.extras?.getString("query")
                ?: (if (!isSystemBrowseId(item.mediaId) && database.episodeDao().getEpisodeByIdSync(item.mediaId) == null) item.mediaId else null)

            android.util.Log.i("PlaybackService", "resolveMediaItem: mediaId='${item.mediaId}', rawQuery='$rawQuery'")

            if (!rawQuery.isNullOrBlank()) {
                val matched = findPlayableItemForQuery(rawQuery)
                if (matched != null) {
                    return matched
                }
            }

            // 2. Android Auto browse category / folder resolution
            when (item.mediaId) {
                CATEGORY_PENDING_QUEUE, ROOT_ID -> {
                    val top = database.queueDao().getQueueEpisodesSync().firstOrNull()
                    if (top != null) return createPlayableEpisodeItem(top)
                }
                CATEGORY_HOT_LIST -> {
                    val top = database.episodeDao().getHotListEpisodesSync(1).firstOrNull()
                    if (top != null) return createPlayableEpisodeItem(top)
                }
                CATEGORY_NEWS -> {
                    val retentionDays = getNewsRetentionDays()
                    val cutoff = System.currentTimeMillis() - (retentionDays * 24 * 60 * 60 * 1000L)
                    val top = database.episodeDao().getRecentNewsEpisodesSync(cutoff, 1).firstOrNull()
                    if (top != null) return createPlayableEpisodeItem(top)
                }
                CATEGORY_SUBSCRIPTIONS -> {
                    val top = database.queueDao().getQueueEpisodesSync().firstOrNull()
                    if (top != null) return createPlayableEpisodeItem(top)
                }
                else -> {
                    if (item.mediaId.startsWith("podcast_")) {
                        val podcastId = item.mediaId.removePrefix("podcast_")
                        val targetEp = getPlayOrderSortedEpisodesForPodcast(podcastId).firstOrNull()
                        if (targetEp != null) return createPlayableEpisodeItem(targetEp)
                    }
                }
            }

            // 3. Direct episode lookup by mediaId
            val episode = database.episodeDao().getEpisodeByIdSync(item.mediaId)
            if (episode != null) {
                return createPlayableEpisodeItem(episode)
            }

            // 4. Return item if already playable
            if (item.requestMetadata.mediaUri != null || item.localConfiguration?.uri != null) {
                return item
            }

            // 5. Ultimate Fallback: Never return unplayable media item to prevent YouTube Music failover
            val fallbackQueue = database.queueDao().getQueueEpisodesSync().firstOrNull()
            if (fallbackQueue != null) {
                return createPlayableEpisodeItem(fallbackQueue)
            }
            val fallbackUnplayed = database.episodeDao().getRecentUnplayedEpisodesSync(1).firstOrNull()
            if (fallbackUnplayed != null) {
                return createPlayableEpisodeItem(fallbackUnplayed)
            }

            return item
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CUSTOM_ACTION_REWIND -> {
                    performSeekBack(PlayerSettings.current().seekBackMs)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CUSTOM_ACTION_FAST_FORWARD -> {
                    performSeekForward(PlayerSettings.current().seekForwardMs)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CUSTOM_ACTION_SKIP_NEXT -> {
                    skipCurrentEpisode()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CUSTOM_ACTION_SKIP_PREVIOUS -> {
                    playPreviousEpisodeOrRestart()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CUSTOM_ACTION_SAVE_INSPIRATION -> {
                    val source = customCommand.customExtras.getString("source")
                        ?: args.getString("source")
                        ?: "Android Auto"
                    saveCurrentInspiration(source)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent
        ): Boolean {
            val keyEvent = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            if (keyEvent != null) {
                when (keyEvent.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                    KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
                    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> {
                        if (keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                            performSeekForward(PlayerSettings.current().seekForwardMs)
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                            handleRemoteNext()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND,
                    KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
                    KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                        if (keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                            performSeekBack(PlayerSettings.current().seekBackMs)
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        if (keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                            handleRemotePrevious()
                        }
                        return true
                    }
                }
            }
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }
    }

    override fun onDestroy() {
        checkMainThread()
        val currentEpisode = PlaybackStateManager.state.value.currentEpisode
        if (currentEpisode != null) {
            val currentPosSec = (player.currentPosition / 1000L).coerceAtLeast(0L)
            val rawDuration = player.duration
            val isCompleted = rawDuration > 30_000L && player.currentPosition >= (rawDuration * 0.98)
            EagerApp.instance.appScope.launch(Dispatchers.IO) {
                repository.updatePlaybackProgress(currentEpisode.id, currentPosSec, isCompleted)
            }
        }
        queueMirrorJob?.cancel()
        currentPodcastObserveJob?.cancel()
        progressJob?.cancel()
        stopLiveInactivityWatchdog()
        mediaLibrarySession?.run {
            player.release()
            release()
            mediaLibrarySession = null
        }
        serviceScope.cancel()
        super.onDestroy()
    }
}
