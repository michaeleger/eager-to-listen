package com.eagertolisten.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.rating.Rating
import com.eagertolisten.app.data.rating.RatingLink
import com.eagertolisten.app.data.rating.RatingSender
import com.eagertolisten.app.data.suggest.SuggestionRepository
import com.eagertolisten.app.domain.suggest.Signal
import com.eagertolisten.app.ui.theme.BurntOrange
import com.eagertolisten.app.ui.theme.TextPrimary
import com.eagertolisten.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/**
 * 👍 / 👎 for an episode that was suggested, by this app or by a suggestion feed the listener follows.
 * Shows nothing for any other episode.
 */
@Composable
fun SuggestionRating(episode: Episode, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val link = remember(episode.description) { RatingLink.find(episode.description) }
    if (link != null) {
        var rating by remember(link) { mutableStateOf(RatingSender.savedRating(context, link)) }
        RatingChips(rating, link, modifier) {
            rating = it
            RatingSender.rate(context, link, it)
        }
        return
    }
    val suggestions = remember { SuggestionRepository.getInstance(context) }
    val state by suggestions.state.collectAsState()
    LaunchedEffect(Unit) { suggestions.load() }
    val pick = remember(state?.picks, episode.id) { state?.picks?.firstOrNull { it.episodeId == episode.id } } ?: return
    val scope = rememberCoroutineScope()
    RatingChips(state?.verdictOn(pick).asRating(), pick.id, modifier) {
        scope.launch { suggestions.record(pick.id, it.asSignal()) }
    }
}

fun Rating.asSignal(): Signal = when (this) {
    Rating.LIKE -> Signal.LIKE
    Rating.DISLIKE -> Signal.DISLIKE
    Rating.WRONG_TOPIC -> Signal.WRONG_TOPIC
    Rating.WRONG_SHOW -> Signal.WRONG_SHOW
    Rating.WRONG_LENGTH -> Signal.WRONG_LENGTH
}

fun Signal?.asRating(): Rating? = Rating.fromCode(this?.code)

/** The chips themselves. After a 👎, one optional tap says what was off. [key] is what is being rated. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RatingChips(rating: Rating?, key: Any, modifier: Modifier = Modifier, onRate: (Rating) -> Unit) {
    // The reasons take the place of the first row, so a small phone has room for them
    var changing by remember(key) { mutableStateOf(false) }
    val choose: (Rating) -> Unit = {
        changing = false
        onRate(it)
    }

    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (rating?.isDislike == true && !changing) {
            Text("What was off?", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                RatingChip("👎", true, Modifier.semantics { contentDescription = "Not for me. Tap to change" }) { changing = true }
                RatingChip("Topic", rating == Rating.WRONG_TOPIC) { choose(Rating.WRONG_TOPIC) }
                RatingChip("Show", rating == Rating.WRONG_SHOW) { choose(Rating.WRONG_SHOW) }
                RatingChip("Length", rating == Rating.WRONG_LENGTH) { choose(Rating.WRONG_LENGTH) }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                RatingChip("👍 More like this", rating == Rating.LIKE) { choose(Rating.LIKE) }
                RatingChip("👎 Not for me", rating?.isDislike == true) {
                    if (rating?.isDislike == true) changing = false else choose(Rating.DISLIKE)
                }
            }
        }
    }
}

@Composable
private fun RatingChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FilterChip(
        modifier = modifier,
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            labelColor = TextPrimary,
            selectedContainerColor = BurntOrange,
            selectedLabelColor = TextPrimary
        )
    )
}
