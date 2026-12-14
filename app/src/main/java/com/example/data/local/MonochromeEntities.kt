package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.model.ApiInstance
import com.example.model.InstanceStatus
import com.example.model.Playlist
import com.example.model.Track
import com.example.model.TrackSource

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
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
    val source: String = TrackSource.HIFI_API.name,
    val isExplicit: Boolean = false,
    val isFavorite: Boolean = false,
    val isLocal: Boolean = false,
    val localUri: String? = null,
    val lastPlayedAt: Long = 0L,
    val favoritedAt: Long = 0L
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val description: String = "",
    val coverUrl: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("trackId")]
)
data class PlaylistTrackCrossRef(
    val playlistId: Long,
    val trackId: String,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "api_instances")
data class ApiInstanceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val baseUrl: String,
    val isEnabled: Boolean = true,
    val isCustom: Boolean = false,
    val latencyMs: Int? = null,
    val status: String = InstanceStatus.UNTESTED.name,
    val priority: Int = 0,
    val lastError: String? = null
)

data class PlaylistSummaryRow(
    val id: Long,
    val name: String,
    val description: String,
    val coverUrl: String?,
    val createdAt: Long,
    val trackCount: Int
)

fun TrackEntity.toDomain(): Track = Track(
    id = id,
    title = title,
    artist = artist,
    artistId = artistId,
    album = album,
    albumId = albumId,
    durationSeconds = durationSeconds,
    coverUrl = coverUrl,
    streamUrl = streamUrl,
    audioQualityLabel = audioQualityLabel,
    bitDepth = bitDepth,
    sampleRate = sampleRate,
    source = runCatching { TrackSource.valueOf(source) }.getOrDefault(TrackSource.HIFI_API),
    isExplicit = isExplicit,
    isFavorite = isFavorite,
    isLocal = isLocal,
    localUri = localUri,
    lastPlayedAt = lastPlayedAt
)

fun Track.toEntity(favoritedAt: Long = 0L): TrackEntity = TrackEntity(
    id = id,
    title = title,
    artist = artist,
    artistId = artistId,
    album = album,
    albumId = albumId,
    durationSeconds = durationSeconds,
    coverUrl = coverUrl,
    streamUrl = streamUrl,
    audioQualityLabel = audioQualityLabel,
    bitDepth = bitDepth,
    sampleRate = sampleRate,
    source = source.name,
    isExplicit = isExplicit,
    isFavorite = isFavorite,
    isLocal = isLocal,
    localUri = localUri,
    lastPlayedAt = lastPlayedAt,
    favoritedAt = favoritedAt
)

fun PlaylistSummaryRow.toDomain(): Playlist = Playlist(
    id = id,
    name = name,
    description = description,
    trackCount = trackCount,
    coverUrl = coverUrl,
    createdAt = createdAt
)

fun ApiInstanceEntity.toDomain(): ApiInstance = ApiInstance(
    id = id,
    name = name,
    baseUrl = baseUrl,
    isEnabled = isEnabled,
    isCustom = isCustom,
    latencyMs = latencyMs,
    status = runCatching { InstanceStatus.valueOf(status) }.getOrDefault(InstanceStatus.UNTESTED),
    priority = priority,
    lastError = lastError
)

fun ApiInstance.toEntity(): ApiInstanceEntity = ApiInstanceEntity(
    id = id,
    name = name,
    baseUrl = baseUrl,
    isEnabled = isEnabled,
    isCustom = isCustom,
    latencyMs = latencyMs,
    status = status.name,
    priority = priority,
    lastError = lastError
)
