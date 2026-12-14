package com.example.data

import android.content.Context
import android.net.Uri
import com.example.data.local.ApiInstanceEntity
import com.example.data.local.LocalAudioImporter
import com.example.data.local.MonochromeDatabase
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistTrackCrossRef
import com.example.data.local.UserPreferences
import com.example.data.local.UserPreferencesRepository
import com.example.data.local.toDomain
import com.example.data.local.toEntity
import com.example.data.remote.CatalogFallbackClient
import com.example.data.remote.LrclibClient
import com.example.data.remote.MonochromeHiFiClient
import com.example.model.Album
import com.example.model.ApiInstance
import com.example.model.AudioQuality
import com.example.model.ExploreFeed
import com.example.model.InstanceStatus
import com.example.model.LyricsResult
import com.example.model.Playlist
import com.example.model.SearchResults
import com.example.model.StreamResolution
import com.example.model.ThemeMode
import com.example.model.Track
import com.example.model.TrackSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class MusicRepository(context: Context) {
    private val database = MonochromeDatabase.getInstance(context)
    private val trackDao = database.trackDao()
    private val playlistDao = database.playlistDao()
    private val instanceDao = database.apiInstanceDao()
    private val preferencesRepo = UserPreferencesRepository(context)
    private val hifiClient = MonochromeHiFiClient()
    private val catalogClient = CatalogFallbackClient()
    private val lrclibClient = LrclibClient()
    private val localImporter = LocalAudioImporter(context)

    val preferencesFlow: Flow<UserPreferences> = preferencesRepo.preferencesFlow

    val favoriteTracksFlow: Flow<List<Track>> =
        trackDao.observeFavorites().map { list -> list.map { it.toDomain() } }

    val favoriteIdsFlow: Flow<Set<String>> =
        trackDao.observeFavoriteIds().map { it.toSet() }

    val recentlyPlayedFlow: Flow<List<Track>> =
        trackDao.observeRecentlyPlayed().map { list -> list.map { it.toDomain() } }

    val localTracksFlow: Flow<List<Track>> =
        trackDao.observeLocalTracks().map { list -> list.map { it.toDomain() } }

    val playlistsFlow: Flow<List<Playlist>> =
        playlistDao.observePlaylists().map { rows -> rows.map { it.toDomain() } }

    val instancesFlow: Flow<List<ApiInstance>> =
        instanceDao.observeInstances().map { list -> list.map { it.toDomain() } }

    suspend fun ensureDefaultInstancesSeeded() {
        if (instanceDao.count() == 0) {
            instanceDao.insertAll(MonochromeDatabase.defaultInstances)
        }
    }

    suspend fun fetchExploreFeed(genreId: Int = 0): ExploreFeed {
        return catalogClient.fetchExploreFeed(genreId)
    }

    suspend fun searchCatalog(query: String): SearchResults {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return SearchResults()
        preferencesRepo.addRecentSearch(trimmed)
        val prefs = preferencesRepo.preferencesFlow.first()
        val instances = instanceDao.getAllInstances().map { it.toDomain() }

        // Prefer HiFi community instances if any are enabled & responsive; seamlessly fall back to public catalog
        val hifiResults = hifiClient.search(instances, trimmed, prefs.autoFailover)
        if (hifiResults != null && hifiResults.tracks.isNotEmpty()) {
            return hifiResults
        }
        return catalogClient.search(trimmed)
    }

    suspend fun fetchAlbumDetail(albumId: String, source: TrackSource): Album? {
        val prefs = preferencesRepo.preferencesFlow.first()
        val instances = instanceDao.getAllInstances().map { it.toDomain() }
        return if (source == TrackSource.HIFI_API || albumId.startsWith("hifi_album_")) {
            hifiClient.fetchAlbum(instances, albumId, prefs.autoFailover)
                ?: catalogClient.fetchAlbum(albumId)
        } else {
            catalogClient.fetchAlbum(albumId)
        }
    }

    suspend fun fetchArtistTopTracks(artistId: String): List<Track> {
        return catalogClient.fetchArtistTopTracks(artistId)
    }

    /**
     * Resolves the highest-fidelity playable audio stream for a track:
     * 1. Local SAF track -> direct content URI
     * 2. Monochrome HiFi API multi-instance lossless FLAC / Hi-Res stream
     * 3. Public catalog live stream fallback if community proxy nodes are currently unavailable
     */
    suspend fun resolvePlayableStream(track: Track): StreamResolution? {
        if (track.isLocal && !track.localUri.isNullOrBlank()) {
            return StreamResolution(
                streamUrl = track.localUri,
                qualityLabel = track.audioQualityLabel.ifBlank { "LOCAL AUDIO" },
                bitDepth = track.bitDepth,
                sampleRate = track.sampleRate,
                instanceName = "Local Storage"
            )
        }

        val prefs = preferencesRepo.preferencesFlow.first()
        val instances = instanceDao.getAllInstances().map { it.toDomain() }

        // Direct HiFi track resolution
        if (track.source == TrackSource.HIFI_API || track.id.startsWith("hifi_")) {
            val hifiStream = hifiClient.resolveTrackStream(
                instances = instances,
                rawTrackId = track.id,
                quality = prefs.audioQuality,
                autoFailover = prefs.autoFailover
            )
            if (hifiStream != null) return hifiStream
        } else {
            // Attempt upgrading catalog track to lossless FLAC via any verified online HiFi instance
            val onlineInstances = instances.filter { it.isEnabled && it.status == InstanceStatus.ONLINE }
            if (onlineInstances.isNotEmpty()) {
                val matchedId = hifiClient.findFirstTrackId(
                    instances = onlineInstances,
                    title = track.title,
                    artist = track.artist,
                    autoFailover = prefs.autoFailover
                )
                if (matchedId != null) {
                    val upgraded = hifiClient.resolveTrackStream(
                        instances = onlineInstances,
                        rawTrackId = matchedId,
                        quality = prefs.audioQuality,
                        autoFailover = prefs.autoFailover
                    )
                    if (upgraded != null) return upgraded
                }
            }
        }

        // Fresh catalog stream URL (prevents expired tokens)
        if (track.id.startsWith("dz_")) {
            val fresh = catalogClient.resolveFreshStreamUrl(track.id) ?: track.streamUrl
            if (!fresh.isNullOrBlank()) {
                return StreamResolution(
                    streamUrl = fresh,
                    qualityLabel = "STREAM · MP3",
                    instanceName = "Catalog Mirror"
                )
            }
        }

        // Final fallback by title + artist lookup
        val fallbackUrl = track.streamUrl?.takeIf { it.startsWith("http") }
            ?: catalogClient.findMatchingStreamUrl(track.title, track.artist)
        return fallbackUrl?.let {
            StreamResolution(
                streamUrl = it,
                qualityLabel = "STREAM · MP3",
                instanceName = "Catalog Mirror"
            )
        }
    }

    suspend fun fetchLyrics(track: Track): LyricsResult? {
        return lrclibClient.fetchLyrics(
            trackTitle = track.title,
            artistName = track.artist,
            albumName = track.album,
            durationSeconds = track.durationSeconds
        )
    }

    suspend fun recordTrackPlayed(track: Track) {
        val now = System.currentTimeMillis()
        val existing = trackDao.getTrackById(track.id)
        if (existing != null) {
            trackDao.updateLastPlayed(track.id, now)
        } else {
            trackDao.upsertTrack(track.copy(lastPlayedAt = now).toEntity())
        }
    }

    suspend fun toggleFavorite(track: Track): Boolean {
        val existing = trackDao.getTrackById(track.id)
        val newFav = !(existing?.isFavorite ?: track.isFavorite)
        val now = if (newFav) System.currentTimeMillis() else 0L
        if (existing != null) {
            trackDao.updateFavorite(track.id, newFav, now)
        } else {
            trackDao.upsertTrack(track.copy(isFavorite = newFav).toEntity(favoritedAt = now))
        }
        return newFav
    }

    suspend fun clearListeningHistory() {
        trackDao.clearHistory()
    }

    suspend fun importLocalAudioFiles(uris: List<Uri>): List<Track> {
        val tracks = localImporter.importAudioUris(uris)
        if (tracks.isNotEmpty()) {
            trackDao.upsertTracks(tracks.map { it.toEntity() })
        }
        return tracks
    }

    suspend fun deleteLocalTrack(trackId: String) {
        trackDao.deleteLocalTrack(trackId)
    }

    fun observePlaylistTracks(playlistId: Long): Flow<List<Track>> =
        playlistDao.observePlaylistTracks(playlistId).map { list -> list.map { it.toDomain() } }

    fun observePlaylistById(playlistId: Long): Flow<Playlist?> =
        playlistDao.observePlaylistById(playlistId).map { entity ->
            entity?.let {
                Playlist(
                    id = it.id,
                    name = it.name,
                    description = it.description,
                    coverUrl = it.coverUrl,
                    createdAt = it.createdAt
                )
            }
        }

    suspend fun createPlaylist(name: String, description: String = ""): Long {
        return playlistDao.insertPlaylist(
            PlaylistEntity(name = name.trim(), description = description.trim())
        )
    }

    suspend fun renamePlaylist(playlistId: Long, name: String, description: String = "") {
        playlistDao.updatePlaylist(playlistId, name.trim(), description.trim())
    }

    suspend fun deletePlaylist(playlistId: Long) {
        playlistDao.deletePlaylist(playlistId)
    }

    suspend fun addTrackToPlaylist(playlistId: Long, track: Track) {
        val existing = trackDao.getTrackById(track.id)
        if (existing == null) {
            trackDao.upsertTrack(track.toEntity())
        }
        playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = track.id))
    }

    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        playlistDao.removeTrackFromPlaylist(playlistId, trackId)
    }

    suspend fun addCustomInstance(name: String, baseUrl: String) {
        val normalized = baseUrl.trim().let {
            if (!it.startsWith("http://") && !it.startsWith("https://")) "https://$it" else it
        }.trimEnd('/')
        val currentCount = instanceDao.count()
        instanceDao.insert(
            ApiInstanceEntity(
                name = name.trim().ifBlank { "Custom HiFi Node" },
                baseUrl = normalized,
                isEnabled = true,
                isCustom = true,
                status = InstanceStatus.UNTESTED.name,
                priority = currentCount
            )
        )
    }

    suspend fun toggleInstanceEnabled(instanceId: Long, enabled: Boolean) {
        instanceDao.setEnabled(instanceId, enabled)
    }

    suspend fun deleteCustomInstance(instanceId: Long) {
        instanceDao.deleteCustom(instanceId)
    }

    suspend fun pingAllInstances() = coroutineScope {
        val instances = instanceDao.getAllInstances()
        instances.forEach {
            instanceDao.updateHealth(it.id, InstanceStatus.CHECKING.name, it.latencyMs)
        }
        instances.map { entity ->
            async {
                val (ok, latency) = hifiClient.pingInstance(entity.baseUrl)
                instanceDao.updateHealth(
                    id = entity.id,
                    status = if (ok) InstanceStatus.ONLINE.name else InstanceStatus.OFFLINE.name,
                    latencyMs = latency
                )
            }
        }.awaitAll()
    }

    suspend fun setAudioQuality(quality: AudioQuality) = preferencesRepo.setAudioQuality(quality)
    suspend fun setThemeMode(mode: ThemeMode) = preferencesRepo.setThemeMode(mode)
    suspend fun setAutoFailover(enabled: Boolean) = preferencesRepo.setAutoFailover(enabled)
    suspend fun setShowAudioBadges(enabled: Boolean) = preferencesRepo.setShowAudioBadges(enabled)
    suspend fun clearRecentSearches() = preferencesRepo.clearRecentSearches()
}
