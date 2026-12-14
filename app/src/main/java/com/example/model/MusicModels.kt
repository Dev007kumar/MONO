package com.example.model

enum class AudioQuality(
    val apiValue: String,
    val label: String,
    val shortBadge: String,
    val specDetail: String
) {
    HI_RES_LOSSLESS(
        apiValue = "HI_RES_LOSSLESS",
        label = "Hi-Res Lossless",
        shortBadge = "HI-RES",
        specDetail = "24-bit / up to 192 kHz FLAC"
    ),
    LOSSLESS(
        apiValue = "LOSSLESS",
        label = "Lossless CD",
        shortBadge = "FLAC",
        specDetail = "16-bit / 44.1 kHz FLAC"
    ),
    HIGH(
        apiValue = "HIGH",
        label = "High",
        shortBadge = "320K",
        specDetail = "320 kbps AAC"
    ),
    LOW(
        apiValue = "LOW",
        label = "Data Saver",
        shortBadge = "96K",
        specDetail = "96 kbps AAC"
    );

    companion object {
        fun fromApiValue(value: String?): AudioQuality =
            entries.firstOrNull { it.apiValue == value } ?: LOSSLESS
    }
}

enum class ThemeMode(val label: String) {
    MONOCHROME_DARK("Obsidian Dark"),
    PAPER_LIGHT("Paper Light"),
    SYSTEM("System");

    companion object {
        fun fromName(name: String?): ThemeMode =
            entries.firstOrNull { it.name == name } ?: MONOCHROME_DARK
    }
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE
}

enum class TrackSource {
    AUDIUS_FULL,
    HIFI_API,
    DEEZER_CATALOG,
    LOCAL_FILE
}

enum class InstanceStatus {
    UNTESTED,
    CHECKING,
    ONLINE,
    OFFLINE
}

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String = "",
    val album: String = "",
    val albumId: String = "",
    val durationSeconds: Int = 0,
    val coverUrl: String? = null,
    val streamUrl: String? = null,
    val audioQualityLabel: String = "FLAC",
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val source: TrackSource = TrackSource.HIFI_API,
    val isExplicit: Boolean = false,
    val isFavorite: Boolean = false,
    val isLocal: Boolean = false,
    val localUri: String? = null,
    val lastPlayedAt: Long = 0L
) {
    val formattedDuration: String
        get() = formatDurationSeconds(durationSeconds)

    val technicalBadge: String
        get() = when {
            isLocal -> audioQualityLabel.ifBlank { "LOCAL" }
            bitDepth != null && sampleRate != null -> "${bitDepth}-BIT / ${sampleRate / 1000.0}kHz".replace(".0kHz", "kHz")
            audioQualityLabel.isNotBlank() -> audioQualityLabel
            else -> "AUDIO"
        }
}

data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String = "",
    val coverUrl: String? = null,
    val releaseYear: String = "",
    val trackCount: Int = 0,
    val source: TrackSource = TrackSource.DEEZER_CATALOG,
    val tracks: List<Track> = emptyList()
)

data class Artist(
    val id: String,
    val name: String,
    val pictureUrl: String? = null,
    val fanCount: Long = 0L,
    val source: TrackSource = TrackSource.DEEZER_CATALOG
)

data class Playlist(
    val id: Long = 0L,
    val name: String,
    val description: String = "",
    val trackCount: Int = 0,
    val coverUrl: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class ApiInstance(
    val id: Long = 0L,
    val name: String,
    val baseUrl: String,
    val isEnabled: Boolean = true,
    val isCustom: Boolean = false,
    val latencyMs: Int? = null,
    val status: InstanceStatus = InstanceStatus.UNTESTED,
    val priority: Int = 0,
    val lastError: String? = null
)

data class LyricLine(
    val timeMs: Long,
    val text: String
)

data class LyricsResult(
    val syncedLines: List<LyricLine> = emptyList(),
    val plainLyrics: String? = null,
    val instrumental: Boolean = false,
    val source: String = "LRCLIB"
)

data class StreamResolution(
    val streamUrl: String,
    val mimeType: String? = null,
    val qualityLabel: String = "FLAC",
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val instanceName: String = "Monochrome",
    val dashManifestXml: String? = null,
    val isPreviewOnly: Boolean = false
)

data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val activeSourceLabel: String = ""
)

data class ExploreFeed(
    val trendingTracks: List<Track> = emptyList(),
    val featuredAlbums: List<Album> = emptyList(),
    val topArtists: List<Artist> = emptyList(),
    val sourceNote: String = ""
)

fun formatDurationSeconds(seconds: Int): String {
    if (seconds <= 0) return "0:00"
    val mins = seconds / 60
    val secs = seconds % 60
    return "%d:%02d".format(mins, secs)
}

fun formatDurationMs(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = (ms / 1000L).toInt()
    val mins = totalSec / 60
    val secs = totalSec % 60
    return "%d:%02d".format(mins, secs)
}
