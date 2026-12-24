package com.adampodcast.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PreferencesScreen(
    state: AppUiState,
    onAddTopic: (String) -> Unit,
    onRemoveTopic: (String) -> Unit,
    onToggleFunding: (Boolean) -> Unit,
    onToggleV4v: (Boolean) -> Unit,
    onToggleHideDownvoted: (Boolean) -> Unit,
    onResetFeedback: () -> Unit,
    onExportRss: () -> Unit
) {
    var topicDraft by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    val prefs = state.preferences
    val weights = state.feedback.learnedWeights

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Preferences & Learning",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Pure-CPU ranking engine (no AI at runtime). Feedback adjusts future rankings and exported RSS.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Topics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = topicDraft,
                        onValueChange = { topicDraft = it },
                        placeholder = { Text("Add topic (e.g. privacy)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        onAddTopic(topicDraft)
                        topicDraft = ""
                    }) {
                        Icon(Icons.Filled.Add, contentDescription = "Add topic")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    prefs.topics.forEach { topic ->
                        InputChip(
                            selected = true,
                            onClick = { onRemoveTopic(topic) },
                            label = { Text(topic) },
                            trailingIcon = {
                                Icon(Icons.Filled.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Ranking Signals", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                ToggleRow("Boost shows with funding tag", prefs.preferFunding, onToggleFunding)
                ToggleRow("Boost Value4Value shows", prefs.preferV4v, onToggleV4v)
                ToggleRow("Hide downvoted episodes", prefs.hideDownvotedEpisodes, onToggleHideDownvoted)
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Learned Feedback (${state.feedback.votes.size} votes)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (state.feedback.votes.isEmpty()) {
                    Text(
                        text = "No votes yet. Tap thumbs-up or thumbs-down on any episode to teach the engine.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                } else {
                    val topShows = weights.shows.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(5)
                    val showTitles = state.catalog.shows.associateBy({ it.feedId.toString() }, { it.title })
                    topShows.forEach { (fid, w) ->
                        val label = showTitles[fid] ?: "Feed $fid"
                        Text(
                            text = "$label: ${String.format(Locale.US, "%+.1f", w)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (w >= 0) PositiveGreen else NegativeRed
                        )
                    }
                    val topCats = weights.categories.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(5)
                    if (topCats.isNotEmpty()) {
                        Text(
                            text = "Categories: " + topCats.joinToString(", ") {
                                "${it.key} (${String.format(Locale.US, "%+.1f", it.value)})"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onExportRss, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.RssFeed, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export RSS")
                    }
                    OutlinedButton(onClick = onResetFeedback, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Reset Votes")
                    }
                }
                if (state.lastExportedRssPath != null) {
                    Text(
                        text = "Last exported: ${state.lastExportedRssPath}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AccentAmber
                    )
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
