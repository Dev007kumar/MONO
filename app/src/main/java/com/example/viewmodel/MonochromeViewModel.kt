package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.MusicRepository
import com.example.data.local.UserPreferences
import com.example.model.Album
import com.example.model.ApiInstance
import com.example.model.Artist
import com.example.model.AudioQuality
import com.example.model.ExploreFeed
import com.example.model.Playlist
import com.example.model.SearchResults
import com.example.model.ThemeMode
import com.example.model.Track
import com.example.model.TrackSource
import com.example.playback.PlaybackManager
import com.example.playback.PlaybackUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GenreFilter(
    val id: Int,
    val label: String
)

val MonochromeGenres = listOf(
    GenreFilter(0, "All"),
    GenreFilter(132, "Pop"),
    GenreFilter(116, "Hip-Hop"),
    GenreFilter(152, "Rock"),
    GenreFilter(106, "Electronic"),
    GenreFilter(129, "Jazz"),
    GenreFilter(165, "R&B"),
    GenreFilter(98, "Classical"),
    GenreFilter(85, "Indie")
)

data class ExploreUiState(
    val selectedGenre: GenreFilter = MonochromeGenres.first(),
    val isLoading: Boolean = true,
    val feed: ExploreFeed = ExploreFeed(),
    val errorMessage: String? = null
)

data class SearchUiState(
    val query: String = "",
    val isSearching: Boolean = false,
    val results: SearchResults = SearchResults(),
    val hasSearched: Boolean = false,
    val errorMessage: String? = null
)

data class AlbumDetailUiState(
    val isLoading: Boolean = false,
    val album: Album? = null,
    val errorMessage: String? = null
)

data class ArtistDetailUiState(
    val artist: Artist? = null,
    val isLoading: Boolean = false,
    val topTracks: List<Track> = emptyList()
)

data class CoreServicesState(
    val catalogOnline: Boolean? = null,
    val catalogLatencyMs: Int? = null,
    val lyricsOnline: Boolean? = null,
    val lyricsLatencyMs: Int? = null
)

class MonochromeViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MusicRepository(application)
    val playbackManager = PlaybackManager(application, repository)

    val playbackState: StateFlow<PlaybackUiState> = playbackManager.state

    val preferences: StateFlow<UserPreferences> = repository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    val favoriteTracks: StateFlow<List<Track>> = repository.favoriteTracksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val favoriteIds: StateFlow<Set<String>> = repository.favoriteIdsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val recentlyPlayed: StateFlow<List<Track>> = repository.recentlyPlayedFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localTracks: StateFlow<List<Track>> = repository.localTracksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlists: StateFlow<List<Playlist>> = repository.playlistsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val instances: StateFlow<List<ApiInstance>> = repository.instancesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _exploreState = MutableStateFlow(ExploreUiState())
    val exploreState: StateFlow<ExploreUiState> = _exploreState.asStateFlow()

    private val _searchState = MutableStateFlow(SearchUiState())
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    private val _albumDetailState = MutableStateFlow(AlbumDetailUiState())
    val albumDetailState: StateFlow<AlbumDetailUiState> = _albumDetailState.asStateFlow()

    private val _artistDetailState = MutableStateFlow(ArtistDetailUiState())
    val artistDetailState: StateFlow<ArtistDetailUiState> = _artistDetailState.asStateFlow()

    private val _isPingingInstances = MutableStateFlow(false)
    val isPingingInstances: StateFlow<Boolean> = _isPingingInstances.asStateFlow()

    private val _isSyncingGitHub = MutableStateFlow(false)
    val isSyncingGitHub: StateFlow<Boolean> = _isSyncingGitHub.asStateFlow()

    private val _coreServicesState = MutableStateFlow(CoreServicesState())
    val coreServicesState: StateFlow<CoreServicesState> = _coreServicesState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private var searchDebounceJob: Job? = null

    init {
        viewModelScope.launch {
            repository.ensureDefaultInstancesSeeded()
            // Run background health check so HiFi failover & core services know online nodes right away
            launch {
                _isPingingInstances.value = true
                runCatching { refreshCoreServices() }
                runCatching { repository.pingAllInstances() }
                _isPingingInstances.value = false
            }
        }
        loadExplore(MonochromeGenres.first())
    }

    fun loadExplore(genre: GenreFilter = _exploreState.value.selectedGenre) {
        viewModelScope.launch {
            _exploreState.update { it.copy(selectedGenre = genre, isLoading = true, errorMessage = null) }
            runCatching { repository.fetchExploreFeed(genre.id, genre.label) }
                .onSuccess { feed ->
                    if (feed.trendingTracks.isEmpty() && feed.featuredAlbums.isEmpty()) {
                        _exploreState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = "Unable to reach music catalog. Check connection or play Local Files."
                            )
                        }
                    } else {
                        _exploreState.update {
                            it.copy(isLoading = false, feed = feed, errorMessage = null)
                        }
                    }
                }
                .onFailure {
                    _exploreState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "Connection unavailable. You can still play imported local tracks."
                        )
                    }
                }
        }
    }

    fun onSearchQueryChanged(newQuery: String) {
        _searchState.update { it.copy(query = newQuery) }
        searchDebounceJob?.cancel()
        if (newQuery.isBlank()) {
            _searchState.update {
                it.copy(isSearching = false, hasSearched = false, results = SearchResults(), errorMessage = null)
            }
            return
        }
        searchDebounceJob = viewModelScope.launch {
            delay(450L)
            executeSearch(newQuery)
        }
    }

    fun submitSearch(query: String = _searchState.value.query) {
        searchDebounceJob?.cancel()
        if (query.isBlank()) return
        _searchState.update { it.copy(query = query) }
        viewModelScope.launch {
            executeSearch(query)
        }
    }

    private suspend fun executeSearch(query: String) {
        _searchState.update { it.copy(isSearching = true, errorMessage = null) }
        runCatching { repository.searchCatalog(query) }
            .onSuccess { results ->
                _searchState.update {
                    it.copy(
                        isSearching = false,
                        hasSearched = true,
                        results = results,
                        errorMessage = null
                    )
                }
            }
            .onFailure {
                _searchState.update {
                    it.copy(
                        isSearching = false,
                        hasSearched = true,
                        errorMessage = "Search failed. Check your network connection or active instances."
                    )
                }
            }
    }

    fun clearRecentSearches() {
        viewModelScope.launch { repository.clearRecentSearches() }
    }

    fun loadAlbum(album: Album) {
        viewModelScope.launch {
            _albumDetailState.value = AlbumDetailUiState(isLoading = true, album = album)
            runCatching { repository.fetchAlbumDetail(album.id, album.source) }
                .onSuccess { detailed ->
                    _albumDetailState.value = AlbumDetailUiState(
                        isLoading = false,
                        album = detailed ?: album,
                        errorMessage = if (detailed == null) "Could not load full tracklist." else null
                    )
                }
                .onFailure {
                    _albumDetailState.value = AlbumDetailUiState(
                        isLoading = false,
                        album = album,
                        errorMessage = "Unable to load album tracks."
                    )
                }
        }
    }

    fun loadArtist(artist: Artist) {
        viewModelScope.launch {
            _artistDetailState.value = ArtistDetailUiState(artist = artist, isLoading = true)
            val tracks = runCatching {
                when {
                    artist.source == TrackSource.AUDIUS_FULL || artist.id.startsWith("aud_user_") -> {
                        repository.fetchArtistTopTracks(artist.id)
                    }
                    artist.source == TrackSource.DEEZER_CATALOG || artist.id.startsWith("dz_artist_") -> {
                        repository.fetchArtistTopTracks(artist.id)
                    }
                    else -> repository.searchCatalog(artist.name).tracks
                }
            }.getOrDefault(emptyList())
            _artistDetailState.value = ArtistDetailUiState(
                artist = artist,
                isLoading = false,
                topTracks = tracks
            )
        }
    }

    fun playTrack(track: Track, contextTracks: List<Track> = listOf(track)) {
        playbackManager.playTrack(track, contextTracks)
    }

    fun playAll(tracks: List<Track>, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        playbackManager.playQueue(tracks, startIndex = 0, shuffle = shuffle)
    }

    fun addToQueue(track: Track, playNext: Boolean = false) {
        playbackManager.addToQueue(track, playNext)
        showMessage(if (playNext) "Playing next: ${track.title}" else "Added to queue: ${track.title}")
    }

    fun toggleFavorite(track: Track) {
        viewModelScope.launch {
            val nowFav = repository.toggleFavorite(track)
            showMessage(if (nowFav) "Saved to Favorites" else "Removed from Favorites")
        }
    }

    fun importLocalFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val imported = repository.importLocalAudioFiles(uris)
            if (imported.isNotEmpty()) {
                showMessage("Imported ${imported.size} local audio track${if (imported.size > 1) "s" else ""}")
            } else {
                showMessage("No readable audio files found")
            }
        }
    }

    fun deleteLocalTrack(trackId: String) {
        viewModelScope.launch {
            repository.deleteLocalTrack(trackId)
            showMessage("Removed from Local Library")
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearListeningHistory()
            showMessage("Listening history cleared")
        }
    }

    fun observePlaylist(playlistId: Long): Flow<Playlist?> = repository.observePlaylistById(playlistId)
    fun observePlaylistTracks(playlistId: Long): Flow<List<Track>> = repository.observePlaylistTracks(playlistId)

    fun createPlaylist(name: String, description: String = "", initialTrack: Track? = null) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = repository.createPlaylist(name, description)
            if (initialTrack != null) {
                repository.addTrackToPlaylist(id, initialTrack)
                showMessage("Created \"$name\" & added track")
            } else {
                showMessage("Playlist \"$name\" created")
            }
        }
    }

    fun renamePlaylist(playlistId: Long, name: String, description: String = "") {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.renamePlaylist(playlistId, name, description)
            showMessage("Playlist updated")
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch {
            repository.deletePlaylist(playlistId)
            showMessage("Playlist deleted")
        }
    }

    fun addTrackToPlaylist(playlistId: Long, playlistName: String, track: Track) {
        viewModelScope.launch {
            repository.addTrackToPlaylist(playlistId, track)
            showMessage("Added to $playlistName")
        }
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        viewModelScope.launch {
            repository.removeTrackFromPlaylist(playlistId, trackId)
            showMessage("Removed from playlist")
        }
    }

    fun pingAllInstances() {
        if (_isPingingInstances.value) return
        viewModelScope.launch {
            _isPingingInstances.value = true
            runCatching { refreshCoreServices() }
            runCatching { repository.pingAllInstances() }
            _isPingingInstances.value = false
            showMessage("Health check complete")
        }
    }

    fun syncInstancesFromGitHub() {
        if (_isSyncingGitHub.value) return
        viewModelScope.launch {
            _isSyncingGitHub.value = true
            val added = runCatching { repository.syncInstancesFromGitHub() }.getOrElse { -1 }
            _isSyncingGitHub.value = false
            when {
                added > 0 -> {
                    showMessage("Imported $added community node${if (added > 1) "s" else ""} from GitHub")
                    pingAllInstances()
                }
                added == 0 -> {
                    showMessage("Instances already up to date — pinging nodes")
                    pingAllInstances()
                }
                else -> showMessage("Could not reach GitHub — check internet connection")
            }
        }
    }

    private suspend fun refreshCoreServices() {
        val (catalog, lyrics) = repository.pingCoreServices()
        _coreServicesState.value = CoreServicesState(
            catalogOnline = catalog.isOnline,
            catalogLatencyMs = catalog.latencyMs,
            lyricsOnline = lyrics.isOnline,
            lyricsLatencyMs = lyrics.latencyMs
        )
    }

    fun addCustomInstance(name: String, baseUrl: String) {
        if (baseUrl.isBlank()) return
        viewModelScope.launch {
            repository.addCustomInstance(name, baseUrl)
            showMessage("Added custom HiFi instance")
            pingAllInstances()
        }
    }

    fun toggleInstance(instanceId: Long, enabled: Boolean) {
        viewModelScope.launch { repository.toggleInstanceEnabled(instanceId, enabled) }
    }

    fun deleteCustomInstance(instanceId: Long) {
        viewModelScope.launch {
            repository.deleteCustomInstance(instanceId)
            showMessage("Removed custom instance")
        }
    }

    fun setAudioQuality(quality: AudioQuality) {
        viewModelScope.launch {
            repository.setAudioQuality(quality)
            showMessage("Streaming quality: ${quality.label}")
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repository.setThemeMode(mode) }
    }

    fun setAutoFailover(enabled: Boolean) {
        viewModelScope.launch { repository.setAutoFailover(enabled) }
    }

    fun setShowAudioBadges(enabled: Boolean) {
        viewModelScope.launch { repository.setShowAudioBadges(enabled) }
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        playbackManager.release()
        super.onCleared()
    }
}
