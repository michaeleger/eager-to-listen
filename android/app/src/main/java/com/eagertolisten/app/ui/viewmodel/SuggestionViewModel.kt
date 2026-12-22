package com.eagertolisten.app.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eagertolisten.app.data.model.Episode
import com.eagertolisten.app.data.repository.PodcastRepository
import com.eagertolisten.app.data.suggest.Pick
import com.eagertolisten.app.data.suggest.SuggestionRepository
import com.eagertolisten.app.data.suggest.SuggestionState
import com.eagertolisten.app.domain.suggest.Signal
import com.eagertolisten.app.domain.suggest.Topic
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** "Picked for you" on the Discover tab. */
class SuggestionViewModel(application: Application) : AndroidViewModel(application) {
    private val suggestions = SuggestionRepository.getInstance(application)
    private val podcasts = PodcastRepository(application)

    val state: StateFlow<SuggestionState?> = suggestions.state
    val isLooking: StateFlow<Boolean> = suggestions.isLooking
    val problem: StateFlow<String?> = suggestions.problem

    /** Loads what was saved, and picks something if topics are chosen but nothing is waiting. */
    fun open() {
        viewModelScope.launch {
            val s = suggestions.load()
            if (s.isSetUp && s.current == null) next()
        }
    }

    fun next() {
        if (isLooking.value) return
        viewModelScope.launch { suggestions.nextPick() }
    }

    fun rate(pick: Pick, signal: Signal) {
        viewModelScope.launch {
            suggestions.record(pick.id, signal)
            // Nothing left to do with an episode you've already heard
            if (signal == Signal.HEARD) next()
        }
    }

    fun setTopics(topics: List<Topic>) {
        viewModelScope.launch {
            suggestions.setTopics(topics)
            if (suggestions.load().current == null) next()
        }
    }

    fun forget() {
        viewModelScope.launch { suggestions.forget() }
    }

    fun play(pick: Pick, start: (Episode) -> Unit) = withEpisode(pick, start)

    fun playNext(pick: Pick, onQueued: () -> Unit) = withEpisode(pick) { episode ->
        podcasts.enqueueEpisodeTop(episode.id, episode.podcastId)
        onQueued()
    }

    suspend fun topicsFromFollowedShows(): List<Topic> = suggestions.topicsFromFollowedShows()

    suspend fun learnedSoFar(): Pair<List<Topic>, List<Topic>> = suggestions.learnedSoFar()

    private fun withEpisode(pick: Pick, use: suspend (Episode) -> Unit) {
        val candidate = pick.candidate ?: return
        viewModelScope.launch {
            podcasts.saveSuggestedEpisode(candidate.show, candidate.episode)
            use(candidate.episode)
        }
    }
}
