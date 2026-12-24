package com.adampodcast.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adampodcast.app.model.AudioEnhancementPreset
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import com.adampodcast.app.player.PlaybackUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    playback: PlaybackUiState,
    isSubscribed: Boolean,
    currentVote: String?,
    onTogglePlay: () -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleSubscribe: (Long) -> Unit,
    onVote: (String, PodcastEpisode, PodcastShow) -> Unit,
    onAudioEnhancementChange: (Boolean, AudioEnhancementPreset) -> Unit
) {
    val ep = playback.currentEpisode
    val show = playback.currentShow
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (ep == null || show == null) {
            Spacer(modifier = Modifier.height(60.dp))
            Text(
                text = "Pick an episode from Discover to start listening.",
                style = MaterialTheme.typography.titleMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center
            )
            return
        }

        val art = ep.imageUrl.ifBlank { show.imageUrl }
        val funding = ep.funding ?: show.funding

        // BIG Funding / Donate button RIGHT IN THE MIDDLE of the artwork when podcast:funding exists
        ArtworkWithFundingOverlay(
            imageUrl = art,
            contentDescription = show.title,
            funding = funding,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
        )

        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = show.title,
                style = MaterialTheme.typography.labelLarge,
                color = AccentAmber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = ep.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = { onToggleSubscribe(show.feedId) }) {
                Icon(
                    imageVector = if (isSubscribed) Icons.Filled.Check else Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isSubscribed) "Subscribed" else "Subscribe")
            }
            ThumbsFeedbackRow(
                currentVote = currentVote,
                onThumbsUp = { onVote("up", ep, show) },
                onThumbsDown = { onVote("down", ep, show) }
            )
        }

        val maxMs = playback.durationMs.coerceAtLeast(1L)
        val posMs = playback.positionMs.coerceIn(0L, maxMs)
        Column(modifier = Modifier.fillMaxWidth()) {
            Slider(
                value = posMs.toFloat(),
                onValueChange = { onSeekTo(it.toLong()) },
                valueRange = 0f..maxMs.toFloat(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTimeMs(posMs), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text(formatTimeMs(playback.durationMs), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
        }

        // Skip Back (-15s) | Play/Pause | Skip Forward (+30s)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onSkipBack,
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Filled.Replay10, contentDescription = "Skip back 15 seconds")
                Spacer(modifier = Modifier.width(4.dp))
                Text("-15s", fontWeight = FontWeight.Bold)
            }

            FilledIconButton(
                onClick = onTogglePlay,
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = AccentAmber,
                    contentColor = Color(0xFF111111)
                ),
                modifier = Modifier.size(72.dp)
            ) {
                if (playback.isBuffering && !playback.isPlaying) {
                    CircularProgressIndicator(
                        color = Color(0xFF111111),
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(30.dp)
                    )
                } else {
                    Icon(
                        imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (playback.isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(40.dp)
                    )
                }
            }

            OutlinedButton(
                onClick = onSkipForward,
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("+30s", fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.width(4.dp))
                Icon(Icons.Filled.Forward30, contentDescription = "Skip forward 30 seconds")
            }
        }

        if (playback.errorMessage != null) {
            Text(
                text = "Playback error: ${playback.errorMessage}",
                style = MaterialTheme.typography.bodySmall,
                color = NegativeRed,
                textAlign = TextAlign.Center
            )
        }

        // Audio Enhancement DSP Card
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = if (playback.enhancementEnabled) AccentAmber else TextSecondary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Audio Enhancement",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (playback.enhancementEnabled) {
                                    "Active: ${playback.enhancementPreset.label}"
                                } else {
                                    "Off (toggle if show sounds bad)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                    Switch(
                        checked = playback.enhancementEnabled,
                        onCheckedChange = { enabled ->
                            val nextPreset = if (enabled && playback.enhancementPreset == AudioEnhancementPreset.OFF) {
                                AudioEnhancementPreset.VOICE_BOOST
                            } else {
                                playback.enhancementPreset
                            }
                            onAudioEnhancementChange(enabled, nextPreset)
                        }
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioEnhancementPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = playback.enhancementPreset == preset,
                            onClick = {
                                val enable = preset != AudioEnhancementPreset.OFF
                                onAudioEnhancementChange(enable, preset)
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }

                val dspText = if (playback.dspAttached) {
                    "DSP attached (LoudnessEnhancer + Equalizer)."
                } else {
                    "DSP ready; attaches to audio session when playback starts."
                }
                Text(
                    text = "${playback.enhancementPreset.description}\n$dspText",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }
    }
}
