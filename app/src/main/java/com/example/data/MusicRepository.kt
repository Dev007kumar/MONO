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
import com.example.data.remote.AudiusFullTrackClient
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
    private val audiusClient = AudiusFullTrackClient()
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

    suspend fun fetchExploreFeed(genreId: Int = 0, genreLabel: String = "All"): ExploreFeed {
        val instances = instanceDao.getAllInstances().map { it.toDomain() }
        // Primary: live decentralized Audius full-length audio network (never 30s previews)
        val audiusFeed = runCatching { audiusClient.fetchExploreFeed(instances, genreLabel) }.getOrNull()
        if (audiusFeed != null && audiusFeed.trendingTracks.isNotEmpty()) {
            return audiusFeed
        }
        return catalogClient.fetchExploreFeed(genreId)
    }

    suspend fun searchCatalog(query: String): SearchResults {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return SearchResults()
        preferencesRepo.addRecentSearch(trimmed)
        val prefs = preferencesRepo.preferencesFlow.first()
        val instances = instanceDao.getAllInstances().map { it.toDomain() }

        // 1. Try any custom/official Monochrome HiFi nodes that are online
        val hifiNodes = instances.filter { it.isEnabled && !audiusClient.isAudiusNode(it.baseUrl) }
        if (hifiNodes.isNotEmpty()) {
            val hifiResults = hifiClient.search(hifiNodes, trimmed, prefs.autoFailover)
            if (hifiResults != null && hifiResults.tracks.isNotEmpty()) {
                return hifiResults
            }
        }

        // 2. Primary full-length open network (Audius decentralized nodes)
        val audiusResults = audiusClient.search(instances, trimmed)
        if (audiusResults != null && (audiusResults.tracks.isNotEmpty() || audiusResults.albums.isNotEmpty())) {
            return audiusResults
        }

        // 3. Last resort catalog fallback
        return catalogClient.search(trimmed)
    }

    suspend fun fetchAlbumDetail(albumId: String, source: TrackSource): Album? {
        val prefs = preferencesRepo.preferencesFlow.first()
        val instances = instanceDao.getAllInstances().map { it.toDomain() }
        return when {
            source == TrackSource.AUDIUS_FULL || albumId.startsWith("aud_pl_") -> {
                audiusClient.fetchAlbumOrPlaylist(instances, albumId)
            }
            source == TrackSource.HIFI_API || albumId.startsWith("hifi_album_") -> {
                val hifiNodes = instances.filter { !audiusClient.isAudiusNode(it.baseUrl) }
                hifiClient.fetchAlbum(hifiNodes, albumId, prefs.autoFailover)
                    ?: catalogClient.fetchAlbum(albumId)
            }
            else -> catalogClient.fetchAlbum(albumId)
        }
    }

    suspend fun fetchArtistTopTracks(artistId: String): List<Track> {
        val instances = instanceDao.getAllInstances().map { it.toDomain() }
        return if (artistId.startsWith("aud_user_")) {
            audiusClient.fetchArtistTopTracks(instances, artistId)
        } else {
            catalogClient.fetchArtistTopTracks(artistId)
        }
    }

    /**
     * Resolves a FULL-LENGTH playable audio stream for every track:
     * 1. Local SAF track -> direct device URI
     * 2. Audius Decentralized Node -> 100% full-length 320 kbps stream
     * 3. Monochrome HiFi API custom/online node -> full-length FLAC / Hi-Res DASH
     * 4. Cross-source full-length Audius match before ever touching a 30s preview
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
        val allInstances = instanceDao.getAllInstances().map { it.toDomain() }
        val orderedInstances = allInstances
            .filter { it.isEnabled }
            .sortedBy {
                when (it.status) {
                    InstanceStatus.ONLINE -> 0
                    InstanceStatus.UNTESTED, InstanceStatus.CHECKING -> 1
                    InstanceStatus.OFFLINE -> 2
                }
            }
        val hifiInstances = orderedInstances.filter { !audiusClient.isAudiusNode(it.baseUrl) }

        // 1. Direct Audius full-length track
        if (track.source == TrackSource.AUDIUS_FULL || track.id.startsWith("aud_")) {
            val audiusStream = audiusClient.resolveFullStream(orderedInstances, track.id)
            if (audiusStream != null) return audiusStream
        }

        // 2. Direct Monochrome HiFi lossless track
        if ((track.source == TrackSource.HIFI_API || track.id.startsWith("hifi_")) && hifiInstances.isNotEmpty()) {
            val hifiStream = hifiClient.resolveTrackStream(
                instances = hifiInstances,
                rawTrackId = track.id,
                quality = prefs.audioQuality,
                autoFailover = prefs.autoFailover
            )
            if (hifiStream != null) return hifiStream
        }

        // 3. Upgrade any legacy/catalog track to a FULL-LENGTH HiFi or Audius stream
        if (hifiInstances.any { it.status == InstanceStatus.ONLINE }) {
            val matchedId = hifiClient.findFirstTrackId(
                instances = hifiInstances,
                title = track.title,
                artist = track.artist,
                autoFailover = prefs.autoFailover
            )
            if (matchedId != null) {
                val fullHiFi = hifiClient.resolveTrackStream(
                    instances = hifiInstances,
                    rawTrackId = matchedId,
                    quality = prefs.audioQuality,
                    autoFailover = prefs.autoFailover
                )
                if (fullHiFi != null) return fullHiFi
            }
        }

        val fullAudiusMatch = audiusClient.findMatchingFullStream(orderedInstances, track.title, track.artist)
        if (fullAudiusMatch != null) return fullAudiusMatch

        // 4. Final fallback only if no full-length network stream matched
        if (track.id.startsWith("dz_")) {
            val fresh = catalogClient.resolveFreshStreamUrl(track.id) ?: track.streamUrl
            if (!fresh.isNullOrBlank()) {
                return StreamResolution(
                    streamUrl = fresh,
                    qualityLabel = "30s PREVIEW",
                    instanceName = "Catalog Preview",
                    isPreviewOnly = true
                )
            }
        }

        val fallbackUrl = track.streamUrl?.takeIf { it.startsWith("http") }
            ?: catalogClient.findMatchingStreamUrl(track.title, track.artist)
        return fallbackUrl?.let {
            StreamResolution(
                streamUrl = it,
                qualityLabel = "30s PREVIEW",
                instanceName = "Catalog Preview",
                isPreviewOnly = true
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
            instanceDao.updateHealth(it.id, InstanceStatus.CHECKING.name, it.latencyMs, null)
        }
        instances.map { entity ->
            async {
                val result = hifiClient.pingInstance(entity.baseUrl)
                instanceDao.updateHealth(
                    id = entity.id,
                    status = if (result.isOnline) InstanceStatus.ONLINE.name else InstanceStatus.OFFLINE.name,
                    latencyMs = result.latencyMs,
                    lastError = result.errorReason
                )
            }
        }.awaitAll()
    }

    suspend fun syncInstancesFromGitHub(): Int {
        // Pull live healthy decentralized Audius nodes first, plus Monochrome GitHub community nodes
        val liveAudius = runCatching { audiusClient.fetchLiveDiscoveryNodes() }.getOrDefault(emptyList())
        val githubNodes = runCatching { hifiClient.fetchCommunityInstancesFromGitHub() }.getOrDefault(emptyList())
        val fetched = (liveAudius + githubNodes).distinctBy { it.second.trimEnd('/').lowercase() }
        if (fetched.isEmpty()) return 0
        val existing = instanceDao.getAllInstances()
        val existingUrls = existing.map { it.baseUrl.trimEnd('/').lowercase() }.toSet()
        var nextPriority = existing.size
        var addedCount = 0
        for ((name, url) in fetched) {
            val normalized = url.trimEnd('/')
            if (!existingUrls.contains(normalized.lowercase())) {
                instanceDao.insert(
                    ApiInstanceEntity(
                        name = name,
                        baseUrl = normalized,
                        isEnabled = true,
                        isCustom = true,
                        status = InstanceStatus.UNTESTED.name,
                        priority = nextPriority++
                    )
                )
                addedCount++
            }
        }
        return addedCount
    }

    suspend fun pingCoreServices(): Pair<com.example.data.remote.InstancePingResult, com.example.data.remote.InstancePingResult> =
        coroutineScope {
            val fullAudioJob = async {
                hifiClient.pingCoreUrl("https://api.audius.co/v1/tracks/trending?limit=1&app_name=Monochrome")
            }
            val lyricsJob = async { hifiClient.pingCoreUrl("https://lrclib.net/api/search?q=daft") }
            fullAudioJob.await() to lyricsJob.await()
        }

    suspend fun setAudioQuality(quality: AudioQuality) = preferencesRepo.setAudioQuality(quality)
    suspend fun setThemeMode(mode: ThemeMode) = preferencesRepo.setThemeMode(mode)
    suspend fun setAutoFailover(enabled: Boolean) = preferencesRepo.setAutoFailover(enabled)
    suspend fun setShowAudioBadges(enabled: Boolean) = preferencesRepo.setShowAudioBadges(enabled)
    suspend fun clearRecentSearches() = preferencesRepo.clearRecentSearches()
}
