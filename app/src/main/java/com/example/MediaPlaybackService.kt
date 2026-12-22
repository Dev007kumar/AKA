package com.example

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Base64
import android.util.LruCache
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Foreground service handling background music playback for BOTH:
 * - Web Music tab (via WebBridge callbacks)
 * - Offline / Downloaded / Playlist music (via native OfflineAudioPlayer)
 *
 * Manages MediaSessionCompat, lock-screen/headset/Bluetooth buttons, media-style notification,
 * audio focus, partial wake lock, becoming-noisy receiver, and sleep timer.
 */
class MediaPlaybackService : Service(), OfflineAudioPlayer.Listener {

    interface PlaybackCommandListener {
        fun onCommandPlay()
        fun onCommandPause()
        fun onCommandToggle()
        fun onCommandNext()
        fun onCommandPrevious()
        fun onCommandSeekTo(positionMs: Long)
        fun onCommandSeekBy(deltaMs: Long) {}
        fun onCommandSetVolume(volume: Float) {}
        fun onCommandToggleFavorite() {}
        fun onBluetoothAutoResumed(deviceName: String) {}
        fun onSleepTimerExpired()
        fun onOfflinePlaybackError(message: String)
        fun onOfflinePlaybackStarted()
    }

    inner class LocalBinder : Binder() {
        fun getService(): MediaPlaybackService = this@MediaPlaybackService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var offlinePlayer: OfflineAudioPlayer

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var commandListener: PlaybackCommandListener? = null
    private var hasAudioFocus = false
    private var resumeOnFocusGain = false
    private var isForegroundActive = false
    private var pausedByDisconnectAtMs: Long = 0L
    private var lastPlaybackStatePushMs: Long = 0L
    private var lastPushedState: Int = -1
    private var lastPushedSource: PlaybackSource = PlaybackSource.NONE
    private var lastQueueSignature: String = ""
    private var lastNotificationSignature: String = ""
    private var isCurrentTrackFavorited: Boolean = false
    private var lastSubtextMinute: Int = -1

    // Multi-tap headset button state
    private var headsetTapCount = 0
    private val headsetTapRunnable = Runnable {
        val taps = headsetTapCount
        headsetTapCount = 0
        when (taps) {
            1 -> {
                resumeOnFocusGain = false
                if (!isAnythingPlaying()) {
                    requestAudioFocus()
                }
                dispatchToggle()
            }
            2 -> dispatchNext()
            in 3..Int.MAX_VALUE -> dispatchPrevious()
        }
    }

    private var currentArtworkKey: String = ""
    private var failedArtworkKey: String = ""
    private var currentArtworkBitmap: Bitmap? = null
    private var defaultArtworkBitmap: Bitmap? = null
    private val artworkCache = LruCache<String, Bitmap>(ARTWORK_CACHE_MAX_ENTRIES)
    private var artworkJob: Job? = null
    private var sleepTimerJob: Job? = null

    private val _activeSource = MutableStateFlow(PlaybackSource.NONE)
    val activeSource: StateFlow<PlaybackSource> = _activeSource.asStateFlow()

    private val _trackState = MutableStateFlow(TrackMetadata())
    val trackState: StateFlow<TrackMetadata> = _trackState.asStateFlow()

    private val _sleepTimerRemainingSeconds = MutableStateFlow<Int?>(null)
    val sleepTimerRemainingSeconds: StateFlow<Int?> = _sleepTimerRemainingSeconds.asStateFlow()

    private val _outputDevice = MutableStateFlow(AudioOutputInfo())
    val outputDevice: StateFlow<AudioOutputInfo> = _outputDevice.asStateFlow()

    private val _behaviorSettings = MutableStateFlow(PlaybackBehaviorSettings())
    val behaviorSettings: StateFlow<PlaybackBehaviorSettings> = _behaviorSettings.asStateFlow()

    private val _isDucked = MutableStateFlow(false)
    val isDucked: StateFlow<Boolean> = _isDucked.asStateFlow()

    val offlinePlayerState: StateFlow<OfflinePlayerState>
        get() = offlinePlayer.state

    val dspTelemetry: StateFlow<DspTelemetry>
        get() = offlinePlayer.dspTelemetry

    private val systemDsp = SystemGlobalDspEngine()
    private var latestAdvancedEqSettings = AdvancedEqSettings()
    private var webDspHandlingAudio = false
    private val _systemDspEngineName = MutableStateFlow("")
    val systemDspEngineName: StateFlow<String> = _systemDspEngineName.asStateFlow()
    private val _systemDspActive = MutableStateFlow(false)
    val systemDspActive: StateFlow<Boolean> = _systemDspActive.asStateFlow()

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val previous = _outputDevice.value
            val current = detectBestOutputDevice()
            _outputDevice.value = current
            if (current.isExternal && !previous.isExternal) {
                maybeAutoResumeOnReconnect(current)
            }
            syncPlaybackStateNow()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val previous = _outputDevice.value
            val current = detectBestOutputDevice()
            _outputDevice.value = current
            if (previous.isExternal && !current.isExternal && _behaviorSettings.value.pauseOnDisconnect) {
                handleAudioDisconnect()
            }
            syncPlaybackStateNow()
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                if (_behaviorSettings.value.pauseOnDisconnect) {
                    handleAudioDisconnect()
                }
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                if (_isDucked.value) {
                    applyDucking(false)
                }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    dispatchPlay()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (_behaviorSettings.value.smoothDucking && isAnythingPlaying()) {
                    applyDucking(true)
                } else if (isAnythingPlaying()) {
                    resumeOnFocusGain = true
                    dispatchPause()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (isAnythingPlaying()) {
                    resumeOnFocusGain = true
                    dispatchPause()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                pausedByDisconnectAtMs = 0L
                if (_isDucked.value) {
                    applyDucking(false)
                }
                if (isAnythingPlaying()) {
                    dispatchPause()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        offlinePlayer = OfflineAudioPlayer(this, serviceScope, this)

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "StreamHub::MusicPlaybackWakeLock",
        ).apply {
            setReferenceCounted(false)
        }

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiManager != null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager.createWifiLock(mode, "StreamHub::MusicWifiLock").apply {
                setReferenceCounted(false)
            }
        }

        _behaviorSettings.value = loadBehaviorSettings()
        _outputDevice.value = detectBestOutputDevice()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)

        createNotificationChannel()
        initMediaSession()

        ContextCompat.registerReceiver(
            this,
            becomingNoisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            MediaButtonReceiver.handleIntent(mediaSession, intent)
            when (intent.action) {
                ACTION_PLAY -> {
                    pausedByDisconnectAtMs = 0L
                    resumeOnFocusGain = false
                    requestAudioFocus()
                    dispatchPlay()
                }
                ACTION_PAUSE -> {
                    pausedByDisconnectAtMs = 0L
                    resumeOnFocusGain = false
                    dispatchPause()
                }
                ACTION_TOGGLE -> {
                    pausedByDisconnectAtMs = 0L
                    resumeOnFocusGain = false
                    if (!isAnythingPlaying()) {
                        requestAudioFocus()
                    }
                    dispatchToggle()
                }
                ACTION_NEXT -> dispatchNext()
                ACTION_PREVIOUS -> dispatchPrevious()
                ACTION_REWIND -> dispatchSeekBy(-SEEK_STEP_MS)
                ACTION_FAST_FORWARD -> dispatchSeekBy(SEEK_STEP_MS)
                ACTION_TOGGLE_FAVORITE -> commandListener?.onCommandToggleFavorite()
                ACTION_STOP -> stopPlaybackAndNotification()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep playing smoothly in the background if audio is active
        if (!isAnythingPlaying() && pausedByDisconnectAtMs == 0L) {
            stopPlaybackAndNotification()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    fun setCommandListener(listener: PlaybackCommandListener?) {
        commandListener = listener
    }

    fun updateBehaviorSettings(settings: PlaybackBehaviorSettings) {
        _behaviorSettings.value = settings
        saveBehaviorSettings(settings)
        if (!settings.smoothDucking && _isDucked.value) {
            applyDucking(false)
        }
        if (!settings.autoResumeOnReconnect) {
            pausedByDisconnectAtMs = 0L
        }
    }

    fun hasActiveWebPlaybackSession(): Boolean =
        _activeSource.value == PlaybackSource.WEB_MUSIC &&
            (_trackState.value.isPlaying || _trackState.value.title.isNotBlank() || pausedByDisconnectAtMs > 0L)

    fun setCurrentTrackFavorited(isFavorited: Boolean) {
        if (isCurrentTrackFavorited == isFavorited) return
        isCurrentTrackFavorited = isFavorited
        syncPlaybackStateNow()
    }

    fun toggleActivePlayPause() {
        pausedByDisconnectAtMs = 0L
        resumeOnFocusGain = false
        if (!isAnythingPlaying()) {
            requestAudioFocus()
        }
        dispatchToggle()
    }

    fun skipActiveNext() = dispatchNext()
    fun skipActivePrevious() = dispatchPrevious()
    fun seekActiveBy(deltaMs: Long) = dispatchSeekBy(deltaMs)

    // ---- Offline playback API ----

    fun playOfflineQueue(tracks: List<LocalTrack>, startIndex: Int = 0) {
        val playable = tracks.filter { it.isPlayableOffline }
        if (playable.isEmpty()) return
        resumeOnFocusGain = false
        // Pause web music so two audio sources never overlap
        commandListener?.onCommandPause()
        commandListener?.onOfflinePlaybackStarted()
        _activeSource.value = PlaybackSource.OFFLINE
        requestAudioFocus()
        offlinePlayer.playQueue(tracks, startIndex)
    }

    fun toggleOfflinePlayPause() {
        if (_activeSource.value != PlaybackSource.OFFLINE && offlinePlayer.state.value.currentTrack != null) {
            commandListener?.onCommandPause()
            _activeSource.value = PlaybackSource.OFFLINE
        }
        if (!offlinePlayer.state.value.isPlaying) {
            requestAudioFocus()
        }
        offlinePlayer.togglePlayPause()
    }

    fun pauseOffline() {
        offlinePlayer.pause()
    }

    fun seekOfflineTo(positionMs: Long) {
        offlinePlayer.seekTo(positionMs)
    }

    fun skipOfflineNext() {
        if (_activeSource.value != PlaybackSource.OFFLINE) {
            commandListener?.onCommandPause()
            _activeSource.value = PlaybackSource.OFFLINE
        }
        requestAudioFocus()
        offlinePlayer.next()
    }

    fun skipOfflinePrevious() {
        if (_activeSource.value != PlaybackSource.OFFLINE) {
            commandListener?.onCommandPause()
            _activeSource.value = PlaybackSource.OFFLINE
        }
        requestAudioFocus()
        offlinePlayer.previous()
    }

    fun toggleShuffle() {
        offlinePlayer.toggleShuffle()
        syncPlaybackStateNow()
    }

    fun cycleRepeatMode() {
        offlinePlayer.cycleRepeatMode()
        syncPlaybackStateNow()
    }

    fun playOfflineNext(track: LocalTrack) {
        if (offlinePlayer.state.value.currentTrack == null) {
            playOfflineQueue(listOf(track), 0)
        } else {
            offlinePlayer.playNext(track)
        }
    }

    fun addOfflineToQueue(track: LocalTrack) {
        if (offlinePlayer.state.value.currentTrack == null) {
            playOfflineQueue(listOf(track), 0)
        } else {
            offlinePlayer.addToQueue(track)
        }
    }

    fun moveOfflineQueueItem(fromIndex: Int, toIndex: Int) {
        offlinePlayer.moveQueueItem(fromIndex, toIndex)
    }

    fun removeOfflineQueueItem(index: Int) {
        offlinePlayer.removeFromQueue(index)
    }

    fun jumpToOfflineQueueIndex(index: Int) {
        if (_activeSource.value != PlaybackSource.OFFLINE) {
            commandListener?.onCommandPause()
            _activeSource.value = PlaybackSource.OFFLINE
        }
        requestAudioFocus()
        offlinePlayer.jumpToQueueIndex(index)
    }

    fun syncUpdatedTrackMetadata(updated: LocalTrack) {
        offlinePlayer.syncUpdatedTrack(updated)
        if (_activeSource.value == PlaybackSource.OFFLINE && offlinePlayer.state.value.currentTrack?.id == updated.id) {
            _trackState.value = _trackState.value.copy(
                title = updated.title,
                artist = updated.artist,
                album = updated.album,
            )
            syncMediaSessionAndNotification()
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        offlinePlayer.setPlaybackSpeed(speed)
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            updatePlaybackStateCompat(force = true)
        }
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        offlinePlayer.setEqualizerEnabled(enabled)
    }

    fun setEqualizerBandLevel(bandIndex: Int, levelMb: Int) {
        offlinePlayer.setEqualizerBandLevel(bandIndex, levelMb)
    }

    fun applyEqualizerPreset(presetName: String) {
        offlinePlayer.applyEqualizerPreset(presetName)
    }

    fun applyAdvancedEqSettings(settings: AdvancedEqSettings) {
        latestAdvancedEqSettings = settings
        offlinePlayer.applyAdvancedEqSettings(settings)
        syncSystemGlobalDsp()
    }

    fun setWebDspHandlingAudio(handling: Boolean) {
        if (webDspHandlingAudio == handling) return
        webDspHandlingAudio = handling
        syncSystemGlobalDsp()
    }

    private fun syncSystemGlobalDsp() {
        val offlinePlaying = _activeSource.value == PlaybackSource.OFFLINE && offlinePlayer.state.value.isPlaying
        // Process global output mix whenever EQ is enabled and neither ExoPlayer PCM DSP
        // nor same-origin Web Audio DSP is already processing the active stream.
        val shouldProcessGlobal = latestAdvancedEqSettings.enabled && !offlinePlaying && !webDspHandlingAudio
        systemDsp.apply(latestAdvancedEqSettings, shouldProcessGlobal)
        _systemDspActive.value = systemDsp.isActive
        _systemDspEngineName.value = if (systemDsp.isActive) systemDsp.engineName else ""
    }

    fun setVisualizerActive(active: Boolean) {
        offlinePlayer.setVisualizerActive(active)
    }

    // ---- OfflineAudioPlayer.Listener ----

    override fun onOfflineTrackStarted(track: LocalTrack) {
        _activeSource.value = PlaybackSource.OFFLINE
        syncSystemGlobalDsp()
        val artworkSource = track.artworkPath.ifBlank {
            if (track.uriString.startsWith("content://", ignoreCase = true) ||
                track.uriString.startsWith("/")
            ) {
                track.uriString
            } else {
                ""
            }
        }
        _trackState.value = TrackMetadata(
            title = track.title,
            artist = track.artist,
            album = track.album,
            artworkUrl = artworkSource,
            durationMs = track.durationMs,
            positionMs = 0L,
            isPlaying = true,
        )
        loadArtwork(artworkSource, syncImmediately = false)
        syncMediaSessionAndNotification()
    }

    override fun onOfflinePlaybackStateChanged(isPlaying: Boolean) {
        if (_activeSource.value != PlaybackSource.OFFLINE && !isPlaying) return
        if (isPlaying) {
            _activeSource.value = PlaybackSource.OFFLINE
        }
        syncSystemGlobalDsp()
        applyPlaybackSideEffects(isPlaying)
    }

    override fun onOfflinePositionChanged(positionMs: Long, durationMs: Long) {
        if (_activeSource.value != PlaybackSource.OFFLINE) return
        _trackState.value = _trackState.value.copy(
            positionMs = positionMs,
            durationMs = if (durationMs > 0) durationMs else _trackState.value.durationMs,
        )
        updatePlaybackStateCompat(force = false)
    }

    override fun onOfflineError(message: String) {
        commandListener?.onOfflinePlaybackError(message)
    }

    // ---- Web Music playback API ----

    fun updateMetadata(title: String, artist: String, album: String, artworkUrl: String) {
        if (_activeSource.value == PlaybackSource.OFFLINE && offlinePlayer.state.value.isPlaying) {
            return
        }
        val current = _trackState.value
        val trackChanged =
            (title.isNotBlank() && title != current.title) ||
                (artist.isNotBlank() && artist != current.artist)
        val nextArtworkUrl = when {
            artworkUrl.isNotBlank() -> artworkUrl
            trackChanged -> ""
            else -> current.artworkUrl
        }
        val updated = current.copy(
            title = title.ifBlank { current.title },
            artist = artist.ifBlank { current.artist },
            album = album.ifBlank { current.album },
            artworkUrl = nextArtworkUrl,
        )
        _trackState.value = updated

        if (nextArtworkUrl != currentArtworkKey || (trackChanged && nextArtworkUrl.isBlank())) {
            loadArtwork(nextArtworkUrl, syncImmediately = false)
        }
        syncMediaSessionAndNotification()
    }

    fun updatePlaybackState(isPlaying: Boolean) {
        if (isPlaying) {
            if (_activeSource.value == PlaybackSource.OFFLINE && offlinePlayer.state.value.isPlaying) {
                offlinePlayer.pause()
            }
            _activeSource.value = PlaybackSource.WEB_MUSIC
        } else if (_activeSource.value == PlaybackSource.OFFLINE) {
            return
        }
        syncSystemGlobalDsp()
        applyPlaybackSideEffects(isPlaying)
    }

    fun updatePosition(positionMs: Long, durationMs: Long) {
        if (_activeSource.value == PlaybackSource.OFFLINE) return
        _trackState.value = _trackState.value.copy(
            positionMs = positionMs,
            durationMs = if (durationMs > 0) durationMs else _trackState.value.durationMs,
        )
        updatePlaybackStateCompat(force = false)
    }

    /**
     * Pauses BOTH web music and offline music when Movies tab starts video.
     * Clears resumeOnFocusGain so audio does not auto-resume until user presses play.
     */
    fun pauseForMoviesTab() {
        resumeOnFocusGain = false
        abandonAudioFocus()
        if (offlinePlayer.state.value.isPlaying) {
            offlinePlayer.pause()
        }
        commandListener?.onCommandPause()
        applyPlaybackSideEffects(false)
    }

    fun startSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _sleepTimerRemainingSeconds.value = null
            return
        }
        val totalSeconds = minutes * 60
        _sleepTimerRemainingSeconds.value = totalSeconds
        sleepTimerJob = serviceScope.launch {
            var remaining = totalSeconds
            while (remaining > 0 && isActive) {
                delay(1000L)
                remaining--
                _sleepTimerRemainingSeconds.value = remaining
                val minuteBucket = (remaining + 59) / 60
                if (minuteBucket != lastSubtextMinute) {
                    lastSubtextMinute = minuteBucket
                    if (isForegroundActive) {
                        postNotificationIfChanged()
                    }
                }
            }
            if (remaining <= 0) {
                lastSubtextMinute = -1
                _sleepTimerRemainingSeconds.value = null
                resumeOnFocusGain = false
                abandonAudioFocus()
                dispatchPause()
                commandListener?.onSleepTimerExpired()
                applyPlaybackSideEffects(false)
            }
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        lastSubtextMinute = -1
        _sleepTimerRemainingSeconds.value = null
        if (isForegroundActive) {
            postNotificationIfChanged()
        }
    }

    fun stopPlaybackAndNotification() {
        mainHandler.removeCallbacks(headsetTapRunnable)
        headsetTapCount = 0
        pausedByDisconnectAtMs = 0L
        lastNotificationSignature = ""
        resumeOnFocusGain = false
        if (_isDucked.value) {
            applyDucking(false)
        }
        cancelSleepTimer()
        abandonAudioFocus()
        releaseWakeLock()
        releaseWifiLock()
        offlinePlayer.stop()
        commandListener?.onCommandPause()
        _trackState.value = _trackState.value.copy(isPlaying = false)
        mediaSession.isActive = _outputDevice.value.isBluetooth
        if (isForegroundActive) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForegroundActive = false
        }
        notificationManager.cancel(NOTIFICATION_ID)
    }

    // ---- Internal routing ----

    private fun isAnythingPlaying(): Boolean =
        _trackState.value.isPlaying || offlinePlayer.state.value.isPlaying

    private fun dispatchPlay() {
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            offlinePlayer.resume()
        } else {
            commandListener?.onCommandPlay()
        }
    }

    private fun dispatchPause() {
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            offlinePlayer.pause()
        } else {
            commandListener?.onCommandPause()
        }
    }

