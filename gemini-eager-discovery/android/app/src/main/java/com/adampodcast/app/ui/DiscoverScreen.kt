package com.adampodcast.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adampodcast.app.model.PodcastEpisode
import com.adampodcast.app.model.PodcastShow
import com.adampodcast.app.model.RankedEpisode
import java.util.Locale

@Composable
fun DiscoverScreen(
    state: AppUiState,
    onSearchQueryChange: (String) -> Unit,
    onSearchMcp: (String) -> Unit,
    onRefreshMcp: () -> Unit,
    onExportRss: () -> Unit,
    onOpenShow: (Long) -> Unit,
    onToggleSubscribe: (Long) -> Unit,
    onPlayEpisode: (PodcastEpisode, PodcastShow) -> Unit,
    onVote: (String, PodcastEpisode, PodcastShow) -> Unit
) {
    val q = state.searchQuery.trim().lowercase(Locale.US)
    val filteredShows = if (q.isEmpty()) {
        state.catalog.shows
    } else {
        state.catalog.shows.filter {
            it.title.lowercase(Locale.US).contains(q) ||
                it.description.lowercase(Locale.US).contains(q) ||
                it.categories.any { c -> c.lowercase(Locale.US).contains(q) }
        }
    }
    val filteredRanked = if (q.isEmpty()) {
        state.rankedEpisodes
    } else {
        state.rankedEpisodes.filter {
            it.episode.title.lowercase(Locale.US).contains(q) ||
                it.show.title.lowercase(Locale.US).contains(q) ||
                it.episode.description.lowercase(Locale.US).contains(q)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Discover Podcasts",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = state.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Search local or Podcast Robot MCP...") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { onSearchMcp(state.searchQuery) }) {
                            Icon(Icons.Filled.Search, contentDescription = "Search MCP")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onRefreshMcp,
                        enabled = !state.isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (state.isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("MCP Refresh", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onExportRss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.RssFeed, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export RSS", maxLines = 1)
                    }
                }
            }
        }

        item {
            Text(
                text = "Shows (${filteredShows.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(filteredShows, key = { it.feedId }) { show ->
                    val isSub = show.feedId in state.subscriptions
                    ShowCarouselCard(
                        show = show,
                        isSubscribed = isSub,
                        onOpenShow = { onOpenShow(show.feedId) },
                        onToggleSubscribe = { onToggleSubscribe(show.feedId) }
                    )
                }
            }
        }

        item {
            Text(
                text = "Recommended Episodes (${filteredRanked.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        items(filteredRanked, key = { it.episode.episodeId }) { ranked ->
            RankedEpisodeCard(
                ranked = ranked,
                isSubscribed = ranked.show.feedId in state.subscriptions,
                onOpenShow = { onOpenShow(ranked.show.feedId) },
                onPlay = { onPlayEpisode(ranked.episode, ranked.show) },
                onToggleSubscribe = { onToggleSubscribe(ranked.show.feedId) },
                onThumbsUp = { onVote("up", ranked.episode, ranked.show) },
                onThumbsDown = { onVote("down", ranked.episode, ranked.show) }
            )
        }
    }
}

@Composable
private fun ShowCarouselCard(
    show: PodcastShow,
    isSubscribed: Boolean,
    onOpenShow: () -> Unit,
    onToggleSubscribe: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .width(172.dp)
            .clickable { onOpenShow() }
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ArtworkWithFundingOverlay(
                imageUrl = show.imageUrl,
                contentDescription = show.title,
                funding = show.funding,
                compactButton = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = show.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            FilledTonalButton(
                onClick = onToggleSubscribe,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = if (isSubscribed) Icons.Filled.Check else Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isSubscribed) "Subscribed" else "Subscribe", maxLines = 1)
            }
        }
    }
}

@Composable
private fun RankedEpisodeCard(
    ranked: RankedEpisode,
    isSubscribed: Boolean,
    onOpenShow: () -> Unit,
    onPlay: () -> Unit,
    onToggleSubscribe: () -> Unit,
    onThumbsUp: () -> Unit,
    onThumbsDown: () -> Unit
) {
    val ep = ranked.episode
    val show = ranked.show
    val art = ep.imageUrl.ifBlank { show.imageUrl }
    val funding = ep.funding ?: show.funding

    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                ArtworkWithFundingOverlay(
                    imageUrl = art,
                    contentDescription = ep.title,
                    funding = funding,
                    compactButton = true,
                    modifier = Modifier
                        .size(116.dp)
                        .clickable { onOpenShow() }
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "${show.title} | Score ${String.format(Locale.US, "%.2f", ranked.score)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = AccentAmber,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { onOpenShow() }
                    )
                    Text(
                        text = ep.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (ranked.reasons.isNotEmpty()) {
                        Text(
                            text = ranked.reasons.joinToString(" * "),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPlay,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Play")
                    }
                    OutlinedButton(
                        onClick = onToggleSubscribe,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(if (isSubscribed) "Subscribed" else "Subscribe", maxLines = 1)
                    }
                }
                ThumbsFeedbackRow(
                    currentVote = ranked.directVote,
                    onThumbsUp = onThumbsUp,
                    onThumbsDown = onThumbsDown
                )
            }
        }
    }
}
