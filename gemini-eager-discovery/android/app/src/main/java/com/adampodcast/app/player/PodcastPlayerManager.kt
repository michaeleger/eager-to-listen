package com.adampodcast.app.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.adampodcast.app.model.AudioEnhancementPreset
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackUiState(
    val currentEpisode: PodcastEpisode? = null,
    val currentShow: PodcastShow? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
    val enhancementEnabled: Boolean = false,
    val enhancementPreset: AudioEnhancementPreset = AudioEnhancementPreset.VOICE_BOOST,
    val dspAttached: Boolean = false
)

class PodcastPlayerManager(
    context: Context,
    private val scope: CoroutineScope
) {
    private val dsp = AudioEnhancementController()
    private val exoPlayer = ExoPlayer.Builder(context.applicationContext).build()
    private var tickerJob: Job? = null

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                dsp.attachToSession(audioSessionId)
                val s = _state.value
                dsp.applySettings(s.enhancementEnabled, s.enhancementPreset)
                _state.update { it.copy(dspAttached = dsp.isDspAttached) }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying, errorMessage = null) }
                if (isPlaying) startTicker() else stopTicker()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val buffering = playbackState == Player.STATE_BUFFERING
                val dur = exoPlayer.duration.coerceAtLeast(0L)
                _state.update {
                    it.copy(
                        isBuffering = buffering,
                        durationMs = if (dur > 0) dur else it.durationMs
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = error.localizedMessage ?: "Playback failed"
                    )
                }
            }
        })
    }

    fun playEpisode(episode: PodcastEpisode, show: PodcastShow) {
        if (episode.audioUrl.isBlank()) {
            _state.update { it.copy(errorMessage = "Episode has no audio URL") }
            return
        }
        val current = _state.value
        _state.update {
            it.copy(
                currentEpisode = episode,
                currentShow = show,
                positionMs = 0L,
                durationMs = (episode.durationSec * 1000L).coerceAtLeast(0L),
                isBuffering = true,
                errorMessage = null
            )
        }
        val item = MediaItem.fromUri(episode.audioUrl)
        exoPlayer.setMediaItem(item)
        exoPlayer.prepare()
        dsp.attachToSession(exoPlayer.audioSessionId)
        dsp.applySettings(current.enhancementEnabled, current.enhancementPreset)
        exoPlayer.play()
        _state.update { it.copy(dspAttached = dsp.isDspAttached) }
    }

    fun selectEpisodeWithoutPlaying(episode: PodcastEpisode, show: PodcastShow) {
        if (_state.value.currentEpisode == null) {
            _state.update {
                it.copy(
                    currentEpisode = episode,
                    currentShow = show,
                    durationMs = (episode.durationSec * 1000L).coerceAtLeast(0L)
                )
            }
        }
    }

    fun togglePlayPause() {
        val ep = _state.value.currentEpisode ?: return
        val show = _state.value.currentShow ?: return
        if (exoPlayer.mediaItemCount == 0) {
            playEpisode(ep, show)
            return
        }
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
    }

    fun skipBack(seconds: Int = 15) {
        val target = (exoPlayer.currentPosition - seconds * 1000L).coerceAtLeast(0L)
        exoPlayer.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    fun skipForward(seconds: Int = 30) {
        val dur = exoPlayer.duration.takeIf { it > 0 } ?: _state.value.durationMs
        val raw = exoPlayer.currentPosition + seconds * 1000L
        val target = if (dur > 0) raw.coerceAtMost(dur) else raw
        exoPlayer.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        exoPlayer.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    fun setAudioEnhancement(enabled: Boolean, preset: AudioEnhancementPreset) {
        _state.update { it.copy(enhancementEnabled = enabled, enhancementPreset = preset) }
        dsp.attachToSession(exoPlayer.audioSessionId)
        dsp.applySettings(enabled, preset)
        _state.update { it.copy(dspAttached = dsp.isDspAttached) }
    }

    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val dur = exoPlayer.duration.coerceAtLeast(0L)
                _state.update {
                    it.copy(
                        positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                        durationMs = if (dur > 0) dur else it.durationMs
                    )
                }
                delay(500L)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    fun release() {
        stopTicker()
        dsp.release()
        exoPlayer.release()
    }
}
