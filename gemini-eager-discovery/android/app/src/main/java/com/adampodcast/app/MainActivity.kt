package com.adampodcast.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.adampodcast.app.ui.AdamPodcastTheme
import com.adampodcast.app.ui.AppViewModel
import com.adampodcast.app.ui.DiscoverScreen
import com.adampodcast.app.ui.MiniPlayerBar
import com.adampodcast.app.ui.PlayerScreen
import com.adampodcast.app.ui.PreferencesScreen
import com.adampodcast.app.ui.ShowDetailScreen
import com.adampodcast.app.ui.SubscriptionsScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AdamPodcastTheme {
                AppRoot(vm)
            }
        }
    }
}

@Composable
private fun AppRoot(vm: AppViewModel) {
    val state by vm.uiState.collectAsState()
    val playback by vm.playbackState.collectAsState()
    var activeTab by remember { mutableIntStateOf(0) }

    val selectedShow = state.selectedShowId?.let { sid ->
        state.catalog.shows.firstOrNull { it.feedId == sid }
    }
    val voteByEpisode = state.feedback.votes.mapNotNull { v ->
        v.episodeId?.let { it to v.vote }
    }.toMap()

    Scaffold(
        bottomBar = {
            Column {
                if (activeTab != 2 && playback.currentEpisode != null && selectedShow == null) {
                    MiniPlayerBar(
                        playback = playback,
                        onOpenPlayer = { activeTab = 2 },
                        onTogglePlay = { vm.player.togglePlayPause() },
                        onSkipBack = { vm.player.skipBack(15) },
                        onSkipForward = { vm.player.skipForward(30) }
                    )
                }
                NavigationBar {
                    NavigationBarItem(
                        selected = activeTab == 0 && selectedShow == null,
                        onClick = {
                            vm.selectShow(null)
                            activeTab = 0
                        },
                        icon = { Icon(Icons.Filled.Explore, contentDescription = "Discover") },
                        label = { Text("Discover") }
                    )
                    NavigationBarItem(
                        selected = activeTab == 1 && selectedShow == null,
                        onClick = {
                            vm.selectShow(null)
                            activeTab = 1
                        },
                        icon = { Icon(Icons.Filled.Subscriptions, contentDescription = "Shows") },
                        label = { Text("Shows") }
                    )
                    NavigationBarItem(
                        selected = activeTab == 2 && selectedShow == null,
                        onClick = {
                            vm.selectShow(null)
                            activeTab = 2
                        },
                        icon = { Icon(Icons.Filled.PlayCircle, contentDescription = "Player") },
                        label = { Text("Player") }
                    )
                    NavigationBarItem(
                        selected = activeTab == 3 && selectedShow == null,
                        onClick = {
                            vm.selectShow(null)
                            activeTab = 3
                        },
                        icon = { Icon(Icons.Filled.Tune, contentDescription = "Prefs") },
                        label = { Text("Prefs") }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (selectedShow != null) {
                val showEps = state.catalog.episodes.filter { it.feedId == selectedShow.feedId }
                ShowDetailScreen(
                    show = selectedShow,
                    episodes = showEps,
                    isSubscribed = selectedShow.feedId in state.subscriptions,
                    voteByEpisode = voteByEpisode,
                    isBusy = state.isBusy,
                    onBack = { vm.selectShow(null) },
                    onToggleSubscribe = { vm.toggleSubscribe(selectedShow.feedId) },
                    onRefreshRss = { vm.refreshShowRss(selectedShow) },
                    onPlayEpisode = { ep, sh ->
                        vm.player.playEpisode(ep, sh)
                        vm.selectShow(null)
                        activeTab = 2
                    },
                    onVote = { v, ep, sh -> vm.voteEpisode(v, ep, sh) }
                )
            } else {
                when (activeTab) {
                    0 -> DiscoverScreen(
                        state = state,
                        onSearchQueryChange = { vm.updateSearchQuery(it) },
                        onSearchMcp = { vm.searchViaMcp(it) },
                        onRefreshMcp = { vm.refreshTrendingFromMcp() },
                        onExportRss = { vm.exportRecommendationsRss() },
                        onOpenShow = { vm.selectShow(it) },
                        onToggleSubscribe = { vm.toggleSubscribe(it) },
                        onPlayEpisode = { ep, sh ->
                            vm.player.playEpisode(ep, sh)
                            activeTab = 2
                        },
                        onVote = { v, ep, sh -> vm.voteEpisode(v, ep, sh) }
                    )
                    1 -> SubscriptionsScreen(
                        state = state,
                        onOpenShow = { vm.selectShow(it) },
                        onUnsubscribe = { vm.toggleSubscribe(it) },
                        onAddRssUrl = { vm.subscribeAndFetchRss(it) },
                        onRefreshShow = { vm.refreshShowRss(it) },
                        onExportRss = { vm.exportRecommendationsRss() }
                    )
                    2 -> {
                        val curEp = playback.currentEpisode
                        val curShow = playback.currentShow
                        PlayerScreen(
                            playback = playback,
                            isSubscribed = curShow?.feedId?.let { it in state.subscriptions } ?: false,
                            currentVote = curEp?.episodeId?.let { voteByEpisode[it] },
                            onTogglePlay = { vm.player.togglePlayPause() },
                            onSkipBack = { vm.player.skipBack(15) },
                            onSkipForward = { vm.player.skipForward(30) },
                            onSeekTo = { vm.player.seekTo(it) },
                            onToggleSubscribe = { vm.toggleSubscribe(it) },
                            onVote = { v, ep, sh -> vm.voteEpisode(v, ep, sh) },
                            onAudioEnhancementChange = { enabled, preset ->
                                vm.setAudioEnhancement(enabled, preset)
                            }
                        )
                    }
                    3 -> PreferencesScreen(
                        state = state,
                        onAddTopic = { vm.addTopic(it) },
                        onRemoveTopic = { vm.removeTopic(it) },
                        onToggleFunding = { vm.updatePreferenceToggles(preferFunding = it) },
                        onToggleV4v = { vm.updatePreferenceToggles(preferV4v = it) },
                        onToggleHideDownvoted = { vm.updatePreferenceToggles(hideDownvoted = it) },
                        onResetFeedback = { vm.resetFeedback() },
                        onExportRss = { vm.exportRecommendationsRss() }
                    )
                }
            }
        }
    }
}
