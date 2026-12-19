package com.example

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.Equalizer
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs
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
 * Native MediaPlayer wrapper handling offline downloaded & imported audio queues with:
 * - Play Next, Add to Queue, drag/button reordering, remove, and jump
 * - Playback speed (0.75x - 2.0x)
 * - Built-in system Equalizer with presets and per-band gain control
 * - Shuffle, repeat modes, async preparation, seek, and live progress updates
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
    private var equalizer: Equalizer? = null
    private var isPrepared = false
    private var tickerJob: Job? = null

    private var savedEqEnabled = false
    private var savedEqPreset = "Flat"
    private var savedEqLevels = mutableMapOf<Int, Int>()
    private var hasAppliedCustomSpeed = false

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

    fun playNext(track: LocalTrack) {
        if (!track.isPlayableOffline) return
        val s = _state.value
        if (s.queue.isEmpty() || s.currentIndex < 0) {
            playQueue(listOf(track), 0)
            return
        }
        val newQueue = s.queue.toMutableList()
        val insertIndex = (s.currentIndex + 1).coerceAtMost(newQueue.size)
        newQueue.add(insertIndex, track)
        _state.update { it.copy(queue = newQueue) }
    }

    fun addToQueue(track: LocalTrack) {
        if (!track.isPlayableOffline) return
        val s = _state.value
        if (s.queue.isEmpty() || s.currentIndex < 0) {
            playQueue(listOf(track), 0)
            return
        }
        _state.update { it.copy(queue = it.queue + track) }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val s = _state.value
        if (fromIndex !in s.queue.indices || toIndex !in s.queue.indices || fromIndex == toIndex) return
        val mutable = s.queue.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)

        val newCurrent = when {
            s.currentIndex == fromIndex -> toIndex
            fromIndex < s.currentIndex && toIndex >= s.currentIndex -> s.currentIndex - 1
            fromIndex > s.currentIndex && toIndex <= s.currentIndex -> s.currentIndex + 1
            else -> s.currentIndex
        }
        _state.update { it.copy(queue = mutable, currentIndex = newCurrent) }
    }

    fun removeFromQueue(index: Int) {
        val s = _state.value
        if (index !in s.queue.indices) return
        if (s.queue.size == 1) {
            stop()
            _state.update { it.copy(queue = emptyList(), currentIndex = -1, currentTrack = null) }
            return
        }
        val mutable = s.queue.toMutableList()
        val removingCurrent = index == s.currentIndex
        mutable.removeAt(index)
        val newCurrent = when {
            removingCurrent -> index.coerceAtMost(mutable.lastIndex)
            index < s.currentIndex -> s.currentIndex - 1
            else -> s.currentIndex
        }
        _state.update { it.copy(queue = mutable, currentIndex = newCurrent) }
        if (removingCurrent) {
            loadAndPlay(mutable[newCurrent])
        }
    }

    fun jumpToQueueIndex(index: Int) {
        val s = _state.value
        if (index !in s.queue.indices) return
        _state.update { it.copy(currentIndex = index) }
        loadAndPlay(s.queue[index])
    }

    fun syncUpdatedTrack(updated: LocalTrack) {
        _state.update { s ->
            val newQueue = s.queue.map { if (it.id == updated.id) updated else it }
            val newCurrent = if (s.currentTrack?.id == updated.id) updated else s.currentTrack
            s.copy(queue = newQueue, currentTrack = newCurrent)
        }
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
            val targetSpeed = _state.value.playbackSpeed
            if (hasAppliedCustomSpeed || abs(targetSpeed - 1.0f) >= 0.01f) {
                applyPlaybackSpeedInternal(player, targetSpeed)
            }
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

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(playbackSpeed = clamped) }
        val player = mediaPlayer
        if (player != null && isPrepared && player.isPlaying) {
            applyPlaybackSpeedInternal(player, clamped)
        }
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        savedEqEnabled = enabled
        try {
            equalizer?.enabled = enabled
        } catch (_: Exception) {
            // Ignore on unsupported audio HALs
        }
        _state.update { it.copy(equalizer = it.equalizer.copy(isEnabled = enabled)) }
    }

    fun setEqualizerBandLevel(bandIndex: Int, levelMb: Int) {
        val eq = equalizer
        val eqState = _state.value.equalizer
        val clamped = levelMb.coerceIn(eqState.minLevelMb, eqState.maxLevelMb)
        savedEqLevels[bandIndex] = clamped
        savedEqPreset = "Custom"
        try {
            eq?.setBandLevel(bandIndex.toShort(), clamped.toShort())
        } catch (_: Exception) {
            // Ignore
        }
        _state.update { s ->
            val updatedBands = s.equalizer.bands.map { band ->
                if (band.index == bandIndex) band.copy(levelMb = clamped) else band
            }
            s.copy(
                equalizer = s.equalizer.copy(
                    bands = updatedBands,
                    activePreset = "Custom",
                ),
            )
        }
    }

    fun applyEqualizerPreset(presetName: String) {
        savedEqPreset = presetName
        val eqState = _state.value.equalizer
        val bandCount = eqState.bands.size
        if (bandCount == 0) return

        val profile: List<Float> = when (presetName) {
            "Bass" -> listOf(0.65f, 0.45f, 0.0f, -0.1f, 0.05f)
            "Vocal" -> listOf(-0.2f, 0.1f, 0.55f, 0.45f, 0.15f)
            "Pop" -> listOf(0.25f, 0.1f, -0.05f, 0.25f, 0.4f)
            "Rock" -> listOf(0.55f, 0.2f, -0.15f, 0.35f, 0.6f)
            else -> List(5) { 0f }
        }

        val range = (eqState.maxLevelMb - eqState.minLevelMb) / 2f
        val updatedBands = eqState.bands.mapIndexed { idx, band ->
            val factor = profile.getOrElse(idx.coerceAtMost(profile.lastIndex)) { 0f }
            val level = (factor * range).toInt().coerceIn(eqState.minLevelMb, eqState.maxLevelMb)
            savedEqLevels[band.index] = level
            try {
                equalizer?.setBandLevel(band.index.toShort(), level.toShort())
            } catch (_: Exception) {
                // Ignore
            }
            band.copy(levelMb = level)
        }

        _state.update { s ->
            s.copy(
                equalizer = s.equalizer.copy(
                    bands = updatedBands,
                    activePreset = presetName,
                ),
            )
        }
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
                setDataSourceSafely(this, Uri.parse(track.uriString))
                setOnPreparedListener { preparedPlayer ->
                    isPrepared = true
                    val dur = preparedPlayer.duration.toLong().coerceAtLeast(track.durationMs)
                    preparedPlayer.start()
                    val targetSpeed = _state.value.playbackSpeed
                    if (hasAppliedCustomSpeed || abs(targetSpeed - 1.0f) >= 0.01f) {
                        applyPlaybackSpeedInternal(preparedPlayer, targetSpeed)
                    }
                    attachEqualizer(preparedPlayer.audioSessionId)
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
                setOnCompletionListener { handleTrackCompletion() }
                setOnErrorListener { _, _, _ ->
                    isPrepared = false
                    stopTicker()
                    releaseEqualizer()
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
            releasePlayer()
            val msg = context.getString(R.string.offline_playback_error, track.title)
            _state.update { it.copy(isBuffering = false, isPlaying = false, errorMessage = msg) }
            listener.onOfflinePlaybackStateChanged(false)
            listener.onOfflineError(msg)
        }
    }

    private fun setDataSourceSafely(player: MediaPlayer, uri: Uri) {
        when (uri.scheme?.lowercase()) {
            "file" -> {
                val path = uri.path ?: throw IllegalArgumentException("Missing file path")
                val file = File(path)
                if (!file.exists() || file.length() <= 0L) {
                    throw IllegalStateException("Audio file missing or empty")
                }
                FileInputStream(file).use { fis ->
                    player.setDataSource(fis.fd)
                }
            }
            "content" -> {
                val pfd = try {
                    context.contentResolver.openFileDescriptor(uri, "r")
                } catch (_: Exception) {
                    null
                }
                if (pfd != null) {
                    pfd.use { player.setDataSource(it.fileDescriptor) }
                } else {
                    player.setDataSource(context, uri)
                }
            }
            else -> player.setDataSource(context, uri)
        }
    }

    private fun attachEqualizer(audioSessionId: Int) {
        releaseEqualizer()
        if (audioSessionId <= 0) {
            _state.update { it.copy(equalizer = EqualizerState(isAvailable = false)) }
            return
        }
        try {
            val eq = Equalizer(0, audioSessionId)
            val range = eq.bandLevelRange
            val minMb = range.getOrNull(0)?.toInt() ?: -1500
            val maxMb = range.getOrNull(1)?.toInt() ?: 1500
            val bandCount = eq.numberOfBands.toInt()
            val bands = (0 until bandCount).map { idx ->
                val freqHz = eq.getCenterFreq(idx.toShort()) / 1000
                val label = if (freqHz >= 1000) "${freqHz / 1000}kHz" else "${freqHz}Hz"
                val level = savedEqLevels[idx] ?: eq.getBandLevel(idx.toShort()).toInt()
                eq.setBandLevel(idx.toShort(), level.coerceIn(minMb, maxMb).toShort())
                EqualizerBandState(index = idx, label = label, levelMb = level.coerceIn(minMb, maxMb))
            }
            eq.enabled = savedEqEnabled
            equalizer = eq
            _state.update {
                it.copy(
                    equalizer = EqualizerState(
                        isAvailable = true,
                        isEnabled = savedEqEnabled,
                        minLevelMb = minMb,
                        maxLevelMb = maxMb,
                        activePreset = savedEqPreset,
                        bands = bands,
                    ),
                )
            }
        } catch (_: Exception) {
            equalizer = null
            _state.update {
                it.copy(equalizer = EqualizerState(isAvailable = false))
            }
        }
    }

    private fun applyPlaybackSpeedInternal(player: MediaPlayer, speed: Float) {
        try {
            val params: PlaybackParams = player.playbackParams ?: PlaybackParams()
            params.speed = speed
            player.playbackParams = params
            hasAppliedCustomSpeed = abs(speed - 1.0f) >= 0.01f
        } catch (_: Exception) {
            // Gracefully ignore on unsupported audio codecs
        }
    }

    private fun handleTrackCompletion() {
        val s = _state.value
        when (s.repeatMode) {
            RepeatMode.ONE -> s.currentTrack?.let { loadAndPlay(it) }
            RepeatMode.ALL -> next()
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

    private fun releaseEqualizer() {
        try {
            equalizer?.release()
        } catch (_: Exception) {
            // Ignore
        }
        equalizer = null
    }

    private fun releasePlayer() {
        isPrepared = false
        releaseEqualizer()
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
