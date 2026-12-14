package com.example.data.remote

import com.example.model.LyricLine
import com.example.model.LyricsResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Connects directly to LRCLIB (https://lrclib.net), the open synchronized lyrics
 * database integrated by monochrome-music/monochrome.
 */
class LrclibClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private val userAgent = "MonochromeAndroid/1.0 (https://github.com/monochrome-music/monochrome)"
    private val lrcLineRegex = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?](.*)""")

    suspend fun fetchLyrics(
        trackTitle: String,
        artistName: String,
        albumName: String = "",
        durationSeconds: Int = 0
    ): LyricsResult? = withContext(Dispatchers.IO) {
        val cleanTitle = trackTitle.substringBefore(" (feat.").substringBefore(" [").trim()
        val encodedTitle = URLEncoder.encode(cleanTitle, "UTF-8")
        val encodedArtist = URLEncoder.encode(artistName.trim(), "UTF-8")

        // 1. Direct match endpoint
        val directUrl = buildString {
            append("https://lrclib.net/api/get?track_name=")
            append(encodedTitle)
            append("&artist_name=")
            append(encodedArtist)
            if (albumName.isNotBlank()) {
                append("&album_name=")
                append(URLEncoder.encode(albumName.trim(), "UTF-8"))
            }
            if (durationSeconds > 0) {
                append("&duration=")
                append(durationSeconds)
            }
        }
        val directObj = executeGetObject(directUrl)
        if (directObj != null) {
            return@withContext parseLyricsObject(directObj)
        }

        // 2. Fuzzy search fallback
        val q = URLEncoder.encode("$cleanTitle $artistName".trim(), "UTF-8")
        val arr = executeGetArray("https://lrclib.net/api/search?q=$q") ?: return@withContext null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val synced = obj.optString("syncedLyrics")
            val plain = obj.optString("plainLyrics")
            if (synced.isNotBlank() || plain.isNotBlank() || obj.optBoolean("instrumental", false)) {
                return@withContext parseLyricsObject(obj)
            }
        }
        null
    }

    private fun parseLyricsObject(obj: JSONObject): LyricsResult {
        val instrumental = obj.optBoolean("instrumental", false)
        val syncedRaw = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        val plainRaw = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        val parsedLines = if (syncedRaw != null) parseLrc(syncedRaw) else emptyList()
        return LyricsResult(
            syncedLines = parsedLines,
            plainLyrics = plainRaw,
            instrumental = instrumental,
            source = "LRCLIB"
        )
    }

    private fun parseLrc(raw: String): List<LyricLine> {
        val lines = mutableListOf<LyricLine>()
        raw.lineSequence().forEach { line ->
            val match = lrcLineRegex.matchEntire(line.trim()) ?: return@forEach
            val mins = match.groupValues[1].toLongOrNull() ?: 0L
            val secs = match.groupValues[2].toLongOrNull() ?: 0L
            val fracStr = match.groupValues[3]
            val millis = when (fracStr.length) {
                1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                3 -> fracStr.toLongOrNull() ?: 0L
                else -> 0L
            }
            val text = match.groupValues[4].trim()
            if (text.isNotEmpty()) {
                lines.add(LyricLine(timeMs = mins * 60_000L + secs * 1000L + millis, text = text))
            }
        }
        return lines.sortedBy { it.timeMs }
    }

    private fun executeGetObject(url: String): JSONObject? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Lrclib-Client", userAgent)
            .get()
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string()?.trim() ?: return@use null
                if (body.startsWith("{")) JSONObject(body) else null
            }
        }.getOrNull()
    }

    private fun executeGetArray(url: String): JSONArray? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Lrclib-Client", userAgent)
            .get()
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string()?.trim() ?: return@use null
                if (body.startsWith("[")) JSONArray(body) else null
            }
        }.getOrNull()
    }
}
