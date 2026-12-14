package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks WHERE isFavorite = 1 ORDER BY favoritedAt DESC")
    fun observeFavorites(): Flow<List<TrackEntity>>

    @Query("SELECT id FROM tracks WHERE isFavorite = 1")
    fun observeFavoriteIds(): Flow<List<String>>

    @Query("SELECT * FROM tracks WHERE lastPlayedAt > 0 ORDER BY lastPlayedAt DESC LIMIT 40")
    fun observeRecentlyPlayed(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isLocal = 1 ORDER BY title ASC")
    fun observeLocalTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): TrackEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrack(track: TrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Query("UPDATE tracks SET isFavorite = :isFavorite, favoritedAt = :timestamp WHERE id = :trackId")
    suspend fun updateFavorite(trackId: String, isFavorite: Boolean, timestamp: Long)

    @Query("UPDATE tracks SET lastPlayedAt = :timestamp WHERE id = :trackId")
    suspend fun updateLastPlayed(trackId: String, timestamp: Long)

    @Query("UPDATE tracks SET lastPlayedAt = 0")
    suspend fun clearHistory()

    @Query("DELETE FROM tracks WHERE id = :trackId AND isLocal = 1")
    suspend fun deleteLocalTrack(trackId: String)
}

@Dao
interface PlaylistDao {
    @Query(
        """
        SELECT p.id, p.name, p.description,
               COALESCE(p.coverUrl, (
                   SELECT t.coverUrl FROM tracks t
                   INNER JOIN playlist_tracks pt2 ON t.id = pt2.trackId
                   WHERE pt2.playlistId = p.id AND t.coverUrl IS NOT NULL
                   ORDER BY pt2.addedAt DESC LIMIT 1
               )) AS coverUrl,
               p.createdAt,
               COUNT(pt.trackId) AS trackCount
        FROM playlists p
        LEFT JOIN playlist_tracks pt ON p.id = pt.playlistId
        GROUP BY p.id
        ORDER BY p.createdAt DESC
        """
    )
    fun observePlaylists(): Flow<List<PlaylistSummaryRow>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.addedAt ASC
        """
    )
    fun observePlaylistTracks(playlistId: Long): Flow<List<TrackEntity>>

    @Query("SELECT * FROM playlists WHERE id = :playlistId LIMIT 1")
    fun observePlaylistById(playlistId: Long): Flow<PlaylistEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name, description = :description WHERE id = :playlistId")
    suspend fun updatePlaylist(playlistId: Long, name: String, description: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTrackToPlaylist(crossRef: PlaylistTrackCrossRef)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: String)
}

@Dao
interface ApiInstanceDao {
    @Query("SELECT * FROM api_instances ORDER BY priority ASC, id ASC")
    fun observeInstances(): Flow<List<ApiInstanceEntity>>

    @Query("SELECT * FROM api_instances ORDER BY priority ASC, id ASC")
    suspend fun getAllInstances(): List<ApiInstanceEntity>

    @Query("SELECT COUNT(*) FROM api_instances")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(instances: List<ApiInstanceEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(instance: ApiInstanceEntity): Long

    @Query("UPDATE api_instances SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE api_instances SET status = :status, latencyMs = :latencyMs, lastError = :lastError WHERE id = :id")
    suspend fun updateHealth(id: Long, status: String, latencyMs: Int?, lastError: String?)

    @Query("DELETE FROM api_instances WHERE id = :id AND isCustom = 1")
    suspend fun deleteCustom(id: Long)
}
