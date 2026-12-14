package com.example.data.remote

import com.example.model.Album
import com.example.model.ApiInstance
import com.example.model.Artist
import com.example.model.ExploreFeed
import com.example.model.SearchResults
import com.example.model.StreamResolution
import com.example.model.Track
import com.example.model.TrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Decentralized open music streaming client backed by the official Audius REST API (v1).
 * Streams 100% FULL-LENGTH songs (320 kbps) with zero API keys and native multi-node failover.
 */
class AudiusFullTrackClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val appName = "Monochrome"
    private val defaultNodes = listOf(
        "https://api.audius.co",
        "https://discoveryprovider.audius.co",
        "https://discoveryprovider2.audius.co",
        "https://discoveryprovider3.audius.co"
    )

    private fun buildRequest(url: String): Request = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("User-Agent", "MonochromeAndroid/1.0")
        .get()
        .build()

    fun isAudiusNode(baseUrl: String): Boolean {
        val lower = baseUrl.lowercase()
        return lower.contains("audius") || lower.contains("discoveryprovider") || lower.contains("cultur3stake")
    }

    private fun resolveCandidateNodes(instances: List<ApiInstance>): List<Pair<String, String>> {
        val configured = instances
            .filter { it.isEnabled && isAudiusNode(it.baseUrl) }
            .map { it.name to it.baseUrl.trim().trimEnd('/') }
        if (configured.isNotEmpty()) return configured
        return defaultNodes.mapIndexed { idx, url ->
            (if (idx == 0) "Audius Global" else "Audius Node $idx") to url
        }
    }

    /**
     * Queries https://api.audius.co to retrieve live, healthy community discovery nodes.
     */
    suspend fun fetchLiveDiscoveryNodes(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val json = executeJsonGet("https://api.audius.co") ?: return@withContext emptyList()
        val data = json.optJSONArray("data") ?: return@withContext emptyList()
        val nodes = mutableListOf<Pair<String, String>>()
        for (i in 0 until minOf(data.length(), 6)) {
            val url = data.optString(i).trim().trimEnd('/')
            if (url.startsWith("https://")) {
                val host = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault(url)
                val label = "Audius · ${host.substringBefore('.').take(16)}"
                nodes.add(label to url)
            }
        }
        nodes
    }

    suspend fun fetchExploreFeed(
        instances: List<ApiInstance>,
        genreLabel: String = "All"
    ): ExploreFeed = withContext(Dispatchers.IO) {
        val nodes = resolveCandidateNodes(instances)
        val genreParam = mapGenreToAudiusParam(genreLabel)

        for ((nodeName, base) in nodes) {
            val tracksUrl = buildString {
                append("$base/v1/tracks/trending?limit=25&app_name=$appName")
                if (genreParam != null) {
                    append("&genre=")
                    append(URLEncoder.encode(genreParam, "UTF-8"))
                }
            }
            val tracksJson = executeJsonGet(tracksUrl) ?: continue
            val tracks = parseTracks(tracksJson.optJSONArray("data"), base)
            if (tracks.isEmpty()) continue

            val playlistsJson = executeJsonGet("$base/v1/playlists/trending?limit=12&app_name=$appName")
            val albums = parsePlaylistsAsAlbums(playlistsJson?.optJSONArray("data"), base)

            // Extract unique artists with avatars from trending tracks
            val artists = extractArtistsFromTracksJson(tracksJson.optJSONArray("data"))

            return@withContext ExploreFeed(
                trendingTracks = tracks,
                featuredAlbums = albums,
                topArtists = artists,
                sourceNote = "Full Audio · $nodeName"
            )
        }
        ExploreFeed(sourceNote = "Offline")
    }

    suspend fun search(
        instances: List<ApiInstance>,
        query: String
    ): SearchResults? = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext null
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val nodes = resolveCandidateNodes(instances)

        for ((nodeName, base) in nodes) {
            val tracksJson = executeJsonGet("$base/v1/tracks/search?query=$encoded&limit=25&app_name=$appName")
                ?: continue
            val tracks = parseTracks(tracksJson.optJSONArray("data"), base)
            val playlistsJson = executeJsonGet("$base/v1/playlists/search?query=$encoded&limit=10&app_name=$appName")
            val albums = parsePlaylistsAsAlbums(playlistsJson?.optJSONArray("data"), base)
            val usersJson = executeJsonGet("$base/v1/users/search?query=$encoded&limit=10&app_name=$appName")
            val artists = parseUsersAsArtists(usersJson?.optJSONArray("data"))

            if (tracks.isNotEmpty() || albums.isNotEmpty() || artists.isNotEmpty()) {
                return@withContext SearchResults(
                    tracks = tracks,
                    albums = albums,
                    artists = artists,
                    activeSourceLabel = "Full Audio · $nodeName"
                )
            }
        }
        null
    }

    suspend fun fetchAlbumOrPlaylist(
        instances: List<ApiInstance>,
        rawId: String
    ): Album? = withContext(Dispatchers.IO) {
        val cleanId = rawId.removePrefix("aud_pl_")
        val nodes = resolveCandidateNodes(instances)

        for ((_, base) in nodes) {
            val metaJson = executeJsonGet("$base/v1/playlists/$cleanId?app_name=$appName")
            val tracksJson = executeJsonGet("$base/v1/playlists/$cleanId/tracks?app_name=$appName")
                ?: continue
            val tracks = parseTracks(tracksJson.optJSONArray("data"), base)
            val metaObj = metaJson?.optJSONArray("data")?.optJSONObject(0)
            val title = metaObj?.optString("playlist_name").orEmpty().ifBlank { "Playlist" }
            val artist = metaObj?.optJSONObject("user")?.optString("name").orEmpty().ifBlank { "Curated" }
            val cover = extractArtworkUrl(metaObj?.optJSONObject("artwork"))
                ?: tracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl

            if (tracks.isNotEmpty() || metaObj != null) {
                return@withContext Album(
                    id = "aud_pl_$cleanId",
                    title = title,
                    artist = artist,
                    coverUrl = cover,
                    trackCount = tracks.size,
                    source = TrackSource.AUDIUS_FULL,
                    tracks = tracks
                )
            }
        }
        null
    }

    suspend fun fetchArtistTopTracks(
        instances: List<ApiInstance>,
        rawArtistId: String
    ): List<Track> = withContext(Dispatchers.IO) {
        val cleanId = rawArtistId.removePrefix("aud_user_")
        val nodes = resolveCandidateNodes(instances)
        for ((_, base) in nodes) {
            val json = executeJsonGet("$base/v1/users/$cleanId/tracks?limit=25&app_name=$appName")
                ?: continue
            val tracks = parseTracks(json.optJSONArray("data"), base)
            if (tracks.isNotEmpty()) return@withContext tracks
        }
        emptyList()
    }

    suspend fun resolveFullStream(
        instances: List<ApiInstance>,
        rawTrackId: String
    ): StreamResolution? = withContext(Dispatchers.IO) {
        val cleanId = rawTrackId.removePrefix("aud_")
        val nodes = resolveCandidateNodes(instances)
        for ((nodeName, base) in nodes) {
            val streamEndpoint = "$base/v1/tracks/$cleanId/stream?app_name=$appName"
            // Verify endpoint responds with redirect/audio (HEAD or ranged GET)
            val ok = verifyStreamReachable(streamEndpoint)
            if (ok) {
                return@withContext StreamResolution(
                    streamUrl = streamEndpoint,
                    mimeType = "audio/mpeg",
                    qualityLabel = "320K FULL",
                    instanceName = nodeName,
                    isPreviewOnly = false
                )
            }
        }
        // Fallback to global gateway directly if custom node probe timed out
        StreamResolution(
            streamUrl = "https://api.audius.co/v1/tracks/$cleanId/stream?app_name=$appName",
            mimeType = "audio/mpeg",
            qualityLabel = "320K FULL",
            instanceName = "Audius Global",
            isPreviewOnly = false
        )
    }

    suspend fun findMatchingFullStream(
        instances: List<ApiInstance>,
        title: String,
        artist: String
    ): StreamResolution? = withContext(Dispatchers.IO) {
        val cleanTitle = title.substringBefore(" (feat.").substringBefore(" [").trim()
        val encoded = URLEncoder.encode("$cleanTitle $artist".trim(), "UTF-8")
        val nodes = resolveCandidateNodes(instances)
        for ((nodeName, base) in nodes) {
            val json = executeJsonGet("$base/v1/tracks/search?query=$encoded&limit=5&app_name=$appName")
                ?: continue
            val tracks = parseTracks(json.optJSONArray("data"), base)
            val match = tracks.firstOrNull { candidate ->
                candidate.durationSeconds >= 60 && (
                    candidate.title.contains(cleanTitle, ignoreCase = true) ||
                        cleanTitle.contains(candidate.title, ignoreCase = true)
                    )
            } ?: tracks.firstOrNull { it.durationSeconds >= 60 }
            if (match != null) {
                val cleanId = match.id.removePrefix("aud_")
                return@withContext StreamResolution(
                    streamUrl = "$base/v1/tracks/$cleanId/stream?app_name=$appName",
                    mimeType = "audio/mpeg",
                    qualityLabel = "320K FULL",
                    instanceName = nodeName,
                    isPreviewOnly = false
                )
            }
        }
        null
    }

    private fun verifyStreamReachable(url: String): Boolean {
        val req = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-1")
            .header("User-Agent", "MonochromeAndroid/1.0")
            .get()
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                resp.isSuccessful || resp.code == 206 || resp.code in 300..399
            }
        }.getOrDefault(false)
    }

    private fun executeJsonGet(url: String): JSONObject? {
        return runCatching {
            httpClient.newCall(buildRequest(url)).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string()?.trim() ?: return@use null
                if (body.startsWith("{")) JSONObject(body) else null
            }
        }.getOrNull()
    }

    private fun parseTracks(arr: JSONArray?, baseUrl: String): List<Track> {
        if (arr == null) return emptyList()
        val list = mutableListOf<Track>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { continue }
            val title = obj.optString("title").ifBlank { continue }
            val duration = obj.optInt("duration", 0)
            if (duration <= 0) continue
            val isStreamable = if (obj.has("is_streamable")) obj.optBoolean("is_streamable", true) else true
            if (!isStreamable) continue

            val userObj = obj.optJSONObject("user")
            val artistName = userObj?.optString("name").orEmpty().ifBlank { "Independent Artist" }
            val artistId = userObj?.optString("id").orEmpty()
            val genre = obj.optString("genre").orEmpty()
            val coverUrl = extractArtworkUrl(obj.optJSONObject("artwork"))
                ?: extractArtworkUrl(userObj?.optJSONObject("profile_picture"))

            list.add(
                Track(
                    id = "aud_$id",
                    title = title,
                    artist = artistName,
                    artistId = if (artistId.isNotBlank()) "aud_user_$artistId" else "",
                    album = genre.ifBlank { "Single" },
                    durationSeconds = duration,
                    coverUrl = coverUrl,
                    streamUrl = "$baseUrl/v1/tracks/$id/stream?app_name=$appName",
                    audioQualityLabel = "320K FULL",
                    source = TrackSource.AUDIUS_FULL,
                    isExplicit = false
                )
            )
        }
        return list
    }

    private fun parsePlaylistsAsAlbums(arr: JSONArray?, baseUrl: String): List<Album> {
        if (arr == null) return emptyList()
        val albums = mutableListOf<Album>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { continue }
            val name = obj.optString("playlist_name").ifBlank { continue }
            val userObj = obj.optJSONObject("user")
            val artistName = userObj?.optString("name").orEmpty().ifBlank { "Curated" }
            val coverUrl = extractArtworkUrl(obj.optJSONObject("artwork"))
                ?: extractArtworkUrl(userObj?.optJSONObject("profile_picture"))
            val embeddedTracks = parseTracks(obj.optJSONArray("tracks"), baseUrl)
            val count = obj.optInt("track_count", embeddedTracks.size)

            albums.add(
                Album(
                    id = "aud_pl_$id",
                    title = name,
                    artist = artistName,
                    artistId = userObj?.optString("id")?.takeIf { it.isNotBlank() }?.let { "aud_user_$it" }.orEmpty(),
                    coverUrl = coverUrl,
                    trackCount = count,
                    source = TrackSource.AUDIUS_FULL,
                    tracks = embeddedTracks
                )
            )
        }
        return albums
    }

    private fun parseUsersAsArtists(arr: JSONArray?): List<Artist> {
        if (arr == null) return emptyList()
        val artists = mutableListOf<Artist>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { continue }
            val name = obj.optString("name").ifBlank { continue }
            val pic = extractArtworkUrl(obj.optJSONObject("profile_picture"))
            artists.add(
                Artist(
                    id = "aud_user_$id",
                    name = name,
                    pictureUrl = pic,
                    fanCount = obj.optLong("follower_count", 0L),
                    source = TrackSource.AUDIUS_FULL
                )
            )
        }
        return artists
    }

    private fun extractArtistsFromTracksJson(arr: JSONArray?): List<Artist> {
        if (arr == null) return emptyList()
        val seen = HashSet<String>()
        val artists = mutableListOf<Artist>()
        for (i in 0 until arr.length()) {
            val userObj = arr.optJSONObject(i)?.optJSONObject("user") ?: continue
            val id = userObj.optString("id").ifBlank { continue }
            if (!seen.add(id)) continue
            val name = userObj.optString("name").ifBlank { continue }
            val pic = extractArtworkUrl(userObj.optJSONObject("profile_picture"))
            artists.add(
                Artist(
                    id = "aud_user_$id",
                    name = name,
                    pictureUrl = pic,
                    fanCount = userObj.optLong("follower_count", 0L),
                    source = TrackSource.AUDIUS_FULL
                )
            )
            if (artists.size >= 12) break
        }
        return artists
    }

    private fun extractArtworkUrl(artworkObj: JSONObject?): String? {
        if (artworkObj == null) return null
        return artworkObj.optString("480x480")
            .ifBlank { artworkObj.optString("1000x1000") }
            .ifBlank { artworkObj.optString("150x150") }
            .takeIf { it.startsWith("http") }
    }

    private fun mapGenreToAudiusParam(label: String): String? = when (label) {
        "All" -> null
        "Pop" -> "Pop"
        "Hip-Hop" -> "Hip-Hop/Rap"
        "Rock" -> "Rock"
        "Electronic" -> "Electronic"
        "Jazz" -> "Jazz"
        "R&B" -> "R&B/Soul"
        "Classical" -> "Classical"
        "Indie" -> "Alternative"
        else -> null
    }
}
