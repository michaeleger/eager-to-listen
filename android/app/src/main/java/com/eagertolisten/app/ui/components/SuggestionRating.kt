package com.eagertolisten.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.eagertolisten.app.data.rating.Rating
import com.eagertolisten.app.data.rating.RatingLink
import com.eagertolisten.app.data.rating.RatingSender
import com.eagertolisten.app.ui.theme.BurntOrange
import com.eagertolisten.app.ui.theme.TextPrimary
import com.eagertolisten.app.ui.theme.TextSecondary

/** 👍 / 👎 for an episode from a suggestion feed. After a 👎, one optional tap says what was off. */
@Composable
fun SuggestionRating(link: RatingLink, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var rating by remember(link) { mutableStateOf(RatingSender.savedRating(context, link)) }
    // The reasons take the place of the first row, so a small phone has room for them
    var changing by remember(link) { mutableStateOf(false) }
    val choose: (Rating) -> Unit = {
        rating = it
        changing = false
        RatingSender.rate(context, link, it)
    }

    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (rating?.isDislike == true && !changing) {
            Text("What was off?", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RatingChip("👎", true, Modifier.semantics { contentDescription = "Not for me. Tap to change" }) { changing = true }
                RatingChip("Topic", rating == Rating.WRONG_TOPIC) { choose(Rating.WRONG_TOPIC) }
                RatingChip("Show", rating == Rating.WRONG_SHOW) { choose(Rating.WRONG_SHOW) }
                RatingChip("Length", rating == Rating.WRONG_LENGTH) { choose(Rating.WRONG_LENGTH) }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
