package com.example.data.local

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.model.Track
import com.example.model.TrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Zero-permission local audio file importer backed by Android Storage Access Framework (SAF).
 * Supports FLAC, WAV, MP3, OGG, AAC, and M4A tracks without requesting broad storage permissions.
 */
class LocalAudioImporter(private val context: Context) {

    suspend fun importAudioUris(uris: List<Uri>): List<Track> = withContext(Dispatchers.IO) {
        uris.mapNotNull { uri ->
            runCatching {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val displayName = queryDisplayName(uri)
                        ?.substringBeforeLast('.')
                        ?.ifBlank { "Local Track" }
                        ?: "Local Track"
                    val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.takeIf { it.isNotBlank() } ?: displayName
                    val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?.takeIf { it.isNotBlank() } ?: "Local Artist"
                    val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                        ?.takeIf { it.isNotBlank() } ?: "On Device"
                    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                    val mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                        .orEmpty()
                    val bitrateKbps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                        ?.toIntOrNull()?.div(1000)
                    val sampleRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                        ?.toIntOrNull()

                    val qualityBadge = when {
                        mimeType.contains("flac", true) -> "LOCAL FLAC"
                        mimeType.contains("wav", true) -> "LOCAL WAV"
                        mimeType.contains("opus", true) -> "LOCAL OPUS"
                        bitrateKbps != null && bitrateKbps > 0 -> "LOCAL ${bitrateKbps}K"
                        else -> "LOCAL AUDIO"
                    }

                    Track(
                        id = "local_${uri.toString().hashCode()}",
                        title = title,
                        artist = artist,
                        album = album,
                        durationSeconds = (durationMs / 1000L).toInt(),
                        coverUrl = null,
                        streamUrl = uri.toString(),
                        audioQualityLabel = qualityBadge,
                        bitDepth = if (mimeType.contains("flac", true)) 16 else null,
                        sampleRate = sampleRate,
                        source = TrackSource.LOCAL_FILE,
                        isLocal = true,
                        localUri = uri.toString()
                    )
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }
}
