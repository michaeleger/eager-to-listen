package com.adampodcast.app.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adampodcast.app.model.PodcastShow

@Composable
fun SubscriptionsScreen(
    state: AppUiState,
    onOpenShow: (Long) -> Unit,
    onUnsubscribe: (Long) -> Unit,
    onAddRssUrl: (String) -> Unit,
    onRefreshShow: (PodcastShow) -> Unit,
    onExportRss: () -> Unit
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var urlDraft by remember { mutableStateOf("") }

    val subscribedShows = state.catalog.shows.filter { it.feedId in state.subscriptions }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Subscriptions (${subscribedShows.size})",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { showAddDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add RSS Feed")
                    }
                    OutlinedButton(
                        onClick = onExportRss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.RssFeed, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export RSS")
                    }
                }
                if (state.lastExportedRssPath != null) {
                    Text(
                        text = "Saved RSS: ${state.lastExportedRssPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AccentAmber
                    )
                }
            }
        }

        if (subscribedShows.isEmpty()) {
            item {
                Text(
                    text = "No subscriptions yet. Subscribe from Discover or add an RSS URL.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
        }

        items(subscribedShows, key = { it.feedId }) { show ->
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenShow(show.feedId) }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ArtworkWithFundingOverlay(
                        imageUrl = show.imageUrl,
                        contentDescription = show.title,
                        funding = show.funding,
                        compactButton = true,
                        modifier = Modifier.size(96.dp)
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = show.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (show.author.isNotBlank()) {
                            Text(
                                text = show.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (show.funding != null) {
                            Text(
                                text = "Funding: ${show.funding.displayLabel()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = AccentAmber
                            )
                        }
                    }
                    Column {
                        IconButton(onClick = { onRefreshShow(show) }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh RSS", tint = TextPrimary)
                        }
                        IconButton(onClick = { onUnsubscribe(show.feedId) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Unsubscribe", tint = NegativeRed)
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Subscribe by RSS URL") },
            text = {
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    label = { Text("RSS Feed URL") },
                    placeholder = { Text("https://feeds.podcastindex.org/pc20.xml") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onAddRssUrl(urlDraft)
                    urlDraft = ""
                    showAddDialog = false
                }) {
                    Text("Subscribe")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
