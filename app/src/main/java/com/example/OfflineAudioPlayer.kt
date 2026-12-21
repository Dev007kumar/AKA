package com.example

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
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
 * Jetpack Media3 ExoPlayer wrapper handling offline downloaded & imported audio queues with:
 * - Broad codec/container support (MP3, M4A, AAC, FLAC, WAV, OGG, Opus, WebM, fMP4)
 * - Play Next, Add to Queue, reordering, remove, and jump
 * - Playback speed (0.75x - 2.0x)
 * - Built-in system Equalizer with presets and per-band gain control
 * - Shuffle, repeat modes, seek, and live progress updates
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

    private var exoPlayer: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var lastAudioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var tickerJob: Job? = null
    private var volumeRampJob: Job? = null
    private var targetVolume: Float = 1.0f

    private var savedEqEnabled = false
    private var savedEqPreset = "Flat"
    private var savedEqLevels = mutableMapOf<Int, Int>()

    private val dspProcessor = StreamHubDspAudioProcessor()
    val dspTelemetry: StateFlow<DspTelemetry> = dspProcessor.telemetry

    private val _state = MutableStateFlow(OfflinePlayerState())
    val state: StateFlow<OfflinePlayerState> = _state.asStateFlow()

    @OptIn(UnstableApi::class)
    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        // Prefer bundled FFmpeg audio decoder so ALAC, E-AC-3 (Dolby Atmos), AC-3, FLAC,
        // 24-bit/192kHz lossless, and HE-AAC decode reliably into universal 16-bit PCM
        // instead of failing or outputting silence on OEM/emulator hardware decoders.
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(dspProcessor))
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(false)
                    .build()
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)

        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context, extractorsFactory))
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply {
                volume = 1.0f
                addListener(playerListener)
                exoPlayer = this
            }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = exoPlayer ?: return
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _state.update { it.copy(isBuffering = true) }
                }
                Player.STATE_READY -> {
                    val dur = player.duration.takeIf { it > 0 && it != C.TIME_UNSET }
                        ?: _state.value.currentTrack?.durationMs
                        ?: 0L
                    _state.update {
                        it.copy(
                            isBuffering = false,
                            durationMs = dur,
                            errorMessage = null,
                        )
                    }
                    val sessionId = player.audioSessionId
                    if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
                        lastAudioSessionId = sessionId
                        if (savedEqEnabled) {
                            if (equalizer == null) attachEqualizer(sessionId)
                        } else {
                            // Keep audio output un-processed unless the user explicitly enables Equalizer.
                            releaseEqualizer()
                            _state.update { s ->
                                s.copy(
                                    equalizer = s.equalizer.copy(
                                        isAvailable = true,
                                        isEnabled = false,
                                        activePreset = savedEqPreset,
                                    ),
                                )
                            }
                        }
                    }
                    logAudioDiagnostics(player)
                }
                Player.STATE_ENDED -> {
                    handleTrackCompletion()
                }
                Player.STATE_IDLE -> {
                    _state.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (tracks.groups.isEmpty()) return
            val hasSelectedAudio = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
            val audioSummary = tracks.groups
                .filter { it.type == C.TRACK_TYPE_AUDIO }
                .flatMap { group ->
                    (0 until group.length).map { i ->
                        val fmt = group.getTrackFormat(i)
                        "mime=${fmt.sampleMimeType},ch=${fmt.channelCount},sr=${fmt.sampleRate},supported=${group.isTrackSupported(i)}"
                    }
                }
                .joinToString("; ")
            Log.d("OfflineAudioPlayer", "Tracks changed hasSelectedAudio=$hasSelectedAudio [$audioSummary]")
            if (!hasSelectedAudio) {
                val track = _state.value.currentTrack
                val msg = context.getString(R.string.offline_playback_error, track?.title ?: "track")
                _state.update { it.copy(isBuffering = false, isPlaying = false, errorMessage = msg) }
                listener.onOfflinePlaybackStateChanged(false)
                listener.onOfflineError(msg)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) {
                startTicker()
            } else {
                stopTicker()
            }
            listener.onOfflinePlaybackStateChanged(isPlaying)
        }

        override fun onPlayerError(error: PlaybackException) {
            val track = _state.value.currentTrack
            Log.w(
                "OfflineAudioPlayer",
                "ExoPlayer error code=${error.errorCodeName} msg=${error.message} uri=${track?.uriString}",
            )
            stopTicker()
            val msg = context.getString(
                R.string.offline_playback_error,
                track?.title ?: "track",
            )
            _state.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    errorMessage = msg,
                )
            }
            listener.onOfflinePlaybackStateChanged(false)
            listener.onOfflineError(msg)
        }
    }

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
        val player = exoPlayer
        if (player == null || player.mediaItemCount == 0) {
            val track = _state.value.currentTrack
            if (track != null) loadAndPlay(track)
            return
        }
        if (player.isPlaying) {
            pause()
        } else {
            resume()
        }
    }

    fun resume() {
        val player = exoPlayer ?: return
        volumeRampJob?.cancel()
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0L)
        }
        val wasPlaying = player.isPlaying
        if (!wasPlaying) {
            player.volume = 0f
        }
        player.playWhenReady = true
        player.play()
        rampVolumeTo(targetVolume, if (wasPlaying) 120L else 180L)
    }

    fun pause() {
        val player = exoPlayer
        volumeRampJob?.cancel()
        if (player != null && player.isPlaying) {
            val startVol = player.volume.coerceIn(0f, 1f)
            stopTicker()
            _state.update { it.copy(isPlaying = false) }
            listener.onOfflinePlaybackStateChanged(false)
            volumeRampJob = scope.launch {
                val steps = 6
                val stepDelay = 18L
                for (i in 1..steps) {
                    val v = startVol * (1f - i.toFloat() / steps)
                    try {
                        player.volume = v.coerceIn(0f, 1f)
                    } catch (_: Exception) {
                        break
                    }
                    delay(stepDelay)
                }
                try {
                    player.pause()
                    player.volume = targetVolume
                } catch (_: Exception) {
                    // Ignore if released
                }
            }
            return
        }
        player?.pause()
        stopTicker()
        _state.update { it.copy(isPlaying = false) }
        listener.onOfflinePlaybackStateChanged(false)
    }

    fun setTargetVolume(volume: Float, durationMs: Long = 200L) {
        targetVolume = volume.coerceIn(0f, 1f)
        rampVolumeTo(targetVolume, durationMs)
    }

    private fun rampVolumeTo(goal: Float, durationMs: Long) {
        val player = exoPlayer ?: return
        volumeRampJob?.cancel()
        val safeGoal = goal.coerceIn(0f, 1f)
        if (durationMs <= 0L) {
            player.volume = safeGoal
            return
        }
        val startVol = player.volume.coerceIn(0f, 1f)
        if (abs(startVol - safeGoal) < 0.01f) {
            player.volume = safeGoal
            return
        }
        val steps = (durationMs / 25L).toInt().coerceIn(2, 16)
        val stepDelay = (durationMs / steps).coerceAtLeast(10L)
        volumeRampJob = scope.launch {
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val next = startVol + (safeGoal - startVol) * t
                try {
                    player.volume = next.coerceIn(0f, 1f)
                } catch (_: Exception) {
                    break
                }
                delay(stepDelay)
            }
            try {
                player.volume = safeGoal
            } catch (_: Exception) {
                // Ignore if released
            }
        }
    }

    fun seekBy(deltaMs: Long) {
        val player = exoPlayer ?: return
        val current = player.currentPosition.coerceAtLeast(0L)
        seekTo(current + deltaMs)
    }

    fun seekTo(positionMs: Long) {
        val player = exoPlayer ?: return
        val dur = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: _state.value.durationMs
        val clamped = positionMs.coerceIn(0L, dur.coerceAtLeast(0L))
        player.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
        listener.onOfflinePositionChanged(clamped, dur)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(playbackSpeed = clamped) }
        exoPlayer?.playbackParameters = if (abs(clamped - 1.0f) < 0.01f) {
            PlaybackParameters.DEFAULT
        } else {
            PlaybackParameters(clamped, 1.0f)
        }
    }

    fun applyAdvancedEqSettings(settings: AdvancedEqSettings) {
        dspProcessor.updateSettings(settings)
    }

    fun setVisualizerActive(active: Boolean) {
        dspProcessor.setVisualizerActive(active)
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        savedEqEnabled = enabled
        if (enabled) {
            val sessionId = exoPlayer?.audioSessionId
                ?.takeIf { it != C.AUDIO_SESSION_ID_UNSET && it > 0 }
                ?: lastAudioSessionId
            if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
                attachEqualizer(sessionId)
            } else {
                _state.update { it.copy(equalizer = it.equalizer.copy(isEnabled = true)) }
            }
        } else {
            // Release Equalizer effect completely so audio bypasses AudioFlinger effect chains
            releaseEqualizer()
            _state.update { it.copy(equalizer = it.equalizer.copy(isEnabled = false)) }
        }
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
        if (eqState.bands.isEmpty()) return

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

        if (s.positionMs > 3000L) {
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
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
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
        volumeRampJob?.cancel()
        volumeRampJob = null
        stopTicker()
        releaseEqualizer()
        exoPlayer?.removeListener(playerListener)
        exoPlayer?.release()
        exoPlayer = null
        lastAudioSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    private fun loadAndPlay(track: LocalTrack) {
        stopTicker()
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
            val player = ensurePlayer()
            volumeRampJob?.cancel()
            val mediaItem = MediaItem.fromUri(Uri.parse(track.uriString))
            player.volume = targetVolume
            player.setMediaItem(mediaItem)
            val speed = _state.value.playbackSpeed
            player.playbackParameters = if (abs(speed - 1.0f) < 0.01f) {
                PlaybackParameters.DEFAULT
            } else {
                PlaybackParameters(speed, 1.0f)
            }
            player.prepare()
            player.playWhenReady = true
            player.play()
            listener.onOfflineTrackStarted(track)
        } catch (e: Exception) {
            Log.w("OfflineAudioPlayer", "Failed to start track uri=${track.uriString}: ${e.message}")
            val msg = context.getString(R.string.offline_playback_error, track.title)
            _state.update { it.copy(isBuffering = false, isPlaying = false, errorMessage = msg) }
            listener.onOfflinePlaybackStateChanged(false)
            listener.onOfflineError(msg)
        }
    }

    private fun logAudioDiagnostics(player: ExoPlayer) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val curVol = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
            val maxVol = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: -1
            Log.d(
                "OfflineAudioPlayer",
                "Ready uri=${_state.value.currentTrack?.uriString} vol=${player.volume} " +
                    "streamMusic=$curVol/$maxVol session=${player.audioSessionId} eqEnabled=$savedEqEnabled",
            )
        } catch (_: Exception) {
            // Ignore diagnostics error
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
                val player = exoPlayer
                if (player != null && player.isPlaying) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.takeIf { it > 0 && it != C.TIME_UNSET }
                        ?: _state.value.durationMs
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
}
