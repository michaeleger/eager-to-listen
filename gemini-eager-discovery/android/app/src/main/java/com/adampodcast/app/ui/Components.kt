package com.adampodcast.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.adampodcast.app.model.FundingInfo
import com.adampodcast.app.player.PlaybackUiState

fun openExternalUrl(context: Context, url: String) {
    val trimmed = url.trim()
    if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/**
 * Renders square podcast/episode artwork.
 * When a show has a podcast:funding tag, places a BIG prominent button
 * RIGHT IN THE MIDDLE of the artwork showing the funding tag's text
 * (or "Donate" when the tag text is empty).
 */
@Composable
fun ArtworkWithFundingOverlay(
    imageUrl: String,
    contentDescription: String,
    funding: FundingInfo?,
    modifier: Modifier = Modifier,
    compactButton: Boolean = false
) {
    val context = LocalContext.current
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(16.dp))
            .background(SurfaceAlt),
        contentAlignment = Alignment.Center
    ) {
        if (imageUrl.isNotBlank()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Filled.Podcasts,
                contentDescription = contentDescription,
                tint = TextSecondary,
                modifier = Modifier.size(64.dp)
            )
        }

        if (funding != null && funding.url.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.22f))
            )
            ElevatedButton(
                onClick = { openExternalUrl(context, funding.url) },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.elevatedButtonColors(
                    containerColor = AccentAmber,
                    contentColor = Color(0xFF111111)
                ),
                elevation = ButtonDefaults.elevatedButtonElevation(
                    defaultElevation = 10.dp,
                    pressedElevation = 4.dp
                ),
                contentPadding = if (compactButton) {
                    PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                } else {
                    PaddingValues(horizontal = 24.dp, vertical = 16.dp)
                },
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 16.dp)
                    .heightIn(min = if (compactButton) 42.dp else 58.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.VolunteerActivism,
                    contentDescription = "Support",
                    modifier = Modifier.size(if (compactButton) 18.dp else 24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = funding.displayLabel(),
                    style = if (compactButton) {
                        MaterialTheme.typography.labelLarge
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun ThumbsFeedbackRow(
    currentVote: String?,
    onThumbsUp: () -> Unit,
    onThumbsDown: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        IconButton(onClick = onThumbsUp) {
            Icon(
                imageVector = if (currentVote == "up") Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                contentDescription = "Thumbs up",
                tint = if (currentVote == "up") PositiveGreen else TextSecondary
            )
        }
        IconButton(onClick = onThumbsDown) {
            Icon(
                imageVector = if (currentVote == "down") Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
                contentDescription = "Thumbs down",
                tint = if (currentVote == "down") NegativeRed else TextSecondary
            )
        }
    }
}

@Composable
fun MiniPlayerBar(
    playback: PlaybackUiState,
    onOpenPlayer: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit
) {
    val ep = playback.currentEpisode ?: return
    val show = playback.currentShow
    Surface(
        color = Color(0xFF141A20),
        tonalElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenPlayer() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val art = ep.imageUrl.ifBlank { show?.imageUrl.orEmpty() }
            if (art.isNotBlank()) {
                AsyncImage(
                    model = art,
                    contentDescription = ep.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SurfaceAlt),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Podcasts, contentDescription = null, tint = TextSecondary)
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ep.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = TextPrimary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = show?.title ?: ep.showTitle,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = TextSecondary,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (playback.enhancementEnabled) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = "Audio enhancement active",
                            tint = AccentAmber,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
            IconButton(onClick = onSkipBack) {
                Icon(Icons.Filled.Replay10, contentDescription = "Skip back 15s", tint = TextPrimary)
            }
            IconButton(onClick = onTogglePlay) {
                Icon(
                    imageVector = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playback.isPlaying) "Pause" else "Play",
                    tint = AccentAmber,
                    modifier = Modifier.size(30.dp)
                )
            }
            IconButton(onClick = onSkipForward) {
                Icon(Icons.Filled.Forward30, contentDescription = "Skip forward 30s", tint = TextPrimary)
            }
        }
    }
}

fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) {
        String.format("%d:%02d:%02d", h, m, s)
    } else {
        String.format("%02d:%02d", m, s)
    }
}
