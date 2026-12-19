package com.example

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Native MediaPlayer wrapper handling offline downloaded & imported audio queues
 * with shuffle, repeat modes, async preparation, seek, and live progress updates.
 */
class OfflineAudioPlayer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val listener: Listener,
) {
    interface Listener {
        fun onOfflineTrackStarted(track: LocalTrack)
        fun onOfflinePlaybackStateChanged(isPlaying: Boolean)
        fun onOfflinePositionChanged(positionMs: Long, durationMs: Long)
        fun onOfflineError(message: String)
    }

    private var mediaPlayer: MediaPlayer? = null
    private var isPrepared = false
    private var tickerJob: Job? = null

    private val _state = MutableStateFlow(OfflinePlayerState())
    val state: StateFlow<OfflinePlayerState> = _state.asStateFlow()

    fun playQueue(tracks: List<LocalTrack>, startIndex: Int = 0) {
        val playable = tracks.filter { it.isPlayableOffline }
        if (playable.isEmpty()) return

        val targetTrack = tracks.getOrNull(startIndex)?.takeIf { it.isPlayableOffline }
        val safeIndex = if (targetTrack != null) {
            playable.indexOfFirst { it.id == targetTrack.id }.coerceAtLeast(0)
        } else {
            0
        }

        _state.update {
            it.copy(
                queue = playable,
                currentIndex = safeIndex,
                errorMessage = null,
            )
        }
        loadAndPlay(playable[safeIndex])
    }

    fun togglePlayPause() {
        val current = _state.value
        val player = mediaPlayer
        if (player == null || !isPrepared) {
            val track = current.currentTrack
            if (track != null) {
                loadAndPlay(track)
            }
            return
        }
        if (player.isPlaying) {
            pause()
        } else {
            resume()
        }
    }

    fun resume() {
        val player = mediaPlayer ?: return
        if (!isPrepared) return
        if (!player.isPlaying) {
            player.start()
            _state.update { it.copy(isPlaying = true, errorMessage = null) }
            startTicker()
            listener.onOfflinePlaybackStateChanged(true)
        }
    }

    fun pause() {
        val player = mediaPlayer ?: return
        if (isPrepared && player.isPlaying) {
            player.pause()
        }
        stopTicker()
        _state.update { it.copy(isPlaying = false) }
        listener.onOfflinePlaybackStateChanged(false)
    }

    fun seekTo(positionMs: Long) {
        val player = mediaPlayer ?: return
        if (!isPrepared) return
        val clamped = positionMs.coerceIn(0L, player.duration.toLong().coerceAtLeast(0L))
        player.seekTo(clamped.toInt())
        _state.update { it.copy(positionMs = clamped) }
        listener.onOfflinePositionChanged(clamped, player.duration.toLong().coerceAtLeast(0L))
    }

    fun next() {
        val s = _state.value
        if (s.queue.isEmpty()) return

        val nextIdx = if (s.shuffleEnabled && s.queue.size > 1) {
            var candidate = s.currentIndex
            while (candidate == s.currentIndex) {
                candidate = s.queue.indices.random()
            }
            candidate
        } else {
            (s.currentIndex + 1) % s.queue.size
        }

        _state.update { it.copy(currentIndex = nextIdx) }
        loadAndPlay(s.queue[nextIdx])
    }

    fun previous() {
        val s = _state.value
        if (s.queue.isEmpty()) return

        // Restart current track if past 3 seconds
        if (s.positionMs > 3000L && isPrepared) {
            seekTo(0L)
            return
        }

        val prevIdx = if (s.currentIndex <= 0) s.queue.lastIndex else s.currentIndex - 1
        _state.update { it.copy(currentIndex = prevIdx) }
        loadAndPlay(s.queue[prevIdx])
    }

    fun toggleShuffle() {
        _state.update { it.copy(shuffleEnabled = !it.shuffleEnabled) }
    }

    fun cycleRepeatMode() {
        _state.update { it.copy(repeatMode = it.repeatMode.next()) }
    }

    fun stop() {
        stopTicker()
        releasePlayer()
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
            )
        }
        listener.onOfflinePlaybackStateChanged(false)
    }

    fun release() {
        stopTicker()
        releasePlayer()
    }

    private fun loadAndPlay(track: LocalTrack) {
        stopTicker()
        releasePlayer()

        _state.update {
            it.copy(
                currentTrack = track,
                isBuffering = true,
                isPlaying = false,
                positionMs = 0L,
                durationMs = track.durationMs,
                errorMessage = null,
            )
        }

        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setDataSource(context, Uri.parse(track.uriString))
                setOnPreparedListener { preparedPlayer ->
                    isPrepared = true
                    val dur = preparedPlayer.duration.toLong().coerceAtLeast(track.durationMs)
                    preparedPlayer.start()
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            isPlaying = true,
                            durationMs = dur,
                            positionMs = 0L,
                        )
                    }
                    startTicker()
                    listener.onOfflineTrackStarted(track.copy(durationMs = dur))
                    listener.onOfflinePlaybackStateChanged(true)
                }
                setOnCompletionListener {
                    handleTrackCompletion()
                }
                setOnErrorListener { _, _, _ ->
                    isPrepared = false
                    stopTicker()
                    val msg = context.getString(R.string.offline_playback_error, track.title)
                    _state.update { it.copy(isBuffering = false, isPlaying = false, errorMessage = msg) }
                    listener.onOfflinePlaybackStateChanged(false)
                    listener.onOfflineError(msg)
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (_: Exception) {
            isPrepared = false
            val msg = context.getString(R.string.offline_playback_error, track.title)
            _state.update { it.copy(isBuffering = false, isPlaying = false, errorMessage = msg) }
            listener.onOfflinePlaybackStateChanged(false)
            listener.onOfflineError(msg)
        }
    }

    private fun handleTrackCompletion() {
        val s = _state.value
        when (s.repeatMode) {
            RepeatMode.ONE -> {
                s.currentTrack?.let { loadAndPlay(it) }
            }
            RepeatMode.ALL -> {
                next()
            }
            RepeatMode.OFF -> {
                if (s.shuffleEnabled && s.queue.size > 1) {
                    next()
                } else if (s.currentIndex in 0 until s.queue.lastIndex) {
                    next()
                } else {
                    stopTicker()
                    _state.update { it.copy(isPlaying = false, positionMs = it.durationMs) }
                    listener.onOfflinePlaybackStateChanged(false)
                }
            }
        }
    }

    private fun startTicker() {
        stopTicker()
        tickerJob = scope.launch {
            while (isActive) {
                val player = mediaPlayer
                if (player != null && isPrepared && player.isPlaying) {
                    val pos = player.currentPosition.toLong().coerceAtLeast(0L)
                    val dur = player.duration.toLong().coerceAtLeast(0L)
                    _state.update { it.copy(positionMs = pos, durationMs = dur) }
                    listener.onOfflinePositionChanged(pos, dur)
                }
                delay(250L)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun releasePlayer() {
        isPrepared = false
        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) {
            try {
                if (player.isPlaying) player.stop()
            } catch (_: Exception) {
                // Ignore stop race
            }
            try {
                player.release()
            } catch (_: Exception) {
                // Ignore release race
            }
        }
    }
}
