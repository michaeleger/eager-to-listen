package com.eagertolisten.app

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.eagertolisten.app.diagnostics.CrashReporter
import com.eagertolisten.app.service.PlaybackController
import com.eagertolisten.app.ui.components.MiniPlayer
import com.eagertolisten.app.ui.components.PlayerSheet
import com.eagertolisten.app.ui.screens.DiscoverScreen
import com.eagertolisten.app.ui.screens.QueueScreen
import com.eagertolisten.app.ui.screens.SettingsScreen
import com.eagertolisten.app.data.sync.SyncManager
import com.eagertolisten.app.ui.screens.SubscriptionsScreen
import com.eagertolisten.app.ui.theme.BurntOrange
import com.eagertolisten.app.ui.theme.EagerToListenTheme
import com.eagertolisten.app.ui.theme.ForestGreenDarkest
import com.eagertolisten.app.ui.theme.ForestGreenElevated
import com.eagertolisten.app.ui.theme.ForestGreenSurface
import com.eagertolisten.app.ui.theme.TextMuted
import com.eagertolisten.app.ui.theme.TextPrimary
import com.eagertolisten.app.ui.viewmodel.FeedViewModel
import com.eagertolisten.app.ui.viewmodel.PlayerViewModel
import com.eagertolisten.app.ui.viewmodel.QueueViewModel
import com.eagertolisten.app.ui.viewmodel.SuggestionViewModel
import com.eagertolisten.app.data.model.isSuggestionOnly

