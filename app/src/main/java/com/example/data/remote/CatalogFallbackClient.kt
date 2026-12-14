package com.example.data.remote

import com.example.model.Album
import com.example.model.Artist
import com.example.model.ExploreFeed
import com.example.model.SearchResults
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
 * Open public catalog client (Deezer Public REST API) used for live Explore charts,
 * genre discovery, rich album/artist metadata, and seamless fallback audio streaming
 * whenever community HiFi proxy instances are offline or rate-limited.
 */
class CatalogFallbackClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
) {
    private val baseUrl = "https://api.deezer.com"

    suspend fun fetchExploreFeed(genreId: Int = 0): ExploreFeed = withContext(Dispatchers.IO) {
        val chartJson = executeGet("$baseUrl/chart/$genreId?limit=20")
            ?: return@withContext ExploreFeed(sourceNote = "Offline")

        val tracks = parseTrackArray(chartJson.optJSONObject("tracks")?.optJSONArray("data"))
        val albums = parseAlbumArray(chartJson.optJSONObject("albums")?.optJSONArray("data"))
        val artists = parseArtistArray(chartJson.optJSONObject("artists")?.optJSONArray("data"))

        ExploreFeed(
            trendingTracks = tracks,
            featuredAlbums = albums,
            topArtists = artists,
            sourceNote = "Live Global Chart"
        )
    }

    suspend fun search(query: String): SearchResults = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val tracksJson = executeGet("$baseUrl/search/track?q=$encoded&limit=25")
        val albumsJson = executeGet("$baseUrl/search/album?q=$encoded&limit=12")
        val artistsJson = executeGet("$baseUrl/search/artist?q=$encoded&limit=10")

        SearchResults(
            tracks = parseTrackArray(tracksJson?.optJSONArray("data")),
            albums = parseAlbumArray(albumsJson?.optJSONArray("data")),
            artists = parseArtistArray(artistsJson?.optJSONArray("data")),
            activeSourceLabel = "Catalog Mirror"
        )
    }

    suspend fun fetchAlbum(rawAlbumId: String): Album? = withContext(Dispatchers.IO) {
        val cleanId = rawAlbumId.removePrefix("dz_album_")
        val obj = executeGet("$baseUrl/album/$cleanId") ?: return@withContext null
        val id = obj.optLong("id", 0L).takeIf { it > 0 }?.toString() ?: return@withContext null
        val title = obj.optString("title").ifBlank { return@withContext null }
        val artistObj = obj.optJSONObject("artist")
        val artistName = artistObj?.optString("name").orEmpty().ifBlank { "Unknown Artist" }
        val coverUrl = obj.optString("cover_xl")
            .ifBlank { obj.optString("cover_big") }
            .ifBlank { obj.optString("cover_medium") }
            .ifBlank { null }

        val rawTracks = obj.optJSONObject("tracks")?.optJSONArray("data")
        val tracks = parseTrackArray(rawTracks, fallbackAlbumTitle = title, fallbackAlbumId = "dz_album_$id", fallbackCover = coverUrl)

        Album(
            id = "dz_album_$id",
            title = title,
            artist = artistName,
            artistId = artistObj?.optLong("id", 0L)?.takeIf { it > 0 }?.let { "dz_artist_$it" }.orEmpty(),
            coverUrl = coverUrl,
            releaseYear = obj.optString("release_date").take(4),
            trackCount = tracks.size.takeIf { it > 0 } ?: obj.optInt("nb_tracks", 0),
            source = TrackSource.DEEZER_CATALOG,
            tracks = tracks
        )
    }

    suspend fun fetchArtistTopTracks(rawArtistId: String): List<Track> = withContext(Dispatchers.IO) {
        val cleanId = rawArtistId.removePrefix("dz_artist_")
        val obj = executeGet("$baseUrl/artist/$cleanId/top?limit=25") ?: return@withContext emptyList()
        parseTrackArray(obj.optJSONArray("data"))
    }

    suspend fun resolveFreshStreamUrl(rawTrackId: String): String? = withContext(Dispatchers.IO) {
        val cleanId = rawTrackId.removePrefix("dz_")
        val obj = executeGet("$baseUrl/track/$cleanId") ?: return@withContext null
        obj.optString("preview").takeIf { it.startsWith("http") }
    }

    suspend fun findMatchingStreamUrl(title: String, artist: String): String? = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode("$title $artist".trim(), "UTF-8")
        val obj = executeGet("$baseUrl/search/track?q=$encoded&limit=3") ?: return@withContext null
        val arr = obj.optJSONArray("data") ?: return@withContext null
        for (i in 0 until arr.length()) {
            val preview = arr.optJSONObject(i)?.optString("preview").orEmpty()
            if (preview.startsWith("http")) return@withContext preview
        }
        null
    }

    private fun executeGet(url: String): JSONObject? {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string()?.trim() ?: return@use null
                if (body.startsWith("{")) JSONObject(body) else null
            }
        }.getOrNull()
    }

    private fun parseTrackArray(
        arr: JSONArray?,
        fallbackAlbumTitle: String = "",
        fallbackAlbumId: String = "",
        fallbackCover: String? = null
    ): List<Track> {
        if (arr == null) return emptyList()
        val tracks = mutableListOf<Track>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optLong("id", 0L).takeIf { it > 0 }?.toString() ?: continue
            val title = obj.optString("title").ifBlank { continue }
            val artistObj = obj.optJSONObject("artist")
            val artistName = artistObj?.optString("name").orEmpty().ifBlank { "Unknown Artist" }
            val artistId = artistObj?.optLong("id", 0L)?.takeIf { it > 0 }?.let { "dz_artist_$it" }.orEmpty()
            val albumObj = obj.optJSONObject("album")
            val albumTitle = albumObj?.optString("title").orEmpty().ifBlank { fallbackAlbumTitle }
            val albumId = albumObj?.optLong("id", 0L)?.takeIf { it > 0 }?.let { "dz_album_$it" }
                ?: fallbackAlbumId
            val coverUrl = albumObj?.optString("cover_xl")
                ?.ifBlank { albumObj.optString("cover_big") }
                ?.ifBlank { albumObj.optString("cover_medium") }
                ?.ifBlank { null }
                ?: fallbackCover
            val previewUrl = obj.optString("preview").takeIf { it.startsWith("http") }

            tracks.add(
                Track(
                    id = "dz_$id",
                    title = title,
                    artist = artistName,
                    artistId = artistId,
                    album = albumTitle,
                    albumId = albumId,
                    durationSeconds = obj.optInt("duration", 0),
                    coverUrl = coverUrl,
                    streamUrl = previewUrl,
                    audioQualityLabel = "HI-FI READY",
                    source = TrackSource.DEEZER_CATALOG,
                    isExplicit = obj.optBoolean("explicit_lyrics", false)
                )
            )
        }
        return tracks
    }

    private fun parseAlbumArray(arr: JSONArray?): List<Album> {
        if (arr == null) return emptyList()
        val albums = mutableListOf<Album>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optLong("id", 0L).takeIf { it > 0 }?.toString() ?: continue
            val title = obj.optString("title").ifBlank { continue }
            val artistObj = obj.optJSONObject("artist")
            val coverUrl = obj.optString("cover_xl")
                .ifBlank { obj.optString("cover_big") }
                .ifBlank { obj.optString("cover_medium") }
                .ifBlank { null }
            albums.add(
                Album(
                    id = "dz_album_$id",
                    title = title,
                    artist = artistObj?.optString("name").orEmpty().ifBlank { "Various Artists" },
                    artistId = artistObj?.optLong("id", 0L)?.takeIf { it > 0 }?.let { "dz_artist_$it" }.orEmpty(),
                    coverUrl = coverUrl,
                    releaseYear = obj.optString("release_date").take(4),
                    trackCount = obj.optInt("nb_tracks", 0),
                    source = TrackSource.DEEZER_CATALOG
                )
            )
        }
        return albums
    }

    private fun parseArtistArray(arr: JSONArray?): List<Artist> {
        if (arr == null) return emptyList()
        val artists = mutableListOf<Artist>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optLong("id", 0L).takeIf { it > 0 }?.toString() ?: continue
            val name = obj.optString("name").ifBlank { continue }
            val picUrl = obj.optString("picture_xl")
                .ifBlank { obj.optString("picture_big") }
                .ifBlank { obj.optString("picture_medium") }
                .ifBlank { null }
            artists.add(
                Artist(
                    id = "dz_artist_$id",
                    name = name,
                    pictureUrl = picUrl,
                    fanCount = obj.optLong("nb_fan", 0L),
                    source = TrackSource.DEEZER_CATALOG
                )
            )
        }
        return artists
    }
}
