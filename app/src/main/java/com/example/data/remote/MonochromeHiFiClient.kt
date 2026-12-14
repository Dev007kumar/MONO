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

data class InstancePingResult(
    val isOnline: Boolean,
    val latencyMs: Int? = null,
    val errorReason: String? = null
)

class MonochromeHiFiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val browserUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val originHeader = "https://monochrome.tf"

    private fun buildApiRequest(url: String): Request = Request.Builder()
        .url(url)
        .header("User-Agent", browserUserAgent)
        .header("Accept", "application/json, text/plain, */*")
        .header("Origin", originHeader)
        .header("Referer", "$originHeader/")
        .get()
        .build()

    suspend fun pingInstance(baseUrl: String): InstancePingResult = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isBlank()) {
            return@withContext InstancePingResult(false, null, "Empty URL")
        }

        val isAudius = cleanBase.lowercase().let {
            it.contains("audius") || it.contains("discoveryprovider") || it.contains("cultur3stake")
        }

        // Probe the exact protocol endpoint for Audius vs Monochrome HiFi instances
        val probeUrls = if (isAudius) {
            listOf("$cleanBase/v1/tracks/trending?limit=1&app_name=Monochrome", "$cleanBase/")
        } else {
            listOf("$cleanBase/search/?s=test", "$cleanBase/")
        }
        var lastError = "Unreachable"

        for (probeUrl in probeUrls) {
            val start = System.currentTimeMillis()
            val result = runCatching {
                httpClient.newCall(buildApiRequest(probeUrl)).execute().use { response ->
                    val elapsed = (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
                    val code = response.code
                    val body = response.body?.string().orEmpty().trim()
                    val isJson = body.startsWith("{") || body.startsWith("[")
                    when {
                        response.isSuccessful && isJson -> {
                            InstancePingResult(true, elapsed, null)
                        }
                        code == 403 || code == 401 -> {
                            InstancePingResult(false, null, "HTTP $code (Blocked)")
                        }
                        code == 429 -> {
                            InstancePingResult(false, null, "HTTP 429 (Rate Limited)")
                        }
                        response.isSuccessful && body.contains("<html", ignoreCase = true) -> {
                            InstancePingResult(false, null, "HTML/Cloudflare Page")
                        }
                        else -> {
                            InstancePingResult(false, null, "HTTP $code")
                        }
                    }
                }
            }.getOrElse { ex ->
                val msg = when (ex) {
                    is java.net.UnknownHostException -> "DNS Not Found"
                    is java.net.SocketTimeoutException -> "Timed Out"
                    is javax.net.ssl.SSLException -> "SSL Error"
                    is java.net.ConnectException -> "Connection Refused"
                    else -> ex.javaClass.simpleName.take(18)
                }
                InstancePingResult(false, null, msg)
            }

            if (result.isOnline) return@withContext result
            lastError = result.errorReason ?: lastError
            // Don't retry second probe if host DNS doesn't exist or timed out
            if (lastError == "DNS Not Found" || lastError == "Timed Out" || lastError == "Connection Refused") {
                break
            }
        }
        InstancePingResult(false, null, lastError)
    }

    suspend fun pingCoreUrl(url: String): InstancePingResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", browserUserAgent)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { response ->
                val elapsed = (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
                if (response.isSuccessful) {
                    InstancePingResult(true, elapsed, null)
                } else {
                    InstancePingResult(false, null, "HTTP ${response.code}")
                }
            }
        }.getOrElse { ex ->
            val reason = when (ex) {
                is java.net.UnknownHostException -> "Offline / DNS"
                is java.net.SocketTimeoutException -> "Timed Out"
                else -> "Error"
            }
            InstancePingResult(false, null, reason)
        }
    }

    /**
     * Fetches the latest community HiFi API URLs directly from the monochrome-music/monochrome
     * GitHub repository (public/instances.json and INSTANCES.md).
     */
    suspend fun fetchCommunityInstancesFromGitHub(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val discovered = linkedMapOf<String, String>()
        val urlRegex = Regex("""https?://[a-zA-Z0-9.-]+(?::\d+)?(?:/[a-zA-Z0-9._~/-]*)?""")
        val ignoredHosts = setOf(
            "github.com", "raw.githubusercontent.com", "avatars.githubusercontent.com",
            "monochrome.st", "monochrome.tf", "discord.gg", "discord.com",
            "t.me", "ko-fi.com", "lrclib.net", "tidal.com", "qobuz.com",
            "statuspage.io", "shields.io", "img.shields.io"
        )

        val candidateSources = listOf(
            "https://raw.githubusercontent.com/monochrome-music/monochrome/main/public/instances.json",
            "https://raw.githubusercontent.com/monochrome-music/monochrome/main/instances.json",
            "https://raw.githubusercontent.com/monochrome-music/monochrome/main/INSTANCES.md"
        )

        for (sourceUrl in candidateSources) {
            runCatching {
                val req = Request.Builder()
                    .url(sourceUrl)
                    .header("User-Agent", browserUserAgent)
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@use

                    // Parse JSON arrays/objects if JSON
                    if (body.trimStart().startsWith("{") || body.trimStart().startsWith("[")) {
                        extractUrlsFromText(body, urlRegex, ignoredHosts, discovered)
                    } else {
                        extractUrlsFromText(body, urlRegex, ignoredHosts, discovered)
                    }
                }
            }
        }
        discovered.entries.map { (url, label) -> label to url }
    }

    private fun extractUrlsFromText(
        text: String,
        urlRegex: Regex,
        ignoredHosts: Set<String>,
        out: MutableMap<String, String>
    ) {
        urlRegex.findAll(text).forEach { match ->
            val clean = match.value.trimEnd('/', ')', ']', ',', '"', '\'', '.', '`')
            val host = runCatching { java.net.URI(clean).host?.lowercase() }.getOrNull() ?: return@forEach
            if (host.isBlank() || ignoredHosts.any { host == it || host.endsWith(".$it") }) return@forEach
            if (clean.endsWith(".png") || clean.endsWith(".svg") || clean.endsWith(".jpg") || clean.endsWith(".md")) {
                return@forEach
            }
            if (!out.containsKey(clean)) {
                val niceName = host
                    .removePrefix("api.")
                    .split('.')
                    .take(2)
                    .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
                out[clean] = niceName
            }
        }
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

        val format = when (quality.apiValue) {
            "HI_RES_LOSSLESS" -> "FLAC_HIRES"
            "LOSSLESS" -> "FLAC"
            "HIGH" -> "AACLC"
            "LOW" -> "HEAACV1"
            else -> "FLAC"
        }

        for (instance in candidates) {
            val base = instance.baseUrl.trim().trimEnd('/')

            // 1) Newer endpoint (what the web app tries first)
            executeJsonGet("$base/trackManifests/?id=$cleanId&quality=${quality.apiValue}&adaptive=false&formats=$format")
                ?.let { parseTrackManifests(it, instance.name, quality) }
                ?.let { return@withContext it }

            // 2) Legacy endpoint
            val json = executeJsonGet("$base/track/?id=$cleanId&quality=${quality.apiValue}") ?: continue
            val resolution = parseStreamManifest(json, instance.name, quality)
            if (resolution != null &&
                (resolution.streamUrl.startsWith("http") || resolution.streamUrl.startsWith("data:"))
            ) {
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
        val request = buildApiRequest(url)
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

    private fun fetchText(url: String): String? {
        val req = Request.Builder().url(url).header("User-Agent", browserUserAgent).get().build()
        return runCatching {
            httpClient.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull()
    }

    private fun parseTrackManifests(
        root: JSONObject,
        instanceName: String,
        quality: AudioQuality
    ): StreamResolution? {
        val raw = root.optJSONObject("data")?.optJSONObject("data")
            ?: root.optJSONObject("data") ?: root
        val uri = raw.optJSONObject("attributes")?.optString("uri").orEmpty()
        if (!uri.startsWith("http")) return null

        val manifest = fetchText(uri) ?: return null
        val trimmed = manifest.trim()
        val hiRes = quality.apiValue == "HI_RES_LOSSLESS"
        val lossless = hiRes || quality.apiValue == "LOSSLESS"
        val bits = if (hiRes) 24 else if (lossless) 16 else null
        val rate = if (hiRes) 96000 else if (lossless) 44100 else null

        if (trimmed.startsWith("{")) {
            val manifestJson = runCatching { JSONObject(trimmed) }.getOrNull()
            val firstUrl = manifestJson?.optJSONArray("urls")?.optString(0).orEmpty()
            if (firstUrl.startsWith("http")) {
                return StreamResolution(
                    streamUrl = firstUrl,
                    mimeType = manifestJson?.optString("mimeType")?.ifBlank { null },
                    qualityLabel = quality.shortBadge,
                    bitDepth = bits,
                    sampleRate = rate,
                    instanceName = instanceName
                )
            }
        }

        if (trimmed.contains("<MPD", ignoreCase = true) || trimmed.startsWith("<")) {
            val hasAbsoluteUrls = trimmed.contains("https://", ignoreCase = true) ||
                trimmed.contains("http://", ignoreCase = true)
            val b64 = Base64.encodeToString(trimmed.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            return StreamResolution(
                streamUrl = if (hasAbsoluteUrls) "data:application/dash+xml;base64,$b64" else uri,
                mimeType = "application/dash+xml",
                qualityLabel = quality.shortBadge,
                bitDepth = bits,
                sampleRate = rate,
                instanceName = instanceName,
                dashManifestXml = if (hasAbsoluteUrls) trimmed else null
            )
        }

        return null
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

        // Standard v2 Tidal BTS Base64 JSON manifest OR DASH XML MPD manifest
        val manifestB64 = dataObj.optString("manifest")
        val manifestMime = dataObj.optString("manifestMimeType")
        if (manifestB64.isNotBlank()) {
            val decoded = runCatching {
                String(Base64.decode(manifestB64, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull() ?: return null

            val trimmed = decoded.trim()
            val qualityStr = dataObj.optString("audioQuality").ifBlank { requestedQuality.apiValue }
            if (trimmed.startsWith("{")) {
                val manifestJson = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
                val urls = manifestJson.optJSONArray("urls")
                val firstUrl = urls?.optString(0).orEmpty()
                if (firstUrl.startsWith("http")) {
                    val mime = manifestJson.optString("mimeType").ifBlank { null }
                    return StreamResolution(
                        streamUrl = firstUrl,
                        mimeType = mime,
                        qualityLabel = mapQualityBadge(qualityStr),
                        bitDepth = dataObj.optInt("bitDepth").takeIf { it > 0 },
                        sampleRate = dataObj.optInt("sampleRate").takeIf { it > 0 },
                        instanceName = instanceName
                    )
                }
            } else if (trimmed.startsWith("<") && (manifestMime.contains("dash", true) || trimmed.contains("<MPD", true))) {
                val cleanB64 = manifestB64.replace("\n", "").replace("\r", "")
                return StreamResolution(
                    streamUrl = "data:application/dash+xml;base64,$cleanB64",
                    mimeType = "application/dash+xml",
                    qualityLabel = mapQualityBadge(qualityStr),
                    bitDepth = dataObj.optInt("bitDepth").takeIf { it > 0 } ?: 24,
                    sampleRate = dataObj.optInt("sampleRate").takeIf { it > 0 } ?: 96000,
                    instanceName = instanceName,
                    dashManifestXml = trimmed
                )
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