enum class NavigationTab(val title: String, val icon: ImageVector) {
    QUEUE("Queue", Icons.Default.FormatListBulleted),
    SUBSCRIPTIONS("Podcasts", Icons.Default.Subscriptions),
    DISCOVER("Discover", Icons.Default.Explore),
    SETTINGS("Settings", Icons.Default.Settings)
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme_NoActionBar)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        handleVoiceOrSearchIntent(intent)
        // Not on a restore: the link was already handled before the activity was recreated
        if (savedInstanceState == null) handleLinkIntent(intent)

        // Schedule periodic background updates and backups (default 12 hours)
        val eagerPrefs = getSharedPreferences("eager_settings", android.content.Context.MODE_PRIVATE)
        val updateInterval = eagerPrefs.getInt(
            com.eagertolisten.app.worker.ScheduledUpdateWorker.PREF_KEY_UPDATE_INTERVAL_HOURS,
            com.eagertolisten.app.worker.ScheduledUpdateWorker.DEFAULT_UPDATE_INTERVAL_HOURS
        )
        com.eagertolisten.app.worker.ScheduledUpdateWorker.scheduleOrUpdate(this, updateInterval)

        setContent {
            EagerToListenTheme {
                val playerViewModel: PlayerViewModel = viewModel()
                val queueViewModel: QueueViewModel = viewModel()
                val feedViewModel: FeedViewModel = viewModel()
                val suggestionViewModel: SuggestionViewModel = viewModel()
                val syncManager = remember { SyncManager(this@MainActivity) }

                val playbackState by playerViewModel.playbackState.collectAsState()
                val currentPodcast by playerViewModel.currentPodcast.collectAsState()
                val isPlayerExpanded by playerViewModel.isExpanded.collectAsState()
                val chapters by playerViewModel.chapters.collectAsState()
                val transcriptCues by playerViewModel.transcriptCues.collectAsState()
                val queueEpisodes by queueViewModel.queueEpisodes.collectAsState()
                val userMessage by feedViewModel.userMessage.collectAsState()

                val snackbarHostState = remember { SnackbarHostState() }
                var selectedTab by remember { mutableIntStateOf(0) }

                // System Back (gesture or button) collapses the full-screen player instead of
                // leaving the app, so nobody gets stuck in it.
                BackHandler(enabled = isPlayerExpanded && playbackState.currentEpisode != null) {
                    playerViewModel.setExpanded(false)
                }

                // Add show: a podcast/RSS link opened, shared or pasted (default priority 2)
                com.eagertolisten.app.ui.screens.AddShowSheet(feedViewModel)

                // If the app crashed last time, offer to email the saved report to the developer.
                var pendingCrashReport by remember { mutableStateOf(CrashReporter.pendingReport(applicationContext)) }
                pendingCrashReport?.let { report ->
                    AlertDialog(
                        onDismissRequest = {
                            CrashReporter.markPendingHandled(applicationContext)
                            pendingCrashReport = null
                        },
                        title = { Text("Eager to Listen crashed last time") },
                        text = {
                            Text(
                                "Send the crash report to the developer? It opens your email app with the " +
                                    "report filled in, so you can read it (and add what you were doing) before you send it. " +
                                    "You can also send it later from Settings."
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                CrashReporter.markPendingHandled(applicationContext)
                                pendingCrashReport = null
                                if (!CrashReporter.emailReport(this@MainActivity, report)) {
                                    android.widget.Toast.makeText(
                                        this@MainActivity,
                                        "No email app found. Send it to ${CrashReporter.DEVELOPER_EMAIL} from Settings later.",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }) { Text("Send", color = BurntOrange) }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                CrashReporter.markPendingHandled(applicationContext)
                                pendingCrashReport = null
                            }) { Text("Not now", color = TextMuted) }
                        }
                    )
                }

                LaunchedEffect(userMessage) {
                    userMessage?.let {
                        snackbarHostState.showSnackbar(it)
                        feedViewModel.clearUserMessage()
                    }
                }

                // Silently refresh podcast feeds on startup and check for expired live sessions
                LaunchedEffect(Unit) {
                    feedViewModel.refreshAllFeeds(silent = true)
                    com.eagertolisten.app.service.LiveSessionManager.checkAndRevertIfExpired(
                        applicationContext,
                        com.eagertolisten.app.data.repository.PodcastRepository(applicationContext)
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = ForestGreenDarkest
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Scaffold(
                            containerColor = ForestGreenDarkest,
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            bottomBar = {
                                Column {
                                    // Docked MiniPlayer (if audio loaded)
                                    if (playbackState.currentEpisode != null && !isPlayerExpanded) {
                                        MiniPlayer(
                                            playbackState = playbackState,
                                            onTogglePlayPause = { playerViewModel.togglePlayPause() },
                                            onSeekBack = { playerViewModel.seekBack() },
                                            onSeekForward = { playerViewModel.seekForward() },
                                            onClick = { playerViewModel.setExpanded(true) }
                                        )
                                    }

                                    // One-Handed Bottom Navigation Bar
                                    NavigationBar(
                                        containerColor = ForestGreenSurface,
                                        contentColor = TextPrimary
                                    ) {
                                        NavigationTab.values().forEachIndexed { index, tab ->
                                            NavigationBarItem(
                                                selected = selectedTab == index,
                                                onClick = {
                                                    // Tapping Podcasts again closes an open show and returns to the list
                                                    if (tab == NavigationTab.SUBSCRIPTIONS) {
                                                        feedViewModel.selectPodcast(null)
                                                    }
                                                    selectedTab = index
                                                },
                                                icon = {
                                                    Icon(
                                                        imageVector = tab.icon,
                                                        contentDescription = tab.title
                                                    )
                                                },
                                                label = {
                                                    Text(
                                                        text = tab.title,
                                                        fontSize = 11.sp
                                                    )
                                                },
                                                colors = NavigationBarItemDefaults.colors(
                                                    selectedIconColor = TextPrimary,
                                                    selectedTextColor = BurntOrange,
                                                    indicatorColor = BurntOrange,
                                                    unselectedIconColor = TextMuted,
                                                    unselectedTextColor = TextMuted
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        ) { paddingValues ->
                            Box(modifier = Modifier.padding(bottom = paddingValues.calculateBottomPadding())) {
                                when (selectedTab) {
                                    0 -> QueueScreen(
                                        queueViewModel = queueViewModel,
                                        onPlayEpisode = { ep ->
                                            playerViewModel.playEpisode(ep, ep.podcastId)
                                        },
                                        onNavigateToDiscover = { selectedTab = 2 }
                                    )
                                    1 -> SubscriptionsScreen(
                                        feedViewModel = feedViewModel,
                                        onPlayEpisode = { ep ->
                                            playerViewModel.playEpisode(ep, ep.podcastId)
                                        },
                                        onNavigateToDiscover = { selectedTab = 2 }
                                    )
                                    2 -> DiscoverScreen(
                                        feedViewModel = feedViewModel,
                                        suggestionViewModel = suggestionViewModel,
                                        onPlayEpisode = { ep ->
                                            playerViewModel.playEpisode(ep, ep.podcastId)
                                        }
                                    )
                                    3 -> SettingsScreen(syncManager = syncManager)
                                }
                            }
                        }

                        // Expandable Now Playing Player Sheet
                        AnimatedVisibility(
                            visible = isPlayerExpanded && playbackState.currentEpisode != null,
                            enter = slideInVertically(initialOffsetY = { it }),
                            exit = slideOutVertically(targetOffsetY = { it })
                        ) {
                            PlayerSheet(
                                playbackState = playbackState,
                                chapters = chapters,
                                transcriptCues = transcriptCues,
                                queueEpisodes = queueEpisodes,
                                currentPodcast = currentPodcast,
                                onTogglePlayPause = { playerViewModel.togglePlayPause() },
                                onSeekTo = { playerViewModel.seekTo(it) },
                                onSeekBack = { playerViewModel.seekBack() },
                                onSeekForward = { playerViewModel.seekForward() },
                                onSetSpeed = { playerViewModel.setSpeed(it) },
                                onPlayQueueEpisode = { ep ->
                                    playerViewModel.playEpisode(ep, ep.podcastId)
                                },
                                onOpenPodcast = currentPodcast?.let { podcast ->
                                    {
                                        playerViewModel.setExpanded(false)
                                        if (podcast.isSuggestionOnly) {
                                            // Not one of their shows: offer to follow it instead
                                            feedViewModel.openAddShow(podcast.feedUrl)
                                        } else {
                                            selectedTab = NavigationTab.SUBSCRIPTIONS.ordinal
                                            feedViewModel.selectPodcast(podcast)
                                        }
                                    }
                                },
                                onDismiss = { playerViewModel.setExpanded(false) }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(Dispatchers.IO) {
            val repository = com.eagertolisten.app.data.repository.PodcastRepository(applicationContext)
            com.eagertolisten.app.service.LiveSessionManager.checkAndRevertIfExpired(applicationContext, repository)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVoiceOrSearchIntent(intent)
        handleLinkIntent(intent)
    }

    /**
     * A podcast or RSS link opened in, or shared to, the app: open Add show for it (default
     * priority 2). See FeedLink for the kinds of links understood.
     */
    private fun handleLinkIntent(intent: Intent?) {
        if (intent == null) return
        // A feed file opened from Downloads or Files: use the address the feed gives for itself
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "content") {
            val uri = intent.data ?: return
            lifecycleScope.launch {
                val xml = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        // The feed's own address sits near the top: the first 256 KB is plenty
                        contentResolver.openInputStream(uri)?.use { input ->
                            val buf = ByteArray(256 * 1024)
                            var n = 0
                            while (n < buf.size) {
                                val r = input.read(buf, n, buf.size - n)
                                if (r < 0) break
                                n += r
                            }
                            String(buf, 0, n, Charsets.UTF_8)
                        }
                    } catch (e: Exception) {
                        null
                    }
                }
                val url = com.eagertolisten.app.data.model.FeedLink.feedUrlFromXml(xml)
                if (url != null) {
                    androidx.lifecycle.ViewModelProvider(this@MainActivity)[FeedViewModel::class.java].openAddShow(url)
                } else {
                    android.widget.Toast.makeText(
                        this@MainActivity,
                        "That feed file doesn't say where it lives online. Paste the show's feed link in Add show instead.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
            return
        }
        val text = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
            else -> null
        } ?: return
        when (com.eagertolisten.app.data.model.FeedLink.resolve(text)) {
            is com.eagertolisten.app.data.model.FeedLink.Target.Feed,
            is com.eagertolisten.app.data.model.FeedLink.Target.Apple ->
                androidx.lifecycle.ViewModelProvider(this)[FeedViewModel::class.java].openAddShow(text)
            else -> if (intent.action == Intent.ACTION_SEND) {
                android.widget.Toast.makeText(this, "That doesn't look like a podcast link", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun handleVoiceOrSearchIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        android.util.Log.i("MainActivity", "handleVoiceOrSearchIntent: action=$action, extras=${intent.extras}")
        if (action == "android.media.action.MEDIA_PLAY_FROM_SEARCH" ||
            action == "android.intent.action.MEDIA_SEARCH" ||
            action == "com.google.android.gms.actions.SEARCH_ACTION") {
            val query = intent.getStringExtra(SearchManager.QUERY)
                ?: intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE)
                ?: intent.getStringExtra("query")
                ?: intent.getStringExtra(Intent.EXTRA_TEXT)
            android.util.Log.i("MainActivity", "Extracted voice search query: '$query'")
            PlaybackController.playFromSearch(this, query)
        }
    }

    override fun onDestroy() {
        PlaybackController.release()
        super.onDestroy()
    }
}
