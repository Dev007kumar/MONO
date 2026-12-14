package com.example.data.remote

import android.util.Base64
import com.example.model.Album
import com.example.model.ApiInstance
import com.example.model.Artist
import com.example.model.AudioQuality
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

class MonochromeHiFiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val userAgent = "MonochromeAndroid/1.0 (https://github.com/monochrome-music/monochrome)"

    suspend fun pingInstance(baseUrl: String): Pair<Boolean, Int?> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) return@withContext false to null
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url("$cleanBase/search/?s=daft")
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .get()
            .build()
        runCatching {
            httpClient.newCall(request).execute().use { response ->
                val elapsed = (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
                val body = response.body?.string().orEmpty().trim()
                val isJson = body.startsWith("{") || body.startsWith("[")
                if (response.isSuccessful && isJson) {
                    true to elapsed
                } else {
                    false to null
                }
            }
        }.getOrElse { false to null }
    }

    suspend fun search(
        instances: List<ApiInstance>,
        query: String,
        autoFailover: Boolean
    ): SearchResults? = withContext(Dispatchers.IO) {
        val enabled = instances.filter { it.isEnabled }
        if (enabled.isEmpty()) return@withContext null
        val candidates = if (autoFailover) enabled else enabled.take(1)
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")

        for (instance in candidates) {
            val base = instance.baseUrl.trim().trimEnd('/')
            val tracksJson = executeJsonGet("$base/search/?s=$encoded") ?: continue
            val tracks = parseTracksFromSearch(tracksJson)
            if (tracks.isNotEmpty()) {
                val albumsJson = executeJsonGet("$base/search/?al=$encoded")
                val albums = albumsJson?.let { parseAlbumsFromSearch(it) }.orEmpty()
                val artistsJson = executeJsonGet("$base/search/?a=$encoded")
                val artists = artistsJson?.let { parseArtistsFromSearch(it) }.orEmpty()
                return@withContext SearchResults(
                    tracks = tracks,
                    albums = albums,
                    artists = artists,
                    activeSourceLabel = "HiFi · ${instance.name}"
                )
            }
        }
        null
    }

    suspend fun findFirstTrackId(
        instances: List<ApiInstance>,
        title: String,
        artist: String,
        autoFailover: Boolean
    ): String? = withContext(Dispatchers.IO) {
        val enabled = instances.filter { it.isEnabled }
        if (enabled.isEmpty()) return@withContext null
        val candidates = if (autoFailover) enabled else enabled.take(1)
        val query = URLEncoder.encode("$title $artist".trim(), "UTF-8")

        for (instance in candidates) {
            val base = instance.baseUrl.trim().trimEnd('/')
            val json = executeJsonGet("$base/search/?s=$query") ?: continue
            val tracks = parseTracksFromSearch(json)
            val bestMatch = tracks.firstOrNull { candidate ->
                candidate.title.contains(title, ignoreCase = true) ||
                    title.contains(candidate.title, ignoreCase = true)
            } ?: tracks.firstOrNull()
            if (bestMatch != null) {
                return@withContext bestMatch.id.removePrefix("hifi_")
            }
        }
        null
    }

    suspend fun resolveTrackStream(
        instances: List<ApiInstance>,
        rawTrackId: String,
        quality: AudioQuality,
        autoFailover: Boolean
    ): StreamResolution? = withContext(Dispatchers.IO) {
        val enabled = instances.filter { it.isEnabled }
        if (enabled.isEmpty()) return@withContext null
        val candidates = if (autoFailover) enabled else enabled.take(1)
        val cleanId = rawTrackId.removePrefix("hifi_")

        for (instance in candidates) {
            val base = instance.baseUrl.trim().trimEnd('/')
            val json = executeJsonGet("$base/track/?id=$cleanId&quality=${quality.apiValue}")
                ?: continue
            val resolution = parseStreamManifest(json, instance.name, quality)
            if (resolution != null && resolution.streamUrl.startsWith("http")) {
                return@withContext resolution
            }
        }
        null
    }

    suspend fun fetchAlbum(
        instances: List<ApiInstance>,
        rawAlbumId: String,
        autoFailover: Boolean
    ): Album? = withContext(Dispatchers.IO) {
        val enabled = instances.filter { it.isEnabled }
        if (enabled.isEmpty()) return@withContext null
        val candidates = if (autoFailover) enabled else enabled.take(1)
        val cleanId = rawAlbumId.removePrefix("hifi_album_")

        for (instance in candidates) {
            val base = instance.baseUrl.trim().trimEnd('/')
            val json = executeJsonGet("$base/album/?id=$cleanId") ?: continue
            val album = parseAlbumDetail(json)
            if (album != null) return@withContext album
        }
        null
    }

    private fun executeJsonGet(url: String): JSONObject? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string()?.trim() ?: return@use null
                if (raw.startsWith("{")) {
                    JSONObject(raw)
                } else if (raw.startsWith("[")) {
                    JSONObject().put("items", JSONArray(raw))
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun parseStreamManifest(
        root: JSONObject,
        instanceName: String,
        requestedQuality: AudioQuality
    ): StreamResolution? {
        val dataObj = root.optJSONObject("data") ?: root

        // Direct URL format used by some v1 HiFi proxies
        val directUrl = dataObj.optString("OriginalTrackUrl")
            .ifBlank { dataObj.optString("originalTrackUrl") }
            .ifBlank { dataObj.optString("url") }
        if (directUrl.startsWith("http")) {
            return StreamResolution(
                streamUrl = directUrl,
                qualityLabel = dataObj.optString("audioQuality").ifBlank { requestedQuality.shortBadge },
                bitDepth = dataObj.optInt("bitDepth").takeIf { it > 0 },
                sampleRate = dataObj.optInt("sampleRate").takeIf { it > 0 },
                instanceName = instanceName
            )
        }

        // Standard v2 Tidal BTS Base64 JSON manifest
        val manifestB64 = dataObj.optString("manifest")
        if (manifestB64.isNotBlank()) {
            val decoded = runCatching {
                String(Base64.decode(manifestB64, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull() ?: return null

            val trimmed = decoded.trim()
            if (trimmed.startsWith("{")) {
                val manifestJson = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
                val urls = manifestJson.optJSONArray("urls")
                val firstUrl = urls?.optString(0).orEmpty()
                if (firstUrl.startsWith("http")) {
                    val mime = manifestJson.optString("mimeType").ifBlank { null }
                    val qualityStr = dataObj.optString("audioQuality").ifBlank { requestedQuality.apiValue }
                    return StreamResolution(
                        streamUrl = firstUrl,
                        mimeType = mime,
                        qualityLabel = mapQualityBadge(qualityStr),
                        bitDepth = dataObj.optInt("bitDepth").takeIf { it > 0 },
                        sampleRate = dataObj.optInt("sampleRate").takeIf { it > 0 },
                        instanceName = instanceName
                    )
                }
            }
        }
        return null
    }

    private fun parseTracksFromSearch(root: JSONObject): List<Track> {
        val dataObj = root.optJSONObject("data") ?: root
        val items = dataObj.optJSONArray("items")
            ?: dataObj.optJSONObject("tracks")?.optJSONArray("items")
            ?: root.optJSONArray("items")
            ?: return emptyList()

        val result = mutableListOf<Track>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val trackObj = item.optJSONObject("item") ?: item
            val id = trackObj.optString("id").ifBlank { trackObj.optLong("id", 0L).takeIf { it > 0 }?.toString() }
                ?: continue
            val title = trackObj.optString("title").ifBlank { continue }
            val artistObj = trackObj.optJSONObject("artist")
                ?: trackObj.optJSONArray("artists")?.optJSONObject(0)
            val artistName = artistObj?.optString("name")?.ifBlank { "Unknown Artist" } ?: "Unknown Artist"
            val artistId = artistObj?.optString("id").orEmpty()
            val albumObj = trackObj.optJSONObject("album")
            val albumTitle = albumObj?.optString("title").orEmpty()
            val albumId = albumObj?.optString("id").orEmpty()
            val coverUuid = albumObj?.optString("cover").orEmpty()
            val audioQuality = trackObj.optString("audioQuality").ifBlank { "LOSSLESS" }

            result.add(
                Track(
                    id = "hifi_$id",
                    title = title,
                    artist = artistName,
                    artistId = if (artistId.isNotBlank()) "hifi_artist_$artistId" else "",
                    album = albumTitle,
                    albumId = if (albumId.isNotBlank()) "hifi_album_$albumId" else "",
                    durationSeconds = trackObj.optInt("duration", 0),
                    coverUrl = buildTidalImageUrl(coverUuid, "640x640"),
                    audioQualityLabel = mapQualityBadge(audioQuality),
                    bitDepth = if (audioQuality.contains("HI_RES", true)) 24 else 16,
                    sampleRate = if (audioQuality.contains("HI_RES", true)) 96000 else 44100,
                    source = TrackSource.HIFI_API,
                    isExplicit = trackObj.optBoolean("explicit", false)
                )
            )
        }
        return result
    }

    private fun parseAlbumsFromSearch(root: JSONObject): List<Album> {
        val dataObj = root.optJSONObject("data") ?: root
        val items = dataObj.optJSONObject("albums")?.optJSONArray("items")
            ?: dataObj.optJSONArray("items")
            ?: return emptyList()
        val result = mutableListOf<Album>()
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { continue }
            val title = obj.optString("title").ifBlank { continue }
            val artistObj = obj.optJSONObject("artist")
                ?: obj.optJSONArray("artists")?.optJSONObject(0)
            val coverUuid = obj.optString("cover")
            result.add(
                Album(
                    id = "hifi_album_$id",
                    title = title,
                    artist = artistObj?.optString("name").orEmpty().ifBlank { "Various Artists" },
                    artistId = artistObj?.optString("id").orEmpty(),
                    coverUrl = buildTidalImageUrl(coverUuid, "640x640"),
                    releaseYear = obj.optString("releaseDate").take(4),
                    trackCount = obj.optInt("numberOfTracks", 0),
                    source = TrackSource.HIFI_API
                )
            )
        }
        return result
    }

    private fun parseArtistsFromSearch(root: JSONObject): List<Artist> {
        val dataObj = root.optJSONObject("data") ?: root
        val items = dataObj.optJSONObject("artists")?.optJSONArray("items")
            ?: dataObj.optJSONArray("items")
            ?: return emptyList()
        val result = mutableListOf<Artist>()
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { continue }
            val name = obj.optString("name").ifBlank { continue }
            val picUuid = obj.optString("picture")
            result.add(
                Artist(
                    id = "hifi_artist_$id",
                    name = name,
                    pictureUrl = buildTidalImageUrl(picUuid, "320x320"),
                    source = TrackSource.HIFI_API
                )
            )
        }
        return result
    }

    private fun parseAlbumDetail(root: JSONObject): Album? {
        val dataObj = root.optJSONObject("data") ?: root
        val albumObj = dataObj.optJSONObject("album") ?: dataObj
        val id = albumObj.optString("id").ifBlank { return null }
        val title = albumObj.optString("title").ifBlank { return null }
        val artistName = albumObj.optJSONObject("artist")?.optString("name")
            ?: albumObj.optJSONArray("artists")?.optJSONObject(0)?.optString("name")
            ?: "Unknown Artist"
        val coverUrl = buildTidalImageUrl(albumObj.optString("cover"), "640x640")
        val tracks = parseTracksFromSearch(dataObj).map {
            if (it.coverUrl == null) it.copy(coverUrl = coverUrl, album = title) else it
        }
        return Album(
            id = "hifi_album_$id",
            title = title,
            artist = artistName,
            coverUrl = coverUrl,
            releaseYear = albumObj.optString("releaseDate").take(4),
            trackCount = tracks.size.takeIf { it > 0 } ?: albumObj.optInt("numberOfTracks", 0),
            source = TrackSource.HIFI_API,
            tracks = tracks
        )
    }

    private fun buildTidalImageUrl(uuid: String?, size: String): String? {
        if (uuid.isNullOrBlank()) return null
        if (uuid.startsWith("http")) return uuid
        val path = uuid.replace('-', '/')
        return "https://resources.tidal.com/images/$path/$size.jpg"
    }

    private fun mapQualityBadge(apiQuality: String): String = when {
        apiQuality.contains("HI_RES", ignoreCase = true) -> "HI-RES FLAC"
        apiQuality.contains("LOSSLESS", ignoreCase = true) -> "FLAC"
        apiQuality.contains("HIGH", ignoreCase = true) -> "320K AAC"
        apiQuality.contains("LOW", ignoreCase = true) -> "96K AAC"
        else -> "FLAC"
    }
}
