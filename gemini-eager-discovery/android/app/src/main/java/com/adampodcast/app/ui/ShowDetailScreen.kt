package com.adampodcast.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow

@Composable
fun ShowDetailScreen(
    show: PodcastShow,
    episodes: List<PodcastEpisode>,
    isSubscribed: Boolean,
    voteByEpisode: Map<Long, String>,
    isBusy: Boolean,
    onBack: () -> Unit,
    onToggleSubscribe: () -> Unit,
    onRefreshRss: () -> Unit,
    onPlayEpisode: (PodcastEpisode, PodcastShow) -> Unit,
    onVote: (String, PodcastEpisode, PodcastShow) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text(
                    text = show.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            // Large square artwork with BIG centered Funding / Donate button
            ArtworkWithFundingOverlay(
                imageUrl = show.imageUrl,
                contentDescription = show.title,
                funding = show.funding,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (show.author.isNotBlank()) {
                    Text(text = show.author, style = MaterialTheme.typography.titleMedium, color = AccentAmber)
                }
                if (show.categories.isNotEmpty()) {
                    Text(
                        text = show.categories.joinToString(" | "),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                }
                if (show.description.isNotBlank()) {
                    Text(
                        text = show.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onToggleSubscribe,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (isSubscribed) Icons.Filled.Check else Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isSubscribed) "Subscribed" else "Subscribe")
                    }
                    OutlinedButton(
                        onClick = onRefreshRss,
                        enabled = !isBusy && show.feedUrl.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Refresh RSS")
                    }
                }
            }
        }

        item {
            Text(
                text = "Episodes (${episodes.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        items(episodes, key = { it.episodeId }) { ep ->
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = ep.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (ep.description.isNotBlank()) {
                        Text(
                            text = ep.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { onPlayEpisode(ep, show) },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Play")
                        }
                        ThumbsFeedbackRow(
                            currentVote = voteByEpisode[ep.episodeId],
                            onThumbsUp = { onVote("up", ep, show) },
                            onThumbsDown = { onVote("down", ep, show) }
                        )
                    }
                }
            }
        }
    }
}
