package com.example.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.data.MusicRepository
import com.example.model.LyricsResult
import com.example.model.RepeatMode
import com.example.model.StreamResolution
import com.example.model.Track
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackUiState(
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isResolvingStream: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val activeStream: StreamResolution? = null,
    val playbackError: String? = null,
    val lyrics: LyricsResult? = null,
    val isLyricsLoading: Boolean = false,
    val sleepTimerRemainingMs: Long? = null
) {
    val currentTrack: Track?
        get() = queue.getOrNull(currentIndex)
}

class PlaybackManager(
    context: Context,
    private val repository: MusicRepository
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var activePlayer: Player? = null
    private var fallbackPlayer: ExoPlayer? = null

    private var progressJob: Job? = null
    private var resolveJob: Job? = null
    private var lyricsJob: Job? = null
    private var sleepTimerJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _state.update { it.copy(isBuffering = true) }
                }
                Player.STATE_READY -> {
                    val dur = activePlayer?.duration?.takeIf { it > 0L } ?: 0L
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            durationMs = if (dur > 0L) dur else it.durationMs,
                            playbackError = null
                        )
                    }
                }
                Player.STATE_ENDED -> {
                    _state.update { it.copy(isBuffering = false, isPlaying = false) }
                    handleTrackCompleted()
                }
                Player.STATE_IDLE -> {
                    _state.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    playbackError = "Stream unavailable (${error.errorCodeName}). Tap next or retry."
                )
            }
        }
    }

    init {
        connectToService()
        startProgressTicker()
    }

    private fun connectToService() {
        val sessionToken = SessionToken(
            appContext,
            ComponentName(appContext, MonochromePlaybackService::class.java)
        )
        val future = MediaController.Builder(appContext, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching { future.get() }
                    .onSuccess { controller ->
                        attachPlayer(controller)
                    }
                    .onFailure {
                        ensureFallbackPlayer()
                    }
            },
            ContextCompat.getMainExecutor(appContext)
        )
    }

    private fun attachPlayer(player: Player) {
        if (activePlayer === player) return
        activePlayer?.removeListener(playerListener)
        activePlayer = player
        player.addListener(playerListener)
    }

    private fun ensureFallbackPlayer(): Player {
        activePlayer?.let { return it }
        val exo = fallbackPlayer ?: ExoPlayer.Builder(appContext)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { fallbackPlayer = it }
        attachPlayer(exo)
        return exo
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val player = activePlayer
                if (player != null && player.playbackState != Player.STATE_IDLE) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.takeIf { it > 0L }
                        ?: _state.value.currentTrack?.durationSeconds?.times(1000L)
                        ?: 0L
                    _state.update {
                        if (it.positionMs != pos || it.durationMs != dur) {
                            it.copy(positionMs = pos, durationMs = dur)
                        } else {
                            it
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    fun playTrack(track: Track, contextQueue: List<Track> = listOf(track)) {
        val queueList = if (contextQueue.any { it.id == track.id }) {
            contextQueue
        } else {
            listOf(track) + contextQueue
        }
        val targetIndex = queueList.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        _state.update {
            it.copy(
                queue = queueList,
                currentIndex = targetIndex,
                positionMs = 0L,
                durationMs = track.durationSeconds * 1000L,
                playbackError = null
            )
        }
        prepareAndPlayTrack(queueList[targetIndex])
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        val effectiveList = if (shuffle) tracks.shuffled() else tracks
        val safeIndex = startIndex.coerceIn(0, effectiveList.lastIndex)
        _state.update {
            it.copy(
                queue = effectiveList,
                currentIndex = safeIndex,
                shuffleEnabled = shuffle,
                positionMs = 0L,
                durationMs = effectiveList[safeIndex].durationSeconds * 1000L,
                playbackError = null
            )
        }
        prepareAndPlayTrack(effectiveList[safeIndex])
    }

    fun addToQueue(track: Track, playNext: Boolean = false) {
        val current = _state.value
        if (current.queue.isEmpty()) {
            playTrack(track)
            return
        }
        val updated = current.queue.toMutableList()
        if (playNext && current.currentIndex in updated.indices) {
            updated.add(current.currentIndex + 1, track)
        } else {
            updated.add(track)
        }
        _state.update { it.copy(queue = updated) }
    }

    fun removeFromQueue(index: Int) {
        val current = _state.value
        if (index !in current.queue.indices) return
        if (current.queue.size == 1) {
            activePlayer?.stop()
            _state.update {
                it.copy(queue = emptyList(), currentIndex = -1, isPlaying = false, positionMs = 0L)
            }
            return
        }
        val updated = current.queue.toMutableList().apply { removeAt(index) }
        val newIndex = when {
            index < current.currentIndex -> current.currentIndex - 1
            index == current.currentIndex -> current.currentIndex.coerceAtMost(updated.lastIndex)
            else -> current.currentIndex
        }
        _state.update { it.copy(queue = updated, currentIndex = newIndex) }
        if (index == current.currentIndex) {
            prepareAndPlayTrack(updated[newIndex])
        }
    }

    fun selectQueueIndex(index: Int) {
        val current = _state.value
        if (index !in current.queue.indices) return
        _state.update {
            it.copy(
                currentIndex = index,
                positionMs = 0L,
                durationMs = current.queue[index].durationSeconds * 1000L,
                playbackError = null
            )
        }
        prepareAndPlayTrack(current.queue[index])
    }

    fun togglePlayPause() {
        val player = ensureFallbackPlayer()
        if (player.isPlaying) {
            player.pause()
        } else {
            val currentTrack = _state.value.currentTrack
            if (player.playbackState == Player.STATE_IDLE && currentTrack != null) {
                prepareAndPlayTrack(currentTrack)
            } else {
                player.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        activePlayer?.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun skipNext() {
        val current = _state.value
        if (current.queue.isEmpty()) return
        val nextIndex = if (current.shuffleEnabled && current.queue.size > 1) {
            (current.queue.indices - current.currentIndex).random()
        } else if (current.currentIndex + 1 < current.queue.size) {
            current.currentIndex + 1
        } else if (current.repeatMode == RepeatMode.ALL) {
            0
        } else {
            return
        }
        selectQueueIndex(nextIndex)
    }

    fun skipPrevious() {
        val current = _state.value
        if (current.queue.isEmpty()) return
        if (current.positionMs > 3500L) {
            seekTo(0L)
            return
        }
        val prevIndex = if (current.currentIndex > 0) {
            current.currentIndex - 1
        } else if (current.repeatMode == RepeatMode.ALL) {
            current.queue.lastIndex
        } else {
            0
        }
        selectQueueIndex(prevIndex)
    }

    fun toggleShuffle() {
        _state.update { it.copy(shuffleEnabled = !it.shuffleEnabled) }
    }

    fun cycleRepeatMode() {
        _state.update {
            val next = when (it.repeatMode) {
                RepeatMode.OFF -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.OFF
            }
            it.copy(repeatMode = next)
        }
    }

    fun setSleepTimerMinutes(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null || minutes <= 0) {
            _state.update { it.copy(sleepTimerRemainingMs = null) }
            return
        }
        val endTime = System.currentTimeMillis() + minutes * 60_000L
        _state.update { it.copy(sleepTimerRemainingMs = minutes * 60_000L) }
        sleepTimerJob = scope.launch {
            while (isActive) {
                val remaining = endTime - System.currentTimeMillis()
                if (remaining <= 0L) {
                    activePlayer?.pause()
                    _state.update { it.copy(sleepTimerRemainingMs = null) }
                    break
                }
                _state.update { it.copy(sleepTimerRemainingMs = remaining) }
                delay(1000L)
            }
        }
    }

    fun retryCurrentTrack() {
        _state.value.currentTrack?.let { prepareAndPlayTrack(it) }
    }

    private fun handleTrackCompleted() {
        val current = _state.value
        when (current.repeatMode) {
            RepeatMode.ONE -> {
                seekTo(0L)
                activePlayer?.play()
            }
            RepeatMode.ALL -> skipNext()
            RepeatMode.OFF -> {
                if (current.currentIndex + 1 < current.queue.size || current.shuffleEnabled) {
                    skipNext()
                }
            }
        }
    }

    private fun prepareAndPlayTrack(track: Track) {
        resolveJob?.cancel()
        lyricsJob?.cancel()

        _state.update {
            it.copy(
                isResolvingStream = true,
                isBuffering = true,
                playbackError = null,
                lyrics = null,
                isLyricsLoading = true
            )
        }

        // Fetch synchronized LRCLIB lyrics concurrently
        lyricsJob = scope.launch {
            val lyrics = runCatching { repository.fetchLyrics(track) }.getOrNull()
            _state.update { it.copy(lyrics = lyrics, isLyricsLoading = false) }
        }

        // Resolve lossless HiFi or fallback stream and load into Media3
        resolveJob = scope.launch {
            runCatching { repository.recordTrackPlayed(track) }
            val resolution = runCatching { repository.resolvePlayableStream(track) }.getOrNull()
            if (resolution == null || (resolution.streamUrl.isBlank() && resolution.dashManifestXml.isNullOrBlank())) {
                _state.update {
                    it.copy(
                        isResolvingStream = false,
                        isBuffering = false,
                        isPlaying = false,
                        playbackError = "Unable to resolve stream. Check instances or network."
                    )
                }
                return@launch
            }

            val playableUri: Uri = if (!resolution.dashManifestXml.isNullOrBlank()) {
                val mpdFile = java.io.File(appContext.cacheDir, "monochrome_stream_${track.id.hashCode()}.mpd")
                runCatching { mpdFile.writeText(resolution.dashManifestXml) }
                Uri.fromFile(mpdFile)
            } else {
                Uri.parse(resolution.streamUrl)
            }

            val player = ensureFallbackPlayer()
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album)
                .apply {
                    track.coverUrl?.let { setArtworkUri(Uri.parse(it)) }
                }
                .build()

            val mediaItem = MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(playableUri)
                .setMediaMetadata(metadata)
                .apply {
                    val mime = resolution.mimeType
                    if (!resolution.dashManifestXml.isNullOrBlank()) {
                        setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD)
                    } else if (!mime.isNullOrBlank()) {
                        setMimeType(mime)
                    }
                }
                .build()

            _state.update {
                it.copy(
                    isResolvingStream = false,
                    activeStream = resolution
                )
            }

            player.setMediaItem(mediaItem)
            player.prepare()
            player.play()
        }
    }

    fun release() {
        progressJob?.cancel()
        resolveJob?.cancel()
        lyricsJob?.cancel()
        sleepTimerJob?.cancel()
        activePlayer?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        fallbackPlayer?.release()
        fallbackPlayer = null
        activePlayer = null
    }
}
