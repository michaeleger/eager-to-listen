package com.eagertolisten.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.model.FeedUrl
import com.eagertolisten.app.data.suggest.Pick
import com.eagertolisten.app.data.suggest.SuggestionState
import com.eagertolisten.app.domain.suggest.Signal
import com.eagertolisten.app.domain.suggest.TasteEngine
import com.eagertolisten.app.ui.theme.BurntOrange
import com.eagertolisten.app.ui.theme.BurntOrangeLight
import com.eagertolisten.app.ui.theme.ForestGreenElevated
import com.eagertolisten.app.ui.theme.TextPrimary
import com.eagertolisten.app.ui.theme.TextSecondary
import com.eagertolisten.app.ui.viewmodel.FeedViewModel
import com.eagertolisten.app.ui.viewmodel.SuggestionViewModel
import java.text.DateFormat
import java.util.Date

/** "Picked for you" at the top of Discover: one suggested episode at a time, learning from 👍 and 👎. */
@Composable
fun SuggestionCard(viewModel: SuggestionViewModel, feedViewModel: FeedViewModel, onPlayEpisode: (Episode) -> Unit) {
    val state by viewModel.state.collectAsState()
    val isLooking by viewModel.isLooking.collectAsState()
    val problem by viewModel.problem.collectAsState()
    val followed by feedViewModel.subscribedPodcasts.collectAsState()
    var choosingTopics by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.open() }

    val loaded = state ?: return
    val pick = loaded.current
    SuggestionCardContent(
        state = loaded,
        isLooking = isLooking,
        problem = problem,
        isFollowed = pick?.candidate?.let { c -> followed.any { FeedUrl.sameFeed(it.feedUrl, c.show.feedUrl) } } == true,
        onChooseTopics = { choosingTopics = true },
        onPlay = { viewModel.play(it, onPlayEpisode) },
        onPlayNext = { viewModel.playNext(it) { feedViewModel.showMessage("Added: it plays next") } },
        onRate = viewModel::rate,
        onFollow = { p -> p.candidate?.let { c -> feedViewModel.subscribe(c.show.feedUrl) { viewModel.rate(p, Signal.FOLLOW) } } },
        onNext = viewModel::next
    )
    if (choosingTopics) TopicSheet(viewModel, loaded.topics, onClose = { choosingTopics = false })
}

@Composable
internal fun SuggestionCardContent(
    state: SuggestionState,
    isLooking: Boolean,
    problem: String?,
    isFollowed: Boolean,
    onChooseTopics: () -> Unit,
    onPlay: (Pick) -> Unit,
    onPlayNext: (Pick) -> Unit,
    onRate: (Pick, Signal) -> Unit,
    onFollow: (Pick) -> Unit,
    onNext: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = ForestGreenElevated), shape = RoundedCornerShape(12.dp)) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = BurntOrange, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Picked for you",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = BurntOrange,
                    modifier = Modifier.weight(1f)
                )
                if (state.isSetUp) {
                    IconButton(onClick = onChooseTopics) {
                        Icon(Icons.Default.Tune, contentDescription = "Change topics", tint = TextSecondary)
                    }
                }
            }
            val pick = state.current
            when {
                !state.isSetUp -> {
                    Text(
                        "One episode at a time, from shows you don't follow yet. Your 👍 and 👎 teach it what you like, and your ratings never leave this phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary
                    )
                    Button(onClick = onChooseTopics, colors = ButtonDefaults.buttonColors(containerColor = BurntOrange), modifier = Modifier.fillMaxWidth()) {
                        Text("Choose topics to start")
                    }
                }
                isLooking -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                    CircularProgressIndicator(color = BurntOrange, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Reading a few shows to find a good one…", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                }
                problem != null || pick == null -> {
                    Text(problem ?: "Ready when you are.", color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onNext) { Text("Find an episode", color = TextPrimary) }
                }
                else -> CurrentPick(state, pick, isFollowed, onPlay, onPlayNext, onRate, onFollow, onNext)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurrentPick(
    state: SuggestionState,
    pick: Pick,
    isFollowed: Boolean,
    onPlay: (Pick) -> Unit,
    onPlayNext: (Pick) -> Unit,
    onRate: (Pick, Signal) -> Unit,
    onFollow: (Pick) -> Unit,
    onNext: () -> Unit
) {
    val candidate = pick.candidate ?: return
    val episode = candidate.episode
    val verdict = state.verdictOn(pick)
    val finished = state.has(pick, Signal.FINISHED)
    val notes = remember(pick.id) { TasteEngine.plainText(episode.description) }

    Row {
        val artwork = episode.artworkUrl?.ifBlank { null } ?: candidate.show.artworkUrl
        if (artwork.isNotBlank()) {
            AsyncImage(
                model = artwork,
                contentDescription = null,
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                episode.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = TextPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis
            )
            Text(candidate.show.title, style = MaterialTheme.typography.bodySmall, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(lengthAndDate(episode), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
    }
    Text(pick.why, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = BurntOrangeLight)
    if (notes.isNotEmpty()) {
        Text(notes, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = { onPlay(pick) }, colors = ButtonDefaults.buttonColors(containerColor = BurntOrange), modifier = Modifier.weight(1f)) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Play")
        }
        OutlinedButton(onClick = { onPlayNext(pick) }, modifier = Modifier.weight(1f)) { Text("Play next", color = TextPrimary) }
    }
    if (finished && verdict == null) {
        Text("You finished this one. More like it?", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
    }
    RatingChips(verdict.asRating(), pick.id) { onRate(pick, it.asSignal()) }
    // Wraps rather than squeezes, for narrow phones and large text
    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (isFollowed) {
            TextButton(onClick = {}, enabled = false) { Text("Following", color = TextSecondary) }
        } else {
            TextButton(onClick = { onFollow(pick) }) { Text("Follow show", color = TextPrimary) }
        }
        if (verdict == null && !finished) {
            TextButton(onClick = { onRate(pick, Signal.HEARD) }) { Text("Already heard", color = TextPrimary) }
            TextButton(onClick = onNext) { Text("Skip", color = TextPrimary) }
        } else {
            Button(onClick = onNext, colors = ButtonDefaults.buttonColors(containerColor = BurntOrange)) { Text("Next suggestion") }
        }
    }
}

private fun lengthAndDate(episode: Episode): String {
    val minutes = (episode.durationSeconds + 30) / 60
    val length = when {
        minutes <= 0 -> null
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} hr ${minutes % 60} min"
    }
    return listOfNotNull(length, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(episode.publishedAt))).joinToString(" · ")
}
