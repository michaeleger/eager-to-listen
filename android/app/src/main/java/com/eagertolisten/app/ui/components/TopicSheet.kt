package com.eagertolisten.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.eagertolisten.app.domain.suggest.Topic
import com.eagertolisten.app.ui.theme.BurntOrange
import com.eagertolisten.app.ui.theme.ForestGreenDarkest
import com.eagertolisten.app.ui.theme.ForestGreenElevated
import com.eagertolisten.app.ui.theme.ForestGreenSurface
import com.eagertolisten.app.ui.theme.TextMuted
import com.eagertolisten.app.ui.theme.TextPrimary
import com.eagertolisten.app.ui.theme.TextSecondary
import com.eagertolisten.app.ui.viewmodel.SuggestionViewModel

/** Choosing what suggestions are about; also where to see what was learned, or forget it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopicSheet(viewModel: SuggestionViewModel, chosen: List<Topic>, onClose: () -> Unit) {
    val isFirstTime = remember { chosen.isEmpty() }
    var note by remember { mutableStateOf<String?>(null) }
    val selected = remember { mutableStateListOf<Topic>().apply { addAll(chosen) } }

    LaunchedEffect(Unit) {
        if (isFirstTime) {
            val fitting = viewModel.topicsFromFollowedShows()
            // Unless they already started tapping
            if (fitting.isNotEmpty() && selected.isEmpty()) {
                selected.addAll(fitting)
                note = "Ticked to match the shows you follow. Change anything you like."
            }
        } else {
            note = learnedNote(viewModel.learnedSoFar())
        }
    }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ForestGreenDarkest
    ) {
        TopicSheetContent(
            selected = selected,
            note = note,
            isFirstTime = isFirstTime,
            onToggle = { if (it in selected) selected.remove(it) else selected.add(it) },
            onDone = {
                viewModel.setTopics(selected.toList())
                onClose()
            },
            onForget = {
                viewModel.forget()
                onClose()
            }
        )
    }
}

internal fun learnedNote(learned: Pair<List<Topic>, List<Topic>>): String? {
    val (more, less) = learned
    val parts = listOfNotNull(
        more.takeIf { it.isNotEmpty() }?.let { "more " + it.joinToString(", ") { t -> t.inSentence } },
        less.takeIf { it.isNotEmpty() }?.let { "less " + it.joinToString(", ") { t -> t.inSentence } }
    )
    return if (parts.isEmpty()) null else "Learned from your ratings so far: ${parts.joinToString("; ")}."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TopicSheetContent(
    selected: List<Topic>,
    note: String?,
    isFirstTime: Boolean,
    onToggle: (Topic) -> Unit,
    onDone: () -> Unit,
    onForget: () -> Unit
) {
    var typed by remember { mutableStateOf("") }
    var confirmingForget by remember { mutableStateOf(false) }
    val addTyped = {
        Topic.custom(typed)?.let { new ->
            // "history" typed by hand is the History that's already here
            val topic = Topic.BUILT_IN.firstOrNull { it.label.equals(new.label, ignoreCase = true) } ?: new
            if (selected.none { it.id == topic.id }) onToggle(topic)
        }
        typed = ""
    }

    Column(modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("What are you into?", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = TextPrimary)
            Text(note ?: "Pick a few. Your ratings do the rest.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (Topic.BUILT_IN + selected.filter { it.isCustom }).forEach { topic ->
                    val isOn = selected.any { it.id == topic.id }
                    FilterChip(
                        selected = isOn,
                        onClick = { onToggle(topic) },
                        label = { Text(topic.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = ForestGreenElevated, labelColor = TextPrimary,
                            selectedContainerColor = BurntOrange, selectedLabelColor = TextPrimary
                        )
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(Topic.MAX_CUSTOM_LENGTH) },
                    placeholder = { Text("Or type your own", color = TextMuted) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { addTyped() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = ForestGreenElevated, unfocusedContainerColor = ForestGreenElevated,
                        focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary,
                        focusedIndicatorColor = BurntOrange, unfocusedIndicatorColor = ForestGreenSurface
                    )
                )
                TextButton(onClick = addTyped, enabled = typed.isNotBlank()) { Text("Add", color = if (typed.isNotBlank()) BurntOrange else TextMuted) }
            }
            if (!isFirstTime) {
                TextButton(onClick = { confirmingForget = true }) { Text("Forget my topics and ratings", color = TextSecondary) }
            }
        }
        // Always in view, however long the list of topics
        Button(
            onClick = onDone,
            enabled = selected.isNotEmpty(),
            colors = ButtonDefaults.buttonColors(containerColor = BurntOrange),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
        ) { Text(if (isFirstTime) "Get my first suggestion" else "Save") }
    }

    if (confirmingForget) {
        AlertDialog(
            onDismissRequest = { confirmingForget = false },
            title = { Text("Forget everything?") },
            text = { Text("This deletes your topics, your ratings and what was learned from them. Shows you follow stay.") },
            confirmButton = { TextButton(onClick = { confirmingForget = false; onForget() }) { Text("Forget", color = BurntOrange) } },
            dismissButton = { TextButton(onClick = { confirmingForget = false }) { Text("Keep", color = TextSecondary) } }
        )
    }
}