    private fun dispatchToggle() {
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            offlinePlayer.togglePlayPause()
        } else {
            commandListener?.onCommandToggle()
        }
    }

    private fun dispatchNext() {
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            offlinePlayer.next()
        } else {
            commandListener?.onCommandNext()
        }
    }

    private fun dispatchPrevious() {
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            offlinePlayer.previous()
        } else {
            commandListener?.onCommandPrevious()
        }
    }

    private fun dispatchSeekTo(pos: Long) {
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            offlinePlayer.seekTo(pos)
        } else {
            commandListener?.onCommandSeekTo(pos)
        }
        syncPlaybackStateNow()
    }

    private fun dispatchSeekBy(deltaMs: Long) {
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            offlinePlayer.seekBy(deltaMs)
        } else {
            commandListener?.onCommandSeekBy(deltaMs)
        }
        syncPlaybackStateNow()
    }

    private fun applyDucking(ducked: Boolean) {
        _isDucked.value = ducked
        val targetVol = if (ducked) DUCK_VOLUME else 1.0f
        offlinePlayer.setTargetVolume(targetVol, if (ducked) 180L else 280L)
        commandListener?.onCommandSetVolume(targetVol)
    }

    private fun handleAudioDisconnect() {
        resumeOnFocusGain = false
        if (isAnythingPlaying()) {
            pausedByDisconnectAtMs = SystemClock.elapsedRealtime()
            dispatchPause()
        }
    }

    private fun maybeAutoResumeOnReconnect(newDevice: AudioOutputInfo) {
        if (!_behaviorSettings.value.autoResumeOnReconnect) return
        if (isAnythingPlaying()) return
        val disconnectTime = pausedByDisconnectAtMs
        if (disconnectTime <= 0L) return
        val elapsed = SystemClock.elapsedRealtime() - disconnectTime
        pausedByDisconnectAtMs = 0L
        if (elapsed in 0L..AUTO_RESUME_WINDOW_MS) {
            requestAudioFocus()
            dispatchPlay()
            val label = newDevice.deviceName.ifBlank {
                if (newDevice.isBluetooth) getString(R.string.bt_output_bluetooth)
                else getString(R.string.bt_output_wired)
            }
            commandListener?.onBluetoothAutoResumed(label)
        }
    }

    private fun applyPlaybackSideEffects(isPlaying: Boolean) {
        val previous = _trackState.value.isPlaying
        _trackState.value = _trackState.value.copy(isPlaying = isPlaying)

        if (isPlaying) {
            pausedByDisconnectAtMs = 0L
            if (!hasAudioFocus) {
                requestAudioFocus()
            }
            acquireWakeLock()
            if (_activeSource.value == PlaybackSource.WEB_MUSIC) {
                acquireWifiLock()
            } else {
                releaseWifiLock()
            }
            if (!isForegroundActive || !previous) {
                promoteToForeground()
            }
        } else {
            releaseWakeLock()
            releaseWifiLock()
            if (!resumeOnFocusGain && !_isDucked.value) {
                abandonAudioFocus()
            }
            // Allow smooth swipe-dismiss when paused while keeping the rich card visible
            if (isForegroundActive && previous) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                isForegroundActive = false
            }
        }
        syncMediaSessionAndNotification()
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "StreamHubMediaSession").apply {
            setCallback(
                object : MediaSessionCompat.Callback() {
                    override fun onMediaButtonEvent(mediaButtonEvent: Intent?): Boolean {
                        val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                        } ?: return super.onMediaButtonEvent(mediaButtonEvent)

                        if (keyEvent.action != KeyEvent.ACTION_DOWN) return true
                        return handleMediaKeyEvent(keyEvent)
                    }

                    override fun onPlay() {
                        pausedByDisconnectAtMs = 0L
                        resumeOnFocusGain = false
                        requestAudioFocus()
                        dispatchPlay()
                    }

                    override fun onPause() {
                        pausedByDisconnectAtMs = 0L
                        resumeOnFocusGain = false
                        dispatchPause()
                    }

                    override fun onSkipToNext() = dispatchNext()

                    override fun onSkipToPrevious() = dispatchPrevious()

                    override fun onFastForward() = dispatchSeekBy(SEEK_STEP_MS)

                    override fun onRewind() = dispatchSeekBy(-SEEK_STEP_MS)

                    override fun onStop() = stopPlaybackAndNotification()

                    override fun onSeekTo(pos: Long) = dispatchSeekTo(pos)

                    override fun onSkipToQueueItem(id: Long) {
                        if (_activeSource.value == PlaybackSource.OFFLINE) {
                            jumpToOfflineQueueIndex(id.toInt())
                        }
                    }

                    override fun onCustomAction(action: String?, extras: Bundle?) {
                        when (action) {
                            CUSTOM_ACTION_FAVORITE -> commandListener?.onCommandToggleFavorite()
                            CUSTOM_ACTION_REWIND_10 -> dispatchSeekBy(-SEEK_STEP_MS)
                            CUSTOM_ACTION_FORWARD_10 -> dispatchSeekBy(SEEK_STEP_MS)
                            CUSTOM_ACTION_SHUFFLE -> if (_activeSource.value == PlaybackSource.OFFLINE) {
                                toggleShuffle()
                            }
                            CUSTOM_ACTION_REPEAT -> if (_activeSource.value == PlaybackSource.OFFLINE) {
                                cycleRepeatMode()
                            }
                        }
                    }
                },
            )
            @Suppress("DEPRECATION")
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS or
                    MediaSessionCompat.FLAG_HANDLES_QUEUE_COMMANDS,
            )
            isActive = true
        }
        updateMetadataCompat()
        updatePlaybackStateCompat(force = true)
    }

    private fun handleMediaKeyEvent(event: KeyEvent): Boolean {
        return when (event.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (event.repeatCount > 0) return true
                if (!_behaviorSettings.value.multiTapControls) {
                    toggleActivePlayPause()
                } else {
                    headsetTapCount++
                    mainHandler.removeCallbacks(headsetTapRunnable)
                    mainHandler.postDelayed(headsetTapRunnable, MULTI_TAP_WINDOW_MS)
                }
                true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (event.repeatCount == 0) {
                    pausedByDisconnectAtMs = 0L
                    resumeOnFocusGain = false
                    requestAudioFocus()
                    dispatchPlay()
                }
                true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (event.repeatCount == 0) {
                    pausedByDisconnectAtMs = 0L
                    resumeOnFocusGain = false
                    dispatchPause()
                }
                true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (event.repeatCount == 0) dispatchNext()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (event.repeatCount == 0) dispatchPrevious()
                true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                dispatchSeekBy(SEEK_STEP_MS)
                true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                dispatchSeekBy(-SEEK_STEP_MS)
                true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                stopPlaybackAndNotification()
                true
            }
            else -> false
        }
    }

    private fun syncPlaybackStateNow() {
        updatePlaybackStateCompat(force = true)
        if (isForegroundActive || _trackState.value.title.isNotBlank()) {
            postNotificationIfChanged()
        }
    }

    private fun syncMediaSessionAndNotification() {
        updateMetadataCompat()
        updateQueueCompat()
        updatePlaybackStateCompat(force = true)
        if (isForegroundActive || _trackState.value.title.isNotBlank()) {
            postNotificationIfChanged()
        }
    }

    private fun postNotificationIfChanged() {
        val sig = buildNotificationSignature()
        if (sig == lastNotificationSignature) return
        lastNotificationSignature = sig
        try {
            notificationManager.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: SecurityException) {
            // Ignored if notification permission was revoked
        }
    }

    private fun buildNotificationSignature(): String {
        val state = _trackState.value
        val metadata = getCurrentMediaMetadata()
        val offline = offlinePlayer.state.value
        val sleepMin = _sleepTimerRemainingSeconds.value?.let { (it + 59) / 60 } ?: -1
        val metadataTitle = metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE).orEmpty()
        val metadataArtist = metadata?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST).orEmpty()
        val metadataAlbum = metadata?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM).orEmpty()
        val metadataArtUri = extractArtworkUriFromMetadata(metadata)
        val metadataArtwork = extractArtworkBitmapFromMetadata(metadata)
        val artworkToken = metadataArtwork?.let { "${System.identityHashCode(it)}:${it.generationId}" } ?: "none"
        return buildString {
            append(_activeSource.value.name).append('|')
            append(metadataTitle.ifBlank { state.title }).append('|')
            append(metadataArtist.ifBlank { state.artist }).append('|')
            append(metadataAlbum.ifBlank { state.album }).append('|')
            append(state.isPlaying).append('|')
            append(isCurrentTrackFavorited).append('|')
            append(metadataArtUri.ifBlank { currentArtworkKey }).append('|')
            append(artworkToken).append('|')
            append(offline.currentIndex).append('/').append(offline.queue.size).append('|')
            append(offline.shuffleEnabled).append('|')
            append(offline.repeatMode.name).append('|')
            append(_outputDevice.value.kind.name).append(':').append(_outputDevice.value.deviceName).append('|')
            append(sleepMin)
        }
    }

    private fun updateMetadataCompat() {
        val state = _trackState.value
        val builder = MediaMetadataCompat.Builder()
            .putString(
                MediaMetadataCompat.METADATA_KEY_TITLE,
                state.title.ifBlank { getString(R.string.notification_default_title) },
            )
            .putString(
                MediaMetadataCompat.METADATA_KEY_ARTIST,
                state.artist.ifBlank { getString(R.string.notification_default_artist) },
            )
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, state.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.durationMs)
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            val offline = offlinePlayer.state.value
            if (offline.queue.isNotEmpty() && offline.currentIndex >= 0) {
                builder.putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, (offline.currentIndex + 1).toLong())
                builder.putLong(MediaMetadataCompat.METADATA_KEY_NUM_TRACKS, offline.queue.size.toLong())
            }
        }
        if (state.artworkUrl.isNotBlank()) {
            builder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, state.artworkUrl)
            builder.putString(MediaMetadataCompat.METADATA_KEY_ART_URI, state.artworkUrl)
            builder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, state.artworkUrl)
        }
        // Only attach the current track's loaded bitmap (or default art) to avoid stale cover flashes
        // and keep Binder payloads small with <= 512px bitmaps.
        val art = currentArtworkBitmap ?: getDefaultArtwork()
        art?.let { bmp ->
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bmp)
        }
        mediaSession.setMetadata(builder.build())
    }

    private fun getCurrentMediaMetadata(): MediaMetadataCompat? =
        if (::mediaSession.isInitialized) mediaSession.controller?.metadata else null

    private fun extractArtworkBitmapFromMetadata(metadata: MediaMetadataCompat?): Bitmap? {
        if (metadata == null) return null
        return metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON)
            ?: metadata.description?.iconBitmap
    }

    private fun extractArtworkUriFromMetadata(metadata: MediaMetadataCompat?): String {
        if (metadata == null) return ""
        return metadata.getString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI)
            ?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadataCompat.METADATA_KEY_ART_URI)
                ?.takeIf { it.isNotBlank() }
            ?: metadata.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI)
                ?.takeIf { it.isNotBlank() }
            ?: metadata.description?.iconUri?.toString()?.takeIf { it.isNotBlank() }
            ?: ""
    }

    private fun resolveArtworkFromMetadata(metadata: MediaMetadataCompat?): Bitmap? {
        val bitmapFromMetadata = extractArtworkBitmapFromMetadata(metadata)
        val uriFromMetadata = extractArtworkUriFromMetadata(metadata)

        // If MediaMetadataCompat specifies a dynamic artwork URI that is not yet loaded or cached,
        // kick off background loading without blocking the main thread.
        if (uriFromMetadata.isNotBlank() &&
            uriFromMetadata != currentArtworkKey &&
            uriFromMetadata != failedArtworkKey
        ) {
            loadArtwork(uriFromMetadata, syncImmediately = false)
        }

        return bitmapFromMetadata ?: getDefaultArtwork()
    }

    private fun updateQueueCompat() {
        if (_activeSource.value != PlaybackSource.OFFLINE) {
            if (lastQueueSignature.isNotEmpty()) {
                lastQueueSignature = ""
                mediaSession.setQueue(emptyList())
                mediaSession.setQueueTitle(null)
            }
            return
        }
        val queue = offlinePlayer.state.value.queue
        val signature = queue.joinToString("|") { it.id }
        if (signature == lastQueueSignature) return
        lastQueueSignature = signature
        val items = queue.take(40).mapIndexed { index, track ->
            val desc = MediaDescriptionCompat.Builder()
                .setMediaId(track.id)
                .setTitle(track.title)
                .setSubtitle(track.artist)
                .build()
            MediaSessionCompat.QueueItem(desc, index.toLong())
        }
        mediaSession.setQueue(items)
        mediaSession.setQueueTitle(getString(R.string.action_up_next))
    }

    private fun updatePlaybackStateCompat(force: Boolean = false) {
        val state = _trackState.value
        val playbackState = when {
            _activeSource.value == PlaybackSource.OFFLINE && offlinePlayer.state.value.isBuffering ->
                PlaybackStateCompat.STATE_BUFFERING
            state.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        val now = SystemClock.elapsedRealtime()
        val stateChanged = playbackState != lastPushedState || _activeSource.value != lastPushedSource
        if (!force && !stateChanged && (now - lastPlaybackStatePushMs) < AVRCP_POSITION_PUSH_INTERVAL_MS) {
            return
        }
        lastPlaybackStatePushMs = now
        lastPushedState = playbackState
        lastPushedSource = _activeSource.value

        var actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_REWIND or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SEEK_TO

        val pbBuilder = PlaybackStateCompat.Builder()
        // Primary custom action on Android 13+ media pill: Favorite heart (works on both Web & Offline)
        pbBuilder.addCustomAction(
            PlaybackStateCompat.CustomAction.Builder(
                CUSTOM_ACTION_FAVORITE,
                getString(
                    if (isCurrentTrackFavorited) R.string.notif_action_favorite_remove
                    else R.string.notif_action_favorite_add,
                ),
                if (isCurrentTrackFavorited) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_outline,
            ).build(),
        )
        if (_activeSource.value == PlaybackSource.OFFLINE) {
            actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM
            val offline = offlinePlayer.state.value
            pbBuilder.addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_SHUFFLE,
                    getString(if (offline.shuffleEnabled) R.string.bt_custom_shuffle_on else R.string.bt_custom_shuffle_off),
                    R.drawable.ic_shuffle,
                ).build(),
            )
            val repeatLabel = when (offline.repeatMode) {
                RepeatMode.OFF -> R.string.bt_custom_repeat_off
                RepeatMode.ALL -> R.string.bt_custom_repeat_all
                RepeatMode.ONE -> R.string.bt_custom_repeat_one
            }
            pbBuilder.addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_REPEAT,
                    getString(repeatLabel),
                    if (offline.repeatMode == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
                ).build(),
            )
            if (offline.currentIndex >= 0) {
                pbBuilder.setActiveQueueItemId(offline.currentIndex.toLong())
            }
        } else {
            pbBuilder.addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_REWIND_10,
                    getString(R.string.action_rewind_10),
                    R.drawable.ic_replay_10,
                ).build(),
            )
            pbBuilder.addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_FORWARD_10,
                    getString(R.string.action_forward_10),
                    R.drawable.ic_forward_10,
                ).build(),
            )
        }

        val speed = when {
            !state.isPlaying -> 0f
            _activeSource.value == PlaybackSource.OFFLINE -> offlinePlayer.state.value.playbackSpeed
            else -> 1.0f
        }
        pbBuilder
            .setActions(actions)
            .setState(playbackState, state.positionMs.coerceAtLeast(0L), speed, now)
        mediaSession.setPlaybackState(pbBuilder.build())
        mediaSession.isActive = state.isPlaying || state.title.isNotBlank() || _outputDevice.value.isBluetooth
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundActive = true
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                isForegroundActive = false
            }
        }
    }

    private fun buildNotificationSubText(state: TrackMetadata): String? {
        val parts = mutableListOf<String>()
        val device = _outputDevice.value
        if (device.isBluetooth) {
            parts.add(device.deviceName.ifBlank { getString(R.string.bt_output_bluetooth) })
        } else if (device.kind == AudioOutputKind.WIRED) {
            parts.add(getString(R.string.bt_output_wired))
        } else if (device.kind == AudioOutputKind.USB) {
            parts.add(device.deviceName.ifBlank { getString(R.string.bt_output_usb) })
        }

        val sleepSec = _sleepTimerRemainingSeconds.value
        if (sleepSec != null && sleepSec > 0) {
            val mins = (sleepSec + 59) / 60
            parts.add(getString(R.string.notif_sleep_remaining, "${mins}m"))
        } else if (_activeSource.value == PlaybackSource.OFFLINE) {
            val offline = offlinePlayer.state.value
            if (offline.queue.size > 1 && offline.currentIndex >= 0) {
                parts.add(getString(R.string.notif_track_index, offline.currentIndex + 1, offline.queue.size))
            } else {
                parts.add(getString(R.string.tab_offline))
            }
        } else if (state.album.isNotBlank()) {
            parts.add(state.album)
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" • ")
    }

    private fun buildNotification(): Notification {
        val state = _trackState.value
        val metadata = getCurrentMediaMetadata()
        val metadataTitle = metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE).orEmpty()
        val metadataArtist = metadata?.getString(MediaMetadataCompat.METADATA_KEY_ARTIST).orEmpty()
        val metadataAlbum = metadata?.getString(MediaMetadataCompat.METADATA_KEY_ALBUM).orEmpty()
        val displayState = state.copy(
            title = metadataTitle.ifBlank { state.title },
            artist = metadataArtist.ifBlank { state.artist },
            album = metadataAlbum.ifBlank { state.album },
        )
        val title = displayState.title.ifBlank { getString(R.string.notification_default_title) }
        val artist = displayState.artist.ifBlank { getString(R.string.notification_default_artist) }
        val targetTab = if (_activeSource.value == PlaybackSource.OFFLINE) {
            AppTab.OFFLINE.id
        } else {
            AppTab.MUSIC.id
        }

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TAB, targetTab)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val favoriteAction = NotificationCompat.Action(
            if (isCurrentTrackFavorited) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_outline,
            getString(
                if (isCurrentTrackFavorited) R.string.notif_action_favorite_remove
                else R.string.notif_action_favorite_add,
            ),
            serviceActionIntent(ACTION_TOGGLE_FAVORITE, 6),
        )

        val prevAction = NotificationCompat.Action(
            R.drawable.ic_skip_previous,
            getString(R.string.action_previous),
            serviceActionIntent(ACTION_PREVIOUS, 1),
        )

        val playPauseAction = if (state.isPlaying) {
            NotificationCompat.Action(
                R.drawable.ic_pause,
                getString(R.string.action_pause),
                serviceActionIntent(ACTION_PAUSE, 2),
            )
        } else {
            NotificationCompat.Action(
                R.drawable.ic_play,
                getString(R.string.action_play),
                serviceActionIntent(ACTION_PLAY, 2),
            )
        }

        val nextAction = NotificationCompat.Action(
            R.drawable.ic_skip_next,
            getString(R.string.action_next),
            serviceActionIntent(ACTION_NEXT, 3),
        )

        val stopAction = NotificationCompat.Action(
            R.drawable.ic_stop,
            getString(R.string.action_stop),
            serviceActionIntent(ACTION_STOP, 4),
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText(buildNotificationSubText(displayState))
            .setContentIntent(contentIntent)
            .setDeleteIntent(serviceActionIntent(ACTION_STOP, 5))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setShowWhen(false)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setColorized(true)
            .setLocalOnly(false)
            .setOngoing(state.isPlaying)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(favoriteAction)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(stopAction)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(1, 2, 3),
            )

        val art = resolveArtworkFromMetadata(metadata)
        art?.let { builder.setLargeIcon(it) }
        return builder.build()
    }

    private fun serviceActionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MediaPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun requestAudioFocus(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { audioFocusRequest = it }
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusChangeListener)
        }
        hasAudioFocus = false
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: return
        if (!wl.isHeld) {
            wl.acquire(4L * 60L * 60L * 1000L)
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        if (wl.isHeld) {
            wl.release()
        }
    }

    private fun acquireWifiLock() {
        val wl = wifiLock ?: return
        try {
            if (!wl.isHeld) {
                wl.acquire()
            }
        } catch (_: Exception) {
            // Safe fallback
        }
    }

    private fun releaseWifiLock() {
        val wl = wifiLock ?: return
        try {
            if (wl.isHeld) {
                wl.release()
            }
        } catch (_: Exception) {
            // Safe fallback
        }
    }

    private fun detectBestOutputDevice(): AudioOutputInfo {
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            var bestKind = AudioOutputKind.SPEAKER
            var bestName = ""
            var bestPriority = 0
            for (d in devices) {
                val type = d.type
                val (kind, priority) = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        type == AudioDeviceInfo.TYPE_BLE_BROADCAST -> AudioOutputKind.BLUETOOTH to 110
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER) ->
                        AudioOutputKind.BLUETOOTH to 110
                    type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> AudioOutputKind.BLUETOOTH to 100
                    type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> AudioOutputKind.BLUETOOTH to 80
                    type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioOutputKind.WIRED to 70
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        type == AudioDeviceInfo.TYPE_USB_HEADSET -> AudioOutputKind.USB to 65
                    type == AudioDeviceInfo.TYPE_USB_DEVICE -> AudioOutputKind.USB to 60
                    else -> AudioOutputKind.SPEAKER to 0
                }
                if (priority > bestPriority) {
                    bestPriority = priority
                    bestKind = kind
                    bestName = if (kind == AudioOutputKind.BLUETOOTH || kind == AudioOutputKind.USB) {
                        d.productName?.toString()?.trim().orEmpty()
                            .takeUnless { it.equals(Build.MODEL, ignoreCase = true) }
                            .orEmpty()
                    } else {
                        ""
                    }
                }
            }
            AudioOutputInfo(kind = bestKind, deviceName = bestName)
        } catch (_: Exception) {
            AudioOutputInfo()
        }
    }

    private fun loadBehaviorSettings(): PlaybackBehaviorSettings {
        val p = getSharedPreferences(BT_PREFS_NAME, Context.MODE_PRIVATE)
        return PlaybackBehaviorSettings(
            pauseOnDisconnect = p.getBoolean(KEY_PAUSE_DISCONNECT, true),
            autoResumeOnReconnect = p.getBoolean(KEY_AUTO_RESUME_RECONNECT, true),
            smoothDucking = p.getBoolean(KEY_SMOOTH_DUCKING, true),
            multiTapControls = p.getBoolean(KEY_MULTITAP_CONTROLS, true),
        )
    }

    private fun saveBehaviorSettings(settings: PlaybackBehaviorSettings) {
        getSharedPreferences(BT_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PAUSE_DISCONNECT, settings.pauseOnDisconnect)
            .putBoolean(KEY_AUTO_RESUME_RECONNECT, settings.autoResumeOnReconnect)
            .putBoolean(KEY_SMOOTH_DUCKING, settings.smoothDucking)
            .putBoolean(KEY_MULTITAP_CONTROLS, settings.multiTapControls)
            .apply()
    }

    private fun getDefaultArtwork(): Bitmap? {
        defaultArtworkBitmap?.let { return it }
        return try {
            val opts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeResource(resources, R.drawable.img_default_album_art_1797668232674, opts)
            opts.inSampleSize = calculateInSampleSize(opts.outWidth, opts.outHeight, ARTWORK_MAX_PX)
            opts.inJustDecodeBounds = false
            BitmapFactory.decodeResource(resources, R.drawable.img_default_album_art_1797668232674, opts)
                ?.also { defaultArtworkBitmap = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun loadArtwork(source: String, syncImmediately: Boolean = true) {
        if (source == currentArtworkKey &&
            (currentArtworkBitmap != null || artworkJob?.isActive == true || source == failedArtworkKey)
        ) {
            return
        }
        currentArtworkKey = source
        failedArtworkKey = ""
        artworkJob?.cancel()
        artworkJob = null
        if (source.isBlank()) {
            currentArtworkBitmap = null
            if (syncImmediately) syncMediaSessionAndNotification()
            return
        }
        // Serve instantly from LRU cache to eliminate cover flicker on track changes
        artworkCache.get(source)?.let { cached ->
            currentArtworkBitmap = cached
            if (syncImmediately) syncMediaSessionAndNotification()
            return
        }
        // Clear previous track's bitmap immediately so stale artwork never flashes
        currentArtworkBitmap = null
        if (syncImmediately) {
            syncMediaSessionAndNotification()
        }
        artworkJob = serviceScope.launch {
            val bmp = withContext(Dispatchers.IO) { fetchBitmap(source) }
            if (source != currentArtworkKey) return@launch
            if (bmp != null) {
                artworkCache.put(source, bmp)
                currentArtworkBitmap = bmp
            } else {
                failedArtworkKey = source
                currentArtworkBitmap = null
            }
            syncMediaSessionAndNotification()
        }
    }

    private fun fetchBitmap(source: String): Bitmap? {
        return try {
            val bytes = when {
                source.startsWith("/") -> {
                    val file = File(source)
                    if (!file.exists()) return null
                    if (isLikelyAudioFile(file.name)) {
                        extractEmbeddedArtwork(file.path) ?: return null
                    } else {
                        file.takeIf { it.length() in 1..MAX_ARTWORK_BYTES.toLong() }?.readBytes()
                            ?: extractEmbeddedArtwork(file.path)
                            ?: return null
                    }
                }
                source.startsWith("content://", ignoreCase = true) -> {
                    val uri = Uri.parse(source)
                    val mime = contentResolver.getType(uri).orEmpty()
                    if (mime.startsWith("audio/", ignoreCase = true)) {
                        extractEmbeddedArtwork(uri) ?: return null
                    } else {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            readBytesCapped(stream, MAX_ARTWORK_BYTES)
                        } ?: extractEmbeddedArtwork(uri) ?: return null
                    }
                }
                source.startsWith("data:image", ignoreCase = true) -> {
                    val base64Part = source.substringAfter("base64,", "")
                    if (base64Part.isBlank()) return null
                    Base64.decode(base64Part, Base64.DEFAULT)
                }
                source.startsWith("https://", ignoreCase = true) -> {
                    val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 5000
                        instanceFollowRedirects = true
                    }
                    try {
                        val code = conn.responseCode
                        if (code !in 200..299) return null
                        val contentType = conn.contentType.orEmpty()
                        if (contentType.isNotBlank() &&
                            !contentType.startsWith("image/", ignoreCase = true) &&
                            !contentType.startsWith("application/octet-stream", ignoreCase = true)
                        ) {
                            return null
                        }
                        conn.inputStream.use { readBytesCapped(it, MAX_ARTWORK_BYTES) }
                    } finally {
                        conn.disconnect()
                    }
                }
                else -> return null
            } ?: return null
            decodeSampledBitmap(bytes, ARTWORK_MAX_PX)
        } catch (_: Exception) {
            null
        }
    }

    private fun isLikelyAudioFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in AUDIO_EXTENSIONS
    }

    private fun extractEmbeddedArtwork(path: String): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Safe ignore
            }
        }
    }

    private fun extractEmbeddedArtwork(uri: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            retriever.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Safe ignore
            }
        }
    }

    private fun readBytesCapped(input: java.io.InputStream, maxBytes: Int): ByteArray? {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val w = decoded.width
        val h = decoded.height
        val largest = maxOf(w, h)
        if (largest <= maxDim) return decoded
        val scale = maxDim.toFloat() / largest
        val scaledW = (w * scale).toInt().coerceAtLeast(1)
        val scaledH = (h * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, scaledW, scaledH, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var inSampleSize = 1
        if (width > maxDim || height > maxDim) {
            val halfW = width / 2
            val halfH = height / 2
            while ((halfW / inSampleSize) >= maxDim && (halfH / inSampleSize) >= maxDim) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(headsetTapRunnable)
        cancelSleepTimer()
        artworkJob?.cancel()
        artworkCache.evictAll()
        defaultArtworkBitmap = null
        systemDsp.release()
        offlinePlayer.release()
        releaseWakeLock()
        releaseWifiLock()
        abandonAudioFocus()
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Exception) {
            // Already unregistered
        }
        try {
            unregisterReceiver(becomingNoisyReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered
        }
        mediaSession.isActive = false
        mediaSession.release()
        serviceScope.cancel()
    }

    companion object {
        const val CHANNEL_ID = "streamhub_media_playback"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_OPEN_TAB = "extra_open_tab"

        const val ACTION_PLAY = "com.example.action.PLAY"
        const val ACTION_PAUSE = "com.example.action.PAUSE"
        const val ACTION_TOGGLE = "com.example.action.TOGGLE"
        const val ACTION_NEXT = "com.example.action.NEXT"
        const val ACTION_PREVIOUS = "com.example.action.PREVIOUS"
        const val ACTION_REWIND = "com.example.action.REWIND"
        const val ACTION_FAST_FORWARD = "com.example.action.FAST_FORWARD"
        const val ACTION_TOGGLE_FAVORITE = "com.example.action.TOGGLE_FAVORITE"
        const val ACTION_STOP = "com.example.action.STOP"

        const val CUSTOM_ACTION_FAVORITE = "com.example.custom.FAVORITE"
        const val CUSTOM_ACTION_REWIND_10 = "com.example.custom.REWIND_10"
        const val CUSTOM_ACTION_FORWARD_10 = "com.example.custom.FORWARD_10"
        const val CUSTOM_ACTION_SHUFFLE = "com.example.custom.SHUFFLE"
        const val CUSTOM_ACTION_REPEAT = "com.example.custom.REPEAT"

        private const val BT_PREFS_NAME = "streamhub_bt_prefs"
        private const val KEY_PAUSE_DISCONNECT = "pause_on_disconnect"
        private const val KEY_AUTO_RESUME_RECONNECT = "auto_resume_on_reconnect"
        private const val KEY_SMOOTH_DUCKING = "smooth_ducking"
        private const val KEY_MULTITAP_CONTROLS = "multitap_controls"

        private const val SEEK_STEP_MS = 10_000L
        private const val DUCK_VOLUME = 0.25f
        private const val MULTI_TAP_WINDOW_MS = 380L
        private const val AUTO_RESUME_WINDOW_MS = 15L * 60L * 1000L
        private const val AVRCP_POSITION_PUSH_INTERVAL_MS = 5_000L
        private const val ARTWORK_MAX_PX = 512
        private const val ARTWORK_CACHE_MAX_ENTRIES = 12
        private const val MAX_ARTWORK_BYTES = 5 * 1024 * 1024
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "wav", "opus", "webm", "mkv")
    }
}
