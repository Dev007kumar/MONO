package com.example.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.R
import com.example.model.Track
import com.example.ui.components.AddToPlaylistDialog
import com.example.ui.components.MiniPlayerBar
import com.example.ui.screens.AlbumDetailScreen
import com.example.ui.screens.ArtistDetailScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.NowPlayingScreen
import com.example.ui.screens.PlaylistDetailScreen
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MonochromeTheme
import com.example.viewmodel.MonochromeViewModel

private object Routes {
    const val EXPLORE = "explore"
    const val SEARCH = "search"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val ALBUM = "album"
    const val ARTIST = "artist"
    const val PLAYLIST = "playlist/{playlistId}"

    fun playlist(id: Long) = "playlist/$id"
}

private data class NavDestinationItem(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val TopDestinations = listOf(
    NavDestinationItem(Routes.EXPLORE, R.string.nav_home, Icons.Filled.Explore, Icons.Outlined.Explore),
    NavDestinationItem(Routes.SEARCH, R.string.nav_search, Icons.Filled.Search, Icons.Outlined.Search),
    NavDestinationItem(Routes.LIBRARY, R.string.nav_library, Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic),
    NavDestinationItem(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
)

@Composable
fun MonochromeApp(viewModel: MonochromeViewModel) {
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val exploreState by viewModel.exploreState.collectAsStateWithLifecycle()
    val searchState by viewModel.searchState.collectAsStateWithLifecycle()
    val albumDetailState by viewModel.albumDetailState.collectAsStateWithLifecycle()
    val artistDetailState by viewModel.artistDetailState.collectAsStateWithLifecycle()
    val favoriteTracks by viewModel.favoriteTracks.collectAsStateWithLifecycle()
    val favoriteIds by viewModel.favoriteIds.collectAsStateWithLifecycle()
    val recentlyPlayed by viewModel.recentlyPlayed.collectAsStateWithLifecycle()
    val localTracks by viewModel.localTracks.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val instances by viewModel.instances.collectAsStateWithLifecycle()
    val coreServicesState by viewModel.coreServicesState.collectAsStateWithLifecycle()
    val isPingingInstances by viewModel.isPingingInstances.collectAsStateWithLifecycle()
    val isSyncingGitHub by viewModel.isSyncingGitHub.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: Routes.EXPLORE

    val snackbarHostState = remember { SnackbarHostState() }
    var isNowPlayingExpanded by remember { mutableStateOf(false) }
    var trackForPlaylistDialog by remember { mutableStateOf<Track?>(null) }

    // Zero-permission Android SAF Audio File Picker
    val importAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importLocalFiles(uris)
        }
    }

    // Request notification permission politely on Android 13+ when audio starts playing for media controls
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    var hasRequestedNotificationPerm by remember { mutableStateOf(false) }
    LaunchedEffect(playbackState.isPlaying) {
        if (playbackState.isPlaying && !hasRequestedNotificationPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasRequestedNotificationPerm = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    fun navigateTopLevel(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    MonochromeTheme(themeMode = preferences.themeMode) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavigationRail = maxWidth >= 680.dp
            val hasMiniPlayer = playbackState.currentTrack != null
            val miniPlayerClearance = if (hasMiniPlayer) 86.dp else 0.dp

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.padding(bottom = miniPlayerClearance)
                    )
                },
                bottomBar = {
                    if (!useNavigationRail) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (hasMiniPlayer) {
                                MiniPlayerBar(
                                    playbackState = playbackState,
                                    showAudioBadges = preferences.showAudioBadges,
                                    onExpand = { isNowPlayingExpanded = true },
                                    onTogglePlayPause = { viewModel.playbackManager.togglePlayPause() },
                                    onNext = { viewModel.playbackManager.skipNext() }
                                )
                            }
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface,
                                tonalElevation = 0.dp
                            ) {
                                TopDestinations.forEach { dest ->
                                    val selected = currentRoute == dest.route
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { navigateTopLevel(dest.route) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = stringResource(dest.labelRes)
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = stringResource(dest.labelRes),
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                            indicatorColor = MaterialTheme.colorScheme.primary,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.testTag("nav_${dest.route}")
                                    )
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            top = innerPadding.calculateTopPadding(),
                            bottom = if (useNavigationRail) 0.dp else innerPadding.calculateBottomPadding()
                        )
                ) {
                    if (useNavigationRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxHeight()
                                .statusBarsPadding()
                        ) {
                            TopDestinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateTopLevel(dest.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) }
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        val contentBottomPadding = PaddingValues(
                            bottom = if (useNavigationRail && hasMiniPlayer) 96.dp else 12.dp
                        )

                        NavHost(
                            navController = navController,
                            startDestination = Routes.EXPLORE,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            composable(Routes.EXPLORE) {
                                HomeScreen(
                                    exploreState = exploreState,
                                    recentlyPlayed = recentlyPlayed,
                                    instances = instances,
                                    preferences = preferences,
                                    playbackState = playbackState,
                                    favoriteIds = favoriteIds,
                                    onSelectGenre = viewModel::loadExplore,
                                    onRetryExplore = { viewModel.loadExplore() },
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayAll = viewModel::playAll,
                                    onOpenAlbum = { album ->
                                        viewModel.loadAlbum(album)
                                        navController.navigate(Routes.ALBUM)
                                    },
                                    onOpenArtist = { artist ->
                                        viewModel.loadArtist(artist)
                                        navController.navigate(Routes.ARTIST)
                                    },
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onPlayNext = { viewModel.addToQueue(it, playNext = true) },
                                    onAddToQueue = { viewModel.addToQueue(it, playNext = false) },
                                    onRequestAddToPlaylist = { trackForPlaylistDialog = it },
                                    onOpenSettings = { navigateTopLevel(Routes.SETTINGS) },
                                    onImportLocalAudio = { importAudioLauncher.launch(arrayOf("audio/*")) },
                                    bottomPadding = contentBottomPadding
                                )
                            }

                            composable(Routes.SEARCH) {
                                SearchScreen(
                                    searchState = searchState,
                                    preferences = preferences,
                                    playbackState = playbackState,
                                    favoriteIds = favoriteIds,
                                    onQueryChange = viewModel::onSearchQueryChanged,
                                    onSubmitSearch = viewModel::submitSearch,
                                    onClearRecentSearches = viewModel::clearRecentSearches,
                                    onPlayTrack = viewModel::playTrack,
                                    onOpenAlbum = { album ->
                                        viewModel.loadAlbum(album)
                                        navController.navigate(Routes.ALBUM)
                                    },
                                    onOpenArtist = { artist ->
                                        viewModel.loadArtist(artist)
                                        navController.navigate(Routes.ARTIST)
                                    },
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onPlayNext = { viewModel.addToQueue(it, playNext = true) },
                                    onAddToQueue = { viewModel.addToQueue(it, playNext = false) },
                                    onRequestAddToPlaylist = { trackForPlaylistDialog = it },
                                    bottomPadding = contentBottomPadding
                                )
                            }

                            composable(Routes.LIBRARY) {
                                LibraryScreen(
                                    favoriteTracks = favoriteTracks,
                                    playlists = playlists,
                                    localTracks = localTracks,
                                    recentlyPlayed = recentlyPlayed,
                                    preferences = preferences,
                                    playbackState = playbackState,
                                    favoriteIds = favoriteIds,
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayAll = viewModel::playAll,
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onPlayNext = { viewModel.addToQueue(it, playNext = true) },
                                    onAddToQueue = { viewModel.addToQueue(it, playNext = false) },
                                    onRequestAddToPlaylist = { trackForPlaylistDialog = it },
                                    onCreatePlaylist = { name, desc -> viewModel.createPlaylist(name, desc) },
                                    onOpenPlaylist = { id -> navController.navigate(Routes.playlist(id)) },
                                    onDeletePlaylist = viewModel::deletePlaylist,
                                    onImportLocalFiles = { importAudioLauncher.launch(arrayOf("audio/*")) },
                                    onDeleteLocalTrack = viewModel::deleteLocalTrack,
                                    onClearHistory = viewModel::clearHistory,
                                    bottomPadding = contentBottomPadding
                                )
                            }

                            composable(Routes.SETTINGS) {
                                SettingsScreen(
                                    preferences = preferences,
                                    instances = instances,
                                    coreServicesState = coreServicesState,
                                    isPingingInstances = isPingingInstances,
                                    isSyncingGitHub = isSyncingGitHub,
                                    onSelectQuality = viewModel::setAudioQuality,
                                    onSelectTheme = viewModel::setThemeMode,
                                    onToggleAutoFailover = viewModel::setAutoFailover,
                                    onToggleShowAudioBadges = viewModel::setShowAudioBadges,
                                    onPingAllInstances = viewModel::pingAllInstances,
                                    onSyncGitHubInstances = viewModel::syncInstancesFromGitHub,
                                    onToggleInstance = viewModel::toggleInstance,
                                    onAddCustomInstance = viewModel::addCustomInstance,
                                    onDeleteCustomInstance = viewModel::deleteCustomInstance,
                                    onClearHistory = viewModel::clearHistory,
                                    bottomPadding = contentBottomPadding
                                )
                            }

                            composable(Routes.ALBUM) {
                                AlbumDetailScreen(
                                    state = albumDetailState,
                                    playbackState = playbackState,
                                    favoriteIds = favoriteIds,
                                    showAudioBadges = preferences.showAudioBadges,
                                    onBack = { navController.popBackStack() },
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayAll = viewModel::playAll,
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onPlayNext = { viewModel.addToQueue(it, playNext = true) },
                                    onAddToQueue = { viewModel.addToQueue(it, playNext = false) },
                                    onRequestAddToPlaylist = { trackForPlaylistDialog = it },
                                    bottomPadding = contentBottomPadding
                                )
                            }

                            composable(Routes.ARTIST) {
                                ArtistDetailScreen(
                                    state = artistDetailState,
                                    playbackState = playbackState,
                                    favoriteIds = favoriteIds,
                                    showAudioBadges = preferences.showAudioBadges,
                                    onBack = { navController.popBackStack() },
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayAll = viewModel::playAll,
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onPlayNext = { viewModel.addToQueue(it, playNext = true) },
                                    onAddToQueue = { viewModel.addToQueue(it, playNext = false) },
                                    onRequestAddToPlaylist = { trackForPlaylistDialog = it },
                                    bottomPadding = contentBottomPadding
                                )
                            }

                            composable(
                                route = Routes.PLAYLIST,
                                arguments = listOf(navArgument("playlistId") { type = NavType.LongType })
                            ) { backStackEntry ->
                                val playlistId = backStackEntry.arguments?.getLong("playlistId") ?: -1L
                                val playlist by remember(playlistId) {
                                    viewModel.observePlaylist(playlistId)
                                }.collectAsStateWithLifecycle(initialValue = null)
                                val tracks by remember(playlistId) {
                                    viewModel.observePlaylistTracks(playlistId)
                                }.collectAsStateWithLifecycle(initialValue = emptyList())

                                PlaylistDetailScreen(
                                    playlist = playlist,
                                    tracks = tracks,
                                    playbackState = playbackState,
                                    favoriteIds = favoriteIds,
                                    showAudioBadges = preferences.showAudioBadges,
                                    onBack = { navController.popBackStack() },
                                    onDeletePlaylist = {
                                        viewModel.deletePlaylist(playlistId)
                                        navController.popBackStack()
                                    },
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayAll = viewModel::playAll,
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onPlayNext = { viewModel.addToQueue(it, playNext = true) },
                                    onAddToQueue = { viewModel.addToQueue(it, playNext = false) },
                                    onRequestAddToPlaylist = { trackForPlaylistDialog = it },
                                    onRemoveFromPlaylist = { trackId ->
                                        viewModel.removeTrackFromPlaylist(playlistId, trackId)
                                    },
                                    bottomPadding = contentBottomPadding
                                )
                            }
                        }

                        if (useNavigationRail && hasMiniPlayer) {
                            MiniPlayerBar(
                                playbackState = playbackState,
                                showAudioBadges = preferences.showAudioBadges,
                                onExpand = { isNowPlayingExpanded = true },
                                onTogglePlayPause = { viewModel.playbackManager.togglePlayPause() },
                                onNext = { viewModel.playbackManager.skipNext() },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                            )
                        }
                    }
                }
            }

            // Full-Screen Now Playing Sheet Overlay
            AnimatedVisibility(
                visible = isNowPlayingExpanded && playbackState.currentTrack != null,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it })
            ) {
                val activeTrack = playbackState.currentTrack
                NowPlayingScreen(
                    playbackState = playbackState,
                    isFavorite = activeTrack != null && favoriteIds.contains(activeTrack.id),
                    onCollapse = { isNowPlayingExpanded = false },
                    onTogglePlayPause = { viewModel.playbackManager.togglePlayPause() },
                    onSeekTo = { viewModel.playbackManager.seekTo(it) },
                    onSkipNext = { viewModel.playbackManager.skipNext() },
                    onSkipPrevious = { viewModel.playbackManager.skipPrevious() },
                    onToggleShuffle = { viewModel.playbackManager.toggleShuffle() },
                    onCycleRepeat = { viewModel.playbackManager.cycleRepeatMode() },
                    onToggleFavorite = viewModel::toggleFavorite,
                    onRequestAddToPlaylist = { trackForPlaylistDialog = it },
                    onSelectQueueIndex = { viewModel.playbackManager.selectQueueIndex(it) },
                    onRemoveQueueIndex = { viewModel.playbackManager.removeFromQueue(it) },
                    onRetryStream = { viewModel.playbackManager.retryCurrentTrack() },
                    onSetSleepTimer = { viewModel.playbackManager.setSleepTimerMinutes(it) }
                )
            }

            trackForPlaylistDialog?.let { track ->
                AddToPlaylistDialog(
                    track = track,
                    playlists = playlists,
                    onDismiss = { trackForPlaylistDialog = null },
                    onSelectPlaylist = { playlist ->
                        viewModel.addTrackToPlaylist(playlist.id, playlist.name, track)
                        trackForPlaylistDialog = null
                    },
                    onCreateNewWithTrack = { newName ->
                        viewModel.createPlaylist(newName, initialTrack = track)
                        trackForPlaylistDialog = null
                    }
                )
            }
        }
    }
}
