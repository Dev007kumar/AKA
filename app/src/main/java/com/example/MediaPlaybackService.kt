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
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Base64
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
        fun onSleepTimerExpired()
        fun onOfflinePlaybackError(message: String)
        fun onOfflinePlaybackStarted()
    }

    inner class LocalBinder : Binder() {
        fun getService(): MediaPlaybackService = this@MediaPlaybackService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var offlinePlayer: OfflineAudioPlayer

    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var commandListener: PlaybackCommandListener? = null
    private var hasAudioFocus = false
    private var resumeOnFocusGain = false
    private var isForegroundActive = false

    private var currentArtworkKey: String = ""
    private var currentArtworkBitmap: Bitmap? = null
    private var artworkJob: Job? = null
    private var sleepTimerJob: Job? = null

    private val _activeSource = MutableStateFlow(PlaybackSource.NONE)
    val activeSource: StateFlow<PlaybackSource> = _activeSource.asStateFlow()

    private val _trackState = MutableStateFlow(TrackMetadata())
    val trackState: StateFlow<TrackMetadata> = _trackState.asStateFlow()

    private val _sleepTimerRemainingSeconds = MutableStateFlow<Int?>(null)
    val sleepTimerRemainingSeconds: StateFlow<Int?> = _sleepTimerRemainingSeconds.asStateFlow()

    val offlinePlayerState: StateFlow<OfflinePlayerState>
        get() = offlinePlayer.state

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                resumeOnFocusGain = false
                if (isAnythingPlaying()) {
                    dispatchPause()
                }
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    dispatchPlay()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (isAnythingPlaying()) {
                    resumeOnFocusGain = true
                    dispatchPause()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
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
                    resumeOnFocusGain = false
                    requestAudioFocus()
                    dispatchPlay()
                }
                ACTION_PAUSE -> {
                    resumeOnFocusGain = false
                    dispatchPause()
                }
                ACTION_TOGGLE -> {
                    resumeOnFocusGain = false
                    if (!isAnythingPlaying()) {
                        requestAudioFocus()
                    }
                    dispatchToggle()
                }
                ACTION_NEXT -> dispatchNext()
                ACTION_PREVIOUS -> dispatchPrevious()
                ACTION_STOP -> stopPlaybackAndNotification()
            }
        }
        return START_NOT_STICKY
    }

    fun setCommandListener(listener: PlaybackCommandListener?) {
        commandListener = listener
    }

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
    }

    fun cycleRepeatMode() {
        offlinePlayer.cycleRepeatMode()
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

    // ---- OfflineAudioPlayer.Listener ----

    override fun onOfflineTrackStarted(track: LocalTrack) {
        _activeSource.value = PlaybackSource.OFFLINE
        _trackState.value = TrackMetadata(
            title = track.title,
            artist = track.artist,
            album = track.album,
            artworkUrl = track.artworkPath,
            durationMs = track.durationMs,
            positionMs = 0L,
            isPlaying = true,
        )
        loadArtwork(track.artworkPath)
        syncMediaSessionAndNotification()
    }

    override fun onOfflinePlaybackStateChanged(isPlaying: Boolean) {
        if (_activeSource.value != PlaybackSource.OFFLINE && !isPlaying) return
        if (isPlaying) {
            _activeSource.value = PlaybackSource.OFFLINE
        }
        applyPlaybackSideEffects(isPlaying)
    }

    override fun onOfflinePositionChanged(positionMs: Long, durationMs: Long) {
        if (_activeSource.value != PlaybackSource.OFFLINE) return
        _trackState.value = _trackState.value.copy(
            positionMs = positionMs,
            durationMs = if (durationMs > 0) durationMs else _trackState.value.durationMs,
        )
        updatePlaybackStateCompat()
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
        val updated = current.copy(
            title = title.ifBlank { current.title },
            artist = artist.ifBlank { current.artist },
            album = album.ifBlank { current.album },
            artworkUrl = artworkUrl.ifBlank { current.artworkUrl },
        )
        _trackState.value = updated

        if (updated.artworkUrl.isNotBlank() && updated.artworkUrl != currentArtworkKey) {
            loadArtwork(updated.artworkUrl)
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
        applyPlaybackSideEffects(isPlaying)
    }

    fun updatePosition(positionMs: Long, durationMs: Long) {
        if (_activeSource.value == PlaybackSource.OFFLINE) return
        _trackState.value = _trackState.value.copy(
            positionMs = positionMs,
            durationMs = if (durationMs > 0) durationMs else _trackState.value.durationMs,
        )
        updatePlaybackStateCompat()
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
            }
            if (remaining <= 0) {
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
        _sleepTimerRemainingSeconds.value = null
    }

    fun stopPlaybackAndNotification() {
        resumeOnFocusGain = false
        cancelSleepTimer()
        abandonAudioFocus()
        releaseWakeLock()
        offlinePlayer.stop()
        commandListener?.onCommandPause()
        _trackState.value = _trackState.value.copy(isPlaying = false)
        mediaSession.isActive = false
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
    }

    private fun applyPlaybackSideEffects(isPlaying: Boolean) {
        val previous = _trackState.value.isPlaying
        _trackState.value = _trackState.value.copy(isPlaying = isPlaying)

        if (isPlaying) {
            if (!hasAudioFocus) {
                requestAudioFocus()
            }
            acquireWakeLock()
            if (!isForegroundActive || !previous) {
                promoteToForeground()
            }
        } else {
            releaseWakeLock()
            if (!resumeOnFocusGain) {
                abandonAudioFocus()
            }
        }
        syncMediaSessionAndNotification()
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "StreamHubMediaSession").apply {
            setCallback(
                object : MediaSessionCompat.Callback() {
                    override fun onPlay() {
                        resumeOnFocusGain = false
                        requestAudioFocus()
                        dispatchPlay()
                    }

                    override fun onPause() {
                        resumeOnFocusGain = false
                        dispatchPause()
                    }

                    override fun onSkipToNext() = dispatchNext()

                    override fun onSkipToPrevious() = dispatchPrevious()

                    override fun onStop() = stopPlaybackAndNotification()

                    override fun onSeekTo(pos: Long) = dispatchSeekTo(pos)
                },
            )
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS,
            )
            isActive = true
        }
        updateMetadataCompat()
        updatePlaybackStateCompat()
    }

    private fun syncMediaSessionAndNotification() {
        updateMetadataCompat()
        updatePlaybackStateCompat()
        if (isForegroundActive) {
            notificationManager.notify(NOTIFICATION_ID, buildNotification())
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
        currentArtworkBitmap?.let { bmp ->
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bmp)
        }
        mediaSession.setMetadata(builder.build())
    }

    private fun updatePlaybackStateCompat() {
        val state = _trackState.value
        val playbackState = if (state.isPlaying) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SEEK_TO

        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(playbackState, state.positionMs, if (state.isPlaying) 1.0f else 0f)
                .build(),
        )
        mediaSession.isActive = state.isPlaying || state.title.isNotBlank()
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

    private fun buildNotification(): Notification {
        val state = _trackState.value
        val title = state.title.ifBlank { getString(R.string.notification_default_title) }
        val artist = state.artist.ifBlank { getString(R.string.notification_default_artist) }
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
            .setSubText(
                if (_activeSource.value == PlaybackSource.OFFLINE) {
                    getString(R.string.tab_offline)
                } else {
                    state.album.ifBlank { null }
                },
            )
            .setContentIntent(contentIntent)
            .setDeleteIntent(serviceActionIntent(ACTION_STOP, 5))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(state.isPlaying)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(stopAction)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )

        currentArtworkBitmap?.let { builder.setLargeIcon(it) }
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

    private fun loadArtwork(source: String) {
        currentArtworkKey = source
        artworkJob?.cancel()
        if (source.isBlank()) {
            currentArtworkBitmap = null
            syncMediaSessionAndNotification()
            return
        }
        artworkJob = serviceScope.launch {
            val bmp = withContext(Dispatchers.IO) { fetchBitmap(source) }
            if (source == currentArtworkKey) {
                currentArtworkBitmap = bmp
                syncMediaSessionAndNotification()
            }
        }
    }

    private fun fetchBitmap(source: String): Bitmap? {
        return try {
            when {
                source.startsWith("/") -> {
                    val file = File(source)
                    if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                }
                source.startsWith("data:image", ignoreCase = true) -> {
                    val base64Part = source.substringAfter("base64,", "")
                    if (base64Part.isBlank()) return null
                    val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
                source.startsWith("https://", ignoreCase = true) -> {
                    val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 5000
                        instanceFollowRedirects = true
                    }
                    conn.inputStream.use { input ->
                        BitmapFactory.decodeStream(input)
                    }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelSleepTimer()
        artworkJob?.cancel()
        offlinePlayer.release()
        releaseWakeLock()
        abandonAudioFocus()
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
        const val ACTION_STOP = "com.example.action.STOP"
    }
}
