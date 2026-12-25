package com.example

import android.Manifest
import android.app.DownloadManager
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.provider.DocumentsContract
import android.util.Base64
import android.util.Rational
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.example.ui.theme.StreamHubTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Single-activity host managing:
 * - Two persistent WebViews (Music & Movies) that stay alive across all 4 tabs
 * - Offline / Downloaded Music Library (zero-permission SAF + automatic DownloadManager sync)
 * - Favorites & Custom Playlists
 * - Fullscreen landscape video, Picture-in-Picture, back stack, and MediaPlaybackService binding
 */
class MainActivity : ComponentActivity(),
    WebViewConfigurator.TabWebCallbacks,
    MediaPlaybackService.PlaybackCommandListener {

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var repository: LocalMusicRepository
    private lateinit var downloadQueueManager: DownloadQueueManager
    private lateinit var webViewContainer: FrameLayout
    private lateinit var musicWebView: BackgroundFriendlyWebView
    private lateinit var moviesWebView: BackgroundFriendlyWebView
    private lateinit var fullscreenContainer: FrameLayout

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var savedOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    private val uiState = MutableStateFlow(MainUiState())
    private val snackbarHostState = SnackbarHostState()

    private var mediaService: MediaPlaybackService? = null
    private var isServiceBound = false
    private var serviceStateJob: Job? = null
    private var webTelemetryJob: Job? = null
    private var webDspCheckJob: Job? = null
    private var isAdvancedEqVisible = false
    private lateinit var eqRepository: AdvancedEqRepository
    private var notificationPermissionRequested = false
    private var storagePermissionRequested = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                showMessage(getString(R.string.notification_permission_denied))
            }
        }

    // Legacy public-storage write permission for Android 7–9 (API 24–28).
    // On Android 10+ (API 29+), MediaStore writes to Music/StreamHub with zero permissions.
    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                showMessage(getString(R.string.storage_permission_denied))
            }
        }

    // Zero-permission Storage Access Framework picker for local offline audio files
    private val audioPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                lifecycleScope.launch {
                    val count = repository.importAudioUris(uris)
                    if (count > 0) {
                        showMessage(getString(R.string.offline_imported_count, count))
                    }
                }
            }
        }

    // Zero-permission SAF folder picker so Scan Downloads / Import Audio can link multiple folders recursively
    private val scanFolderPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri != null) {
                lifecycleScope.launch {
                    val added = repository.addScanFolderUri(treeUri)
                    val message = if (added > 0) {
                        getString(R.string.offline_scan_folder_added, added)
                    } else {
                        getString(R.string.offline_scan_folder_empty)
                    }
                    val result = snackbarHostState.showSnackbar(
                        message = message,
                        actionLabel = getString(R.string.action_add_another),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        launchScanFolderPicker()
                    }
                }
            }
        }

    // Zero-permission SAF document creator for exporting playlist backups
    private val exportPlaylistsLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                lifecycleScope.launch {
                    try {
                        val count = repository.exportPlaylistsToUri(uri)
                        showMessage(getString(R.string.backup_exported, count))
                    } catch (_: Exception) {
                        showMessage(getString(R.string.backup_export_failed))
                    }
                }
            }
        }

    // Zero-permission SAF document picker for restoring playlist backups
    private val importPlaylistsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                lifecycleScope.launch {
                    try {
                        val count = repository.importPlaylistsFromUri(uri)
                        if (count >= 0) {
                            showMessage(getString(R.string.backup_imported, count))
                        } else {
                            showMessage(getString(R.string.backup_import_failed))
                        }
                    } catch (_: Exception) {
                        showMessage(getString(R.string.backup_import_failed))
                    }
                }
            }
        }

    // SAF launchers for EQ Presets JSON export/import & AutoEQ Headphone Profiles (.txt / .json)
    private val exportEqPresetsLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching {
                        val json = eqRepository.exportPresetsJson()
                        contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                        } ?: error("Cannot open output stream")
                    }.onSuccess {
                        showMessage(getString(R.string.eq_presets_exported))
                    }.onFailure {
                        showMessage(getString(R.string.eq_export_failed))
                    }
                }
            }
        }

    private val importEqPresetsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val count = runCatching {
                        val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                        eqRepository.importPresetsJson(raw)
                    }.getOrDefault(0)
                    if (count > 0) {
                        val all = eqRepository.getAllPresets()
                        uiState.update { it.copy(eqPresets = all) }
                        showMessage(getString(R.string.eq_presets_imported, count))
                    } else {
                        showMessage(getString(R.string.eq_import_failed))
                    }
                }
            }
        }

    private val importAutoEqLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val imported = runCatching {
                        val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                        val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "AutoEQ"
                        eqRepository.importHeadphoneContent(raw, displayName)
                    }.getOrDefault(emptyList())
                    if (imported.isNotEmpty()) {
                        val all = eqRepository.loadHeadphoneProfiles()
                        uiState.update { it.copy(headphoneProfiles = all) }
                        showMessage(getString(R.string.eq_hp_imported, imported.size))
                    } else {
                        showMessage(getString(R.string.eq_import_failed))
                    }
                }
            }
        }

    private val exportHeadphonesLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching {
                        val json = eqRepository.exportHeadphonesJson()
                        contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                        } ?: error("Cannot open output stream")
                    }.onSuccess {
                        showMessage(getString(R.string.eq_hp_exported))
                    }.onFailure {
                        showMessage(getString(R.string.eq_export_failed))
                    }
                }
            }
        }

    private data class ActiveBlobDownload(
        val fileName: String,
        val mimeType: String,
        val tempFile: File,
        val output: FileOutputStream,
    )

    private data class PendingDmDownload(
        val fileName: String,
        val mimeType: String?,
        val isAudio: Boolean,
        val sourceUrl: String = "",
        val userAgent: String = "",
    )

    private val activeBlobDownloads = ConcurrentHashMap<String, ActiveBlobDownload>()
    private val pendingDmDownloads = ConcurrentHashMap<Long, PendingDmDownload>()
    private val activeInternalDownloads = ConcurrentHashMap<String, Job>()

    // Automatically detects completed in-app audio downloads, mirrors them to public Music/StreamHub, and refreshes Offline tab
    private val downloadCompleteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            val pending = if (completedId > 0L) pendingDmDownloads.remove(completedId) else null

            lifecycleScope.launch(Dispatchers.IO) {
                var savedName: String? = null
                var failedName: String? = null
                var shouldFallback = false

                if (completedId > 0L) {
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                    val cursor = dm?.query(DownloadManager.Query().setFilterById(completedId))
                    cursor?.use { c ->
                        if (c.moveToFirst()) {
                            val statusIdx = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
                            val localUriIdx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                            val status = if (statusIdx >= 0) c.getInt(statusIdx) else -1
                            val localUriStr = if (localUriIdx >= 0) c.getString(localUriIdx) else null
                            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                if (pending?.isAudio == true) {
                                    val localFile = resolveDownloadedFile(localUriStr, pending.fileName)
                                    if (localFile != null && localFile.exists() && localFile.length() > 0L &&
                                        !LocalMusicRepository.looksLikeTextErrorPage(localFile)
                                    ) {
                                        downloadQueueManager.markDownloadManagerCompleted(completedId, success = true)
                                        repository.mirrorFileToPublicStorage(localFile, pending.mimeType)
                                        savedName = localFile.name
                                    } else {
                                        shouldFallback = pending.sourceUrl.startsWith("https://")
                                        if (!shouldFallback) {
                                            downloadQueueManager.markDownloadManagerCompleted(completedId, success = false)
                                            failedName = pending.fileName
                                        }
                                    }
                                } else {
                                    downloadQueueManager.markDownloadManagerCompleted(completedId, success = true)
                                }
                            } else if (status == DownloadManager.STATUS_FAILED) {
                                shouldFallback = pending?.isAudio == true && pending.sourceUrl.startsWith("https://")
                                if (!shouldFallback) {
                                    downloadQueueManager.markDownloadManagerCompleted(completedId, success = false)
                                    failedName = pending?.fileName ?: "song"
                                }
                            }
                        }
                    }
                }

                if (shouldFallback && pending != null) {
                    downloadQueueManager.removeItem("dm_$completedId")
                    startInternalAudioDownload(
                        url = pending.sourceUrl,
                        suggestedFileName = pending.fileName,
                        mimeType = pending.mimeType,
                        userAgent = pending.userAgent,
                        contentDispositionHint = null,
                        contentLengthHint = 0L,
                        refererUrl = WebUrlConfig.currentUrl(AppTab.MUSIC),
                    )
                    return@launch
                }

                val added = repository.scanDownloadedMusic()
                when {
                    failedName != null -> showMessage(getString(R.string.download_failed_named, failedName))
                    savedName != null -> showMessage(getString(R.string.download_saved_storage, savedName))
                    added > 0 -> showMessage(getString(R.string.offline_downloads_synced, added))
                }
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val localBinder = service as? MediaPlaybackService.LocalBinder ?: return
            mediaService = localBinder.getService().also { svc ->
                svc.setCommandListener(this@MainActivity)
                svc.applyAdvancedEqSettings(uiState.value.advancedEqSettings)
                svc.setVisualizerActive(isAdvancedEqVisible)
                observeMediaService(svc)
            }
            isServiceBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceStateJob?.cancel()
            mediaService?.setCommandListener(null)
            mediaService = null
            isServiceBound = false
        }
    }

    private val musicBridgeListener = object : WebBridge.BridgeListener {
        override fun onMetadataChanged(title: String, artist: String, album: String, artworkUrl: String) {
            mediaService?.updateMetadata(title, artist, album, artworkUrl)
            uiState.update {
                it.copy(
                    currentTrackTitle = title,
                    currentTrackArtist = artist,
                    currentTrackAlbum = album,
                    isCurrentWebTrackFavorited = repository.isWebTrackFavorited(title, artist),
                )
            }
        }

        override fun onPlaybackStateChanged(isPlaying: Boolean) {
            val keepWarm = isPlaying ||
                uiState.value.outputDevice.isBluetooth ||
                mediaService?.hasActiveWebPlaybackSession() == true
            musicWebView.keepAliveInBackground = keepWarm
            uiState.update { it.copy(isMusicPlaying = isPlaying) }
            if (isPlaying) {
                ensureNotificationPermission()
                ensureServiceStarted()
                if (uiState.value.advancedEqSettings.enabled) {
                    WebBridge.applyDspSettings(musicWebView, uiState.value.advancedEqSettings.toJson().toString())
                }
                scheduleWebDspStatusCheck(musicWebView)
            }
            mediaService?.updatePlaybackState(isPlaying)
        }

        override fun onPositionChanged(positionMs: Long, durationMs: Long) {
            mediaService?.updatePosition(positionMs, durationMs)
        }

        override fun onMusicSidebarAvailabilityChanged(available: Boolean) {
            uiState.update { it.copy(hasMusicDrawer = available) }
        }

        override fun onMusicSidebarOpenChanged(isOpen: Boolean) {
            uiState.update { it.copy(isMusicDrawerOpen = isOpen) }
        }

        override fun onWebFavoriteAction(
            action: String,
            title: String,
            artist: String,
            album: String,
            artworkUrl: String,
            pageUrl: String,
        ) {
            val state = uiState.value
            val resolvedTitle = title.trim().ifBlank { state.currentTrackTitle.trim() }
            if (resolvedTitle.isBlank()) return
            val resolvedArtist = artist.trim().ifBlank { state.currentTrackArtist.trim() }
            val resolvedAlbum = album.trim().ifBlank { state.currentTrackAlbum.trim() }
            val safeUrl = pageUrl.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: musicWebView.url
                ?: WebUrlConfig.currentUrl(AppTab.MUSIC)
            lifecycleScope.launch {
                when (action) {
                    "remove" -> {
                        val removed = repository.removeWebTrackFromFavorites(resolvedTitle, resolvedArtist)
                        if (removed) {
                            showMessage(getString(R.string.playlist_unfavorited))
                        }
                    }
                    "add" -> {
                        val saved = repository.saveWebTrackBookmark(
                            title = resolvedTitle,
                            artist = resolvedArtist,
                            album = resolvedAlbum,
                            url = safeUrl,
                        )
                        if (saved != null) {
                            showMessage(getString(R.string.playlist_favorited))
                        }
                    }
                    else -> {
                        val nowFav = repository.toggleWebTrackFavorite(
                            title = resolvedTitle,
                            artist = resolvedArtist,
                            album = resolvedAlbum,
                            url = safeUrl,
                        )
                        showMessage(
                            getString(if (nowFav) R.string.playlist_favorited else R.string.playlist_unfavorited),
                        )
                    }
                }
            }
        }

        override fun onWebAddToPlaylistAction(
            playlistName: String,
            title: String,
            artist: String,
            album: String,
            artworkUrl: String,
            pageUrl: String,
        ) {
            val state = uiState.value
            val resolvedTitle = title.trim().ifBlank { state.currentTrackTitle.trim() }
            if (playlistName.isBlank() || resolvedTitle.isBlank()) return
            val resolvedArtist = artist.trim().ifBlank { state.currentTrackArtist.trim() }
            val resolvedAlbum = album.trim().ifBlank { state.currentTrackAlbum.trim() }
            val safeUrl = pageUrl.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: musicWebView.url
                ?: WebUrlConfig.currentUrl(AppTab.MUSIC)
            lifecycleScope.launch {
                val result = repository.addWebTrackToNamedPlaylist(
                    playlistName = playlistName,
                    title = resolvedTitle,
                    artist = resolvedArtist,
                    album = resolvedAlbum,
                    url = safeUrl,
                )
                if (result != null) {
                    showMessage(getString(R.string.playlist_added_to, result.first.name))
                }
            }
        }

        override fun onSitePlaylistsSynced(playlistsJson: String) {
            val remote = parseSitePlaylistsJson(playlistsJson)
            if (remote.isEmpty()) return
            lifecycleScope.launch {
                repository.syncSitePlaylists(remote)
            }
        }

        override fun onSitePlaylistTracksSynced(
            playlistName: String,
            playlistUrl: String,
            tracksJson: String,
        ) {
            val tracks = parseSiteTracksJson(tracksJson)
            if (tracks.isEmpty()) return
            lifecycleScope.launch {
                repository.syncSitePlaylistTracks(playlistName, playlistUrl, tracks)
            }
        }

        override fun onBeginBlobDownload(
            downloadId: String,
            fileName: String,
            mimeType: String,
            totalLength: Long,
        ) {
            ensureLegacyStorageWritePermission()
            try {
                val safeName = fileName.ifBlank { "song.mp3" }
                val tempFile = File(cacheDir, "dl_${System.currentTimeMillis()}_${downloadId.hashCode()}.tmp")
                val out = FileOutputStream(tempFile)
                activeBlobDownloads[downloadId] = ActiveBlobDownload(
                    fileName = safeName,
                    mimeType = mimeType,
                    tempFile = tempFile,
                    output = out,
                )
                downloadQueueManager.registerBlobItem(
                    id = downloadId,
                    fileName = safeName,
                    mimeType = mimeType.ifBlank { null },
                    totalBytes = totalLength,
                )
                showMessage(getString(R.string.download_saving, fileName.ifBlank { "song" }))
            } catch (_: Exception) {
                downloadQueueManager.markFailed(downloadId, "init_error")
                showMessage(getString(R.string.download_failed))
            }
        }

        override fun onAppendBlobChunk(downloadId: String, base64Chunk: String) {
            val active = activeBlobDownloads[downloadId] ?: return
            try {
                val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
                synchronized(active.output) {
                    active.output.write(bytes)
                }
                downloadQueueManager.updateBlobProgress(downloadId, bytes.size.toLong())
            } catch (_: Exception) {
                onFailBlobDownload(downloadId, "decode_error")
            }
        }

        override fun onFinishBlobDownload(downloadId: String) {
            val active = activeBlobDownloads.remove(downloadId) ?: return
            val snapshot = uiState.value
            downloadQueueManager.markSaving(downloadId)
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    synchronized(active.output) {
                        active.output.flush()
                        active.output.close()
                    }
                    val savedTrack = repository.saveTempAudioToStorage(
                        tempFile = active.tempFile,
                        requestedFileName = active.fileName,
                        mimeType = active.mimeType.ifBlank { null },
                        titleHint = snapshot.currentTrackTitle,
                        artistHint = snapshot.currentTrackArtist,
                        albumHint = snapshot.currentTrackAlbum,
                    )
                    if (savedTrack != null) {
                        downloadQueueManager.markCompleted(downloadId, savedTrack.title)
                        showMessage(getString(R.string.download_saved_storage, savedTrack.title))
                    } else {
                        downloadQueueManager.markFailed(downloadId, "save_failed")
                        showMessage(getString(R.string.download_failed_named, active.fileName))
                    }
                } catch (_: Exception) {
                    active.tempFile.delete()
                    downloadQueueManager.markFailed(downloadId, "io_error")
                    showMessage(getString(R.string.download_failed_named, active.fileName))
                }
            }
        }

        override fun onFailBlobDownload(downloadId: String, reason: String) {
            val active = activeBlobDownloads.remove(downloadId) ?: return
            try {
                active.output.close()
            } catch (_: Exception) {
                // Ignore
            }
            active.tempFile.delete()
            downloadQueueManager.markFailed(downloadId, reason)
            showMessage(getString(R.string.download_failed_named, active.fileName))
        }

        override fun onDirectAudioDownloadRequested(url: String, fileName: String, mimeType: String) {
            val (safeName, resolvedMime) = WebViewConfigurator.resolveAudioFileNameAndMime(
                url = url,
                suggestedName = fileName.ifBlank { null },
                contentDisposition = null,
                mimeType = mimeType.ifBlank { null },
            )
            val referer = musicWebView.url
                ?.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: WebUrlConfig.currentUrl(AppTab.MUSIC)
            onInternalDownloadRequested(
                url = url,
                fileName = safeName,
                mimeType = resolvedMime,
                userAgent = musicWebView.settings.userAgentString,
                contentDisposition = null,
                contentLength = 0L,
                refererUrl = referer,
                isAudio = true,
            )
        }

        override fun onDownloadUnavailable(reason: String) {
            val messageRes = if (reason == "mse_stream") {
                R.string.download_stream_not_direct
            } else {
                R.string.download_no_audio_source
            }
            showMessage(getString(messageRes))
        }
    }

    private val moviesBridgeListener = object : WebBridge.BridgeListener {
        override fun onMovieVideoStarted() {
            uiState.update { it.copy(isMovieVideoPlaying = true) }
            pauseAllMusicForVideo()
        }

        override fun onMovieVideoPaused() {
            uiState.update { it.copy(isMovieVideoPlaying = false) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        WebUrlConfig.init(this)
        repository = LocalMusicRepository(this)
        eqRepository = AdvancedEqRepository(this)
        val initialEq = eqRepository.loadSettings()
        val initialPresets = eqRepository.getAllPresets()
        val initialHeadphones = eqRepository.loadHeadphoneProfiles()
        uiState.update {
            it.copy(
                advancedEqSettings = initialEq,
                eqPresets = initialPresets,
                headphoneProfiles = initialHeadphones,
                musicUrl = WebUrlConfig.currentUrl(AppTab.MUSIC),
                moviesUrl = WebUrlConfig.currentUrl(AppTab.MOVIES),
                isMusicUrlCustom = WebUrlConfig.isUsingCustomUrl(this, AppTab.MUSIC),
                isMoviesUrlCustom = WebUrlConfig.isUsingCustomUrl(this, AppTab.MOVIES),
            )
        }
        downloadQueueManager = DownloadQueueManager(this, lifecycleScope)
        observeRepository()
        lifecycleScope.launch {
            downloadQueueManager.items.collect { items ->
                uiState.update { it.copy(downloadItems = items) }
            }
        }

        val initialTab = resolveInitialTab(intent, savedInstanceState)

        buildWebViews(savedInstanceState)
        uiState.update { it.copy(selectedTab = initialTab) }
        applyTabVisibility(initialTab)

        ContextCompat.registerReceiver(
            this,
            downloadCompleteReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED,
        )

        bindMediaService()
        setupBackNavigation()

        lifecycleScope.launch {
            repository.scanDownloadedMusic()
        }

        setContent {
            val state by uiState.collectAsState()
            StreamHubTheme {
                StreamHubScreen(
                    uiState = state,
                    webViewContainer = webViewContainer,
                    snackbarHostState = snackbarHostState,
                    onSelectTab = ::selectTab,
                    onReloadActive = ::reloadActiveTab,
                    onHomeActive = ::goHomeActiveTab,
                    onRetryActive = ::retryActiveTab,
                    onToggleMusicSidebar = { WebBridge.toggleMusicSidebar(musicWebView) },
                    onEnterPip = ::enterVideoPipIfPossible,
                    onSetSleepTimer = ::startSleepTimer,
                    onCancelSleepTimer = ::cancelSleepTimer,
                    onToggleFavoriteWebTrack = ::toggleFavoriteWebTrack,
                    onOpenWebTrackPlaylistPicker = ::openWebTrackPlaylistPicker,
                    onDismissWebTrackPlaylistPicker = {
                        uiState.update { it.copy(webPlaylistPickerTrack = null) }
                    },
                    onAddWebTrackToPlaylist = ::addPendingWebTrackToPlaylist,
                    onDownloadCurrentSong = {
                        ensureLegacyStorageWritePermission()
                        WebBridge.requestDownloadCurrentSong(musicWebView)
                    },
                    onImportAudio = ::launchAudioImporter,
                    onImportFolder = ::launchScanFolderPicker,
                    onRemoveLinkedFolder = { uriStr ->
                        lifecycleScope.launch {
                            repository.removeScanFolderUri(uriStr)
                            showMessage(getString(R.string.import_folder_removed))
                        }
                    },
                    onScanDownloads = ::scanDownloadsManually,
                    onCancelDownload = ::cancelDownloadItem,
                    onRetryDownload = ::retryDownloadItem,
                    onRemoveDownload = { item -> downloadQueueManager.removeItem(item.id) },
                    onClearFinishedDownloads = { downloadQueueManager.clearFinished() },
                    onPlayOfflineQueue = ::playOfflineQueue,
                    onShufflePlayOffline = ::shufflePlayOffline,
                    onPlayNext = ::playTrackNext,
                    onAddToQueue = ::addTrackToQueue,
                    onMoveQueueItem = { from, to -> mediaService?.moveOfflineQueueItem(from, to) },
                    onRemoveQueueItem = { idx -> mediaService?.removeOfflineQueueItem(idx) },
                    onJumpToQueueIndex = { idx ->
                        ensureNotificationPermission()
                        ensureServiceStarted()
                        mediaService?.jumpToOfflineQueueIndex(idx)
                    },
                    onEditTrack = ::editTrackMetadata,
                    onToggleOfflinePlayPause = ::toggleOfflinePlayPause,
                    onOfflineNext = { mediaService?.skipOfflineNext() },
                    onOfflinePrevious = { mediaService?.skipOfflinePrevious() },
                    onOfflineSeekTo = { pos -> mediaService?.seekOfflineTo(pos) },
                    onToggleShuffle = { mediaService?.toggleShuffle() },
                    onCycleRepeat = { mediaService?.cycleRepeatMode() },
                    onSelectSpeed = { speed -> mediaService?.setPlaybackSpeed(speed) },
                    onToggleEqualizer = { enabled -> mediaService?.setEqualizerEnabled(enabled) },
                    onSelectEqPreset = { preset -> mediaService?.applyEqualizerPreset(preset) },
                    onEqBandLevelChanged = { bandIdx, levelMb ->
                        mediaService?.setEqualizerBandLevel(bandIdx, levelMb)
                    },
                    onToggleFavoriteTrack = ::toggleFavoriteTrack,
                    onRemoveOfflineTrack = ::removeOfflineTrack,
                    onCreatePlaylist = ::createPlaylist,
                    onAddTrackToPlaylist = ::addTrackToPlaylist,
                    onUpdateBluetoothSettings = { settings ->
                        mediaService?.updateBehaviorSettings(settings)
                        uiState.update { it.copy(bluetoothSettings = settings) }
                    },
                    onOpenBluetoothSettings = ::openSystemBluetoothSettings,
                    onActiveTogglePlayPause = {
                        ensureServiceStarted()
                        mediaService?.toggleActivePlayPause() ?: WebBridge.sendTogglePlayPause(musicWebView)
                    },
                    onActivePrevious = { mediaService?.skipActivePrevious() ?: WebBridge.sendPrevious(musicWebView) },
                    onActiveNext = { mediaService?.skipActiveNext() ?: WebBridge.sendNext(musicWebView) },
                    onActiveSeekBy = { deltaMs -> mediaService?.seekActiveBy(deltaMs) ?: WebBridge.sendSeekBy(musicWebView, deltaMs) },
                    onAdvancedEqVisibilityChanged = ::setAdvancedEqVisible,
                    onUpdateAdvancedEq = ::applyAndPersistAdvancedEq,
                    onApplyEqPreset = { preset ->
                        val cur = uiState.value.advancedEqSettings
                        val next = cur.copy(
                            preampDb = preset.preampDb,
                            graphicBandsDb = preset.bandsDb,
                            selectedPresetId = preset.id,
                            selectedPresetName = preset.name,
                            parametricFilters = preset.parametricFilters.ifEmpty { cur.parametricFilters },
                            bassTuner = preset.bassTuner ?: cur.bassTuner,
                            bassBoost = preset.bassBoost ?: cur.bassBoost,
                            compressor = preset.compressor ?: cur.compressor,
                            stereo = preset.stereo ?: cur.stereo,
                            reverb = preset.reverb ?: cur.reverb,
                        )
                        applyAndPersistAdvancedEq(next)
                    },
                    onSaveCustomEqPreset = { name ->
                        val saved = eqRepository.saveCustomPreset(name, uiState.value.advancedEqSettings)
                        uiState.update {
                            it.copy(
                                eqPresets = eqRepository.getAllPresets(),
                                advancedEqSettings = it.advancedEqSettings.copy(
                                    selectedPresetId = saved.id,
                                    selectedPresetName = saved.name,
                                ),
                            )
                        }
                        eqRepository.saveSettings(uiState.value.advancedEqSettings)
                        showMessage(getString(R.string.eq_preset_saved, saved.name))
                    },
                    onRenameCustomEqPreset = { id, newName ->
                        val all = eqRepository.renameCustomPreset(id, newName)
                        val cur = uiState.value.advancedEqSettings
                        uiState.update {
                            it.copy(
                                eqPresets = all,
                                advancedEqSettings = if (cur.selectedPresetId == id) cur.copy(selectedPresetName = newName) else cur,
                            )
                        }
                    },
                    onDeleteCustomEqPreset = { id ->
                        val all = eqRepository.deleteCustomPreset(id)
                        uiState.update {
                            it.copy(
                                eqPresets = all,
                                advancedEqSettings = if (it.advancedEqSettings.selectedPresetId == id) {
                                    it.advancedEqSettings.copy(selectedPresetId = "preset_custom", selectedPresetName = "Custom")
                                } else it.advancedEqSettings,
                            )
                        }
                        showMessage(getString(R.string.eq_preset_deleted))
                    },
                    onRestoreDefaultEqPresets = {
                        val defaults = eqRepository.restoreDefaultPresets()
                        uiState.update { it.copy(eqPresets = defaults) }
                        showMessage(getString(R.string.eq_presets_restored))
                    },
                    onImportEqPresets = { importEqPresetsLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    onExportEqPresets = { exportEqPresetsLauncher.launch("streamhub_eq_presets.json") },
                    onSelectHeadphoneProfile = { profile ->
                        val next = uiState.value.advancedEqSettings.copy(
                            autoEqEnabled = true,
                            selectedHeadphoneId = profile.id,
                            selectedHeadphoneName = profile.displayName,
                            autoEqPreampDb = profile.preampDb,
                            autoEqFilters = profile.filters,
                        )
                        applyAndPersistAdvancedEq(next)
                    },
                    onClearHeadphoneProfile = {
                        val next = uiState.value.advancedEqSettings.copy(
                            autoEqEnabled = false,
                            selectedHeadphoneId = null,
                            selectedHeadphoneName = "",
                            autoEqPreampDb = 0f,
                            autoEqFilters = emptyList(),
                        )
                        applyAndPersistAdvancedEq(next)
                    },
                    onToggleFavoriteHeadphone = { id ->
                        uiState.update { it.copy(headphoneProfiles = eqRepository.toggleFavoriteHeadphone(id)) }
                    },
                    onDeleteHeadphoneProfile = { id ->
                        val updated = eqRepository.deleteHeadphoneProfile(id)
                        val cur = uiState.value.advancedEqSettings
                        uiState.update { it.copy(headphoneProfiles = updated) }
                        if (cur.selectedHeadphoneId == id) {
                            applyAndPersistAdvancedEq(
                                cur.copy(
                                    autoEqEnabled = false,
                                    selectedHeadphoneId = null,
                                    selectedHeadphoneName = "",
                                    autoEqPreampDb = 0f,
                                    autoEqFilters = emptyList(),
                                )
                            )
                        }
                    },
                    onCreateCustomHeadphoneProfile = { mfg, model ->
                        val cur = uiState.value.advancedEqSettings
                        val hp = HeadphoneProfile(
                            manufacturer = mfg,
                            model = model,
                            source = "Custom",
                            preampDb = cur.preampDb,
                            filters = cur.parametricFilters,
                            isCustom = true,
                        )
                        val updated = eqRepository.addOrUpdateHeadphoneProfile(hp)
                        uiState.update { it.copy(headphoneProfiles = updated) }
                        applyAndPersistAdvancedEq(
                            cur.copy(
                                autoEqEnabled = true,
                                selectedHeadphoneId = hp.id,
                                selectedHeadphoneName = hp.displayName,
                                autoEqPreampDb = hp.preampDb,
                                autoEqFilters = hp.filters,
                            )
                        )
                        showMessage(getString(R.string.eq_hp_saved, hp.displayName))
                    },
                    onImportAutoEq = { importAutoEqLauncher.launch(arrayOf("text/plain", "application/json", "*/*")) },
                    onExportHeadphones = { exportHeadphonesLauncher.launch("streamhub_headphones.json") },
                    onSaveWebUrl = ::saveCustomWebUrl,
                    onResetWebUrl = ::resetCustomWebUrl,
                )
            }
        }

        // Attach fullscreen video overlay AFTER setContent so it renders above the Compose UI
        fullscreenContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        addContentView(
            fullscreenContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val requestedTab = intent.getStringExtra(MediaPlaybackService.EXTRA_OPEN_TAB)
        if (!requestedTab.isNullOrBlank()) {
            selectTab(AppTab.fromId(requestedTab))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SELECTED_TAB, uiState.value.selectedTab.id)
        WebViewConfigurator.saveState(musicWebView, outState, KEY_MUSIC_WEBVIEW_STATE)
        WebViewConfigurator.saveState(moviesWebView, outState, KEY_MOVIES_WEBVIEW_STATE)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        val keepMusicAlive = uiState.value.isMusicPlaying ||
            uiState.value.outputDevice.isBluetooth ||
            mediaService?.hasActiveWebPlaybackSession() == true
        musicWebView.keepAliveInBackground = keepMusicAlive
        if (!keepMusicAlive) {
            musicWebView.onPause()
        }
        if (!isInPictureInPictureMode && !uiState.value.isFullscreen) {
            moviesWebView.evaluateJavascript(
                "(function(){document.querySelectorAll('video').forEach(function(v){try{v.pause();}catch(e){}});})();",
                null,
            )
            moviesWebView.onPause()
        }
    }

    override fun onResume() {
        super.onResume()
        val keepMusicAlive = uiState.value.selectedTab == AppTab.MUSIC ||
            uiState.value.isMusicPlaying ||
            uiState.value.outputDevice.isBluetooth ||
            mediaService?.hasActiveWebPlaybackSession() == true
        if (keepMusicAlive) {
            musicWebView.onResume()
            musicWebView.resumeTimers()
        } else {
            musicWebView.onPause()
        }
        if (uiState.value.selectedTab == AppTab.MOVIES || uiState.value.isFullscreen || isInPictureInPictureMode) {
            moviesWebView.onResume()
        } else {
            moviesWebView.onPause()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (uiState.value.isFullscreen || (uiState.value.selectedTab == AppTab.MOVIES && uiState.value.isMovieVideoPlaying)) {
            enterVideoPipIfPossible()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        uiState.update { it.copy(isInPipMode = isInPictureInPictureMode) }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(downloadCompleteReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered
        }
        downloadQueueManager.release()
        webTelemetryJob?.cancel()
        webDspCheckJob?.cancel()
        if (isServiceBound) {
            serviceStateJob?.cancel()
            mediaService?.setCommandListener(null)
            unbindService(serviceConnection)
            isServiceBound = false
        }
        exitFullscreen()
        (musicWebView.parent as? ViewGroup)?.removeView(musicWebView)
        (moviesWebView.parent as? ViewGroup)?.removeView(moviesWebView)
        musicWebView.destroy()
        moviesWebView.destroy()
        super.onDestroy()
    }

    // ---- WebView setup & tab management ----

    private fun buildWebViews(savedInstanceState: Bundle?) {
        webViewContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
        }

        musicWebView = BackgroundFriendlyWebView(this, keepAliveInBackground = false).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setLayerType(View.LAYER_TYPE_NONE, null)
        }

        moviesWebView = BackgroundFriendlyWebView(this, keepAliveInBackground = false).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setLayerType(View.LAYER_TYPE_NONE, null)
        }

        WebViewConfigurator.configure(
            context = this,
            webView = musicWebView,
            tab = AppTab.MUSIC,
            bridge = WebBridge(musicBridgeListener),
            callbacks = this,
        )
        WebViewConfigurator.configure(
            context = this,
            webView = moviesWebView,
            tab = AppTab.MOVIES,
            bridge = WebBridge(moviesBridgeListener),
            callbacks = this,
        )

        webViewContainer.addView(musicWebView)
        webViewContainer.addView(moviesWebView)

        val musicRestored = WebViewConfigurator.restoreState(
            musicWebView,
            savedInstanceState,
            KEY_MUSIC_WEBVIEW_STATE,
        )
        val restoredMusicHost = musicWebView.url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
        if (!musicRestored || !WebViewConfigurator.isAllowedHost(restoredMusicHost, AppTab.MUSIC)) {
            musicWebView.loadUrl(WebUrlConfig.currentUrl(AppTab.MUSIC))
        }

        val moviesRestored = WebViewConfigurator.restoreState(
            moviesWebView,
            savedInstanceState,
            KEY_MOVIES_WEBVIEW_STATE,
        )
        val restoredMoviesHost = moviesWebView.url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
        if (!moviesRestored || !WebViewConfigurator.isAllowedHost(restoredMoviesHost, AppTab.MOVIES)) {
            moviesWebView.loadUrl(WebUrlConfig.currentUrl(AppTab.MOVIES))
        }
    }

    private fun resolveInitialTab(intent: Intent?, savedInstanceState: Bundle?): AppTab {
        intent?.getStringExtra(MediaPlaybackService.EXTRA_OPEN_TAB)?.let {
            return AppTab.fromId(it)
        }
        savedInstanceState?.getString(KEY_SELECTED_TAB)?.let {
            return AppTab.fromId(it)
        }
        return AppTab.fromId(prefs.getString(KEY_SELECTED_TAB, AppTab.MUSIC.id))
    }

    private fun selectTab(tab: AppTab) {
        if (uiState.value.isFullscreen) {
            exitFullscreen()
        }
        uiState.update { it.copy(selectedTab = tab) }
        prefs.edit().putString(KEY_SELECTED_TAB, tab.id).apply()
        applyTabVisibility(tab)

        if (tab == AppTab.OFFLINE) {
            lifecycleScope.launch { repository.scanDownloadedMusic() }
        }
    }

    private fun applyTabVisibility(tab: AppTab) {
        musicWebView.visibility = if (tab == AppTab.MUSIC) View.VISIBLE else View.GONE
        moviesWebView.visibility = if (tab == AppTab.MOVIES) View.VISIBLE else View.GONE

        if (tab == AppTab.MOVIES) {
            moviesWebView.onResume()
            moviesWebView.postInvalidateOnAnimation()
        } else if (!uiState.value.isFullscreen && !isInPictureInPictureMode) {
            // Release hidden video decoder & ImageReader buffers when Movies tab is not visible
            moviesWebView.evaluateJavascript(
                "(function(){document.querySelectorAll('video').forEach(function(v){try{v.pause();}catch(e){}});})();",
                null,
            )
            moviesWebView.onPause()
        }

        if (tab == AppTab.MUSIC) {
            musicWebView.onResume()
            musicWebView.postInvalidateOnAnimation()
        } else if (!uiState.value.isMusicPlaying) {
            // Pause hidden Music WebView compositor when no web audio is playing to free GL buffers
            musicWebView.onPause()
        }
    }

    private fun activeWebView(): WebView {
        return if (uiState.value.selectedTab == AppTab.MOVIES) moviesWebView else musicWebView
    }

    private fun reloadActiveTab() {
        val tab = uiState.value.selectedTab
        if (!tab.isWebTab) return
        updateTabError(tab, null)
        activeWebView().reload()
    }

    private fun goHomeActiveTab() {
        val tab = uiState.value.selectedTab
        if (!tab.isWebTab) return
        updateTabError(tab, null)
        activeWebView().loadUrl(WebUrlConfig.currentUrl(tab))
    }

    private fun saveCustomWebUrl(tab: AppTab, rawUrl: String): UrlSaveResult {
        val result = WebUrlConfig.saveCustomUrl(this, tab, rawUrl)
        if (result is UrlSaveResult.Success) {
            applyUpdatedTabUrl(tab, result.url)
            showMessage(getString(R.string.settings_url_saved, getString(tab.titleRes)))
        }
        return result
    }

    private fun resetCustomWebUrl(tab: AppTab): String {
        val defaultUrl = WebUrlConfig.resetToDefault(this, tab)
        applyUpdatedTabUrl(tab, defaultUrl)
        showMessage(getString(R.string.settings_url_reset, getString(tab.titleRes)))
        return defaultUrl
    }

    private fun applyUpdatedTabUrl(tab: AppTab, targetUrl: String) {
        updateTabError(tab, null)
        uiState.update { state ->
            when (tab) {
                AppTab.MUSIC -> state.copy(
                    musicUrl = targetUrl,
                    isMusicUrlCustom = WebUrlConfig.isUsingCustomUrl(this, AppTab.MUSIC),
                    hasMusicDrawer = false,
                    isMusicDrawerOpen = false,
                    musicProgress = 0,
                )
                AppTab.MOVIES -> state.copy(
                    moviesUrl = targetUrl,
                    isMoviesUrlCustom = WebUrlConfig.isUsingCustomUrl(this, AppTab.MOVIES),
                    moviesProgress = 0,
                )
                AppTab.OFFLINE -> state
            }
        }
        when (tab) {
            AppTab.MUSIC -> if (::musicWebView.isInitialized) {
                musicWebView.stopLoading()
                musicWebView.loadUrl(targetUrl)
            }
            AppTab.MOVIES -> if (::moviesWebView.isInitialized) {
                moviesWebView.stopLoading()
                moviesWebView.loadUrl(targetUrl)
            }
            AppTab.OFFLINE -> Unit
        }
    }

    private fun retryActiveTab() {
        val tab = uiState.value.selectedTab
        if (!tab.isWebTab) return
        val failedUrl = if (tab == AppTab.MUSIC) uiState.value.musicErrorUrl else uiState.value.moviesErrorUrl
        updateTabError(tab, null)
        if (!failedUrl.isNullOrBlank() && failedUrl.startsWith("https://")) {
            activeWebView().loadUrl(failedUrl)
        } else {
            activeWebView().reload()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (uiState.value.isFullscreen) {
                        exitFullscreen()
                        return
                    }
                    val tab = uiState.value.selectedTab
                    if (tab == AppTab.MUSIC && uiState.value.isMusicDrawerOpen) {
                        WebBridge.closeMusicSidebar(musicWebView)
                        return
                    }
                    if (tab.isWebTab) {
                        val current = activeWebView()
                        if (current.canGoBack()) {
                            current.goBack()
                            return
                        }
                    } else {
                        selectTab(AppTab.MUSIC)
                        return
                    }
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            },
        )
    }

    // ---- Offline library & playlist actions ----

    private fun observeRepository() {
        lifecycleScope.launch {
            launch {
                repository.tracks.collect { tracks ->
                    uiState.update { state ->
                        state.copy(
                            offlineTracks = tracks,
                            isCurrentWebTrackFavorited = repository.isWebTrackFavorited(
                                state.currentTrackTitle,
                                state.currentTrackArtist,
                            ),
                        )
                    }
                }
            }
            launch {
                repository.playlists.collect { playlists ->
                    uiState.update { state ->
                        state.copy(
                            playlists = playlists,
                            isCurrentWebTrackFavorited = repository.isWebTrackFavorited(
                                state.currentTrackTitle,
                                state.currentTrackArtist,
                            ),
                        )
                    }
                }
            }
            launch {
                repository.linkedFolders.collect { folders ->
                    uiState.update { it.copy(linkedFolders = folders) }
                }
            }
        }
    }

    private fun launchAudioImporter() {
        audioPickerLauncher.launch(arrayOf("audio/*"))
    }

    private fun launchScanFolderPicker() {
        val initialUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents",
                    "primary:",
                )
            }.getOrNull()
        } else {
            null
        }
        try {
            scanFolderPickerLauncher.launch(initialUri)
        } catch (_: Exception) {
            showMessage(getString(R.string.offline_scan_select_folder_hint))
        }
    }

    private fun scanDownloadsManually() {
        lifecycleScope.launch {
            val added = repository.scanDownloadedMusic()
            val hasFolders = repository.hasLinkedScanFolders()
            when {
                added > 0 && hasFolders -> {
                    showMessage(getString(R.string.offline_downloads_synced, added))
                }
                added > 0 -> {
                    val result = snackbarHostState.showSnackbar(
                        message = getString(R.string.offline_downloads_synced, added),
                        actionLabel = getString(R.string.action_add_folder),
                        duration = SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        launchScanFolderPicker()
                    }
                }
                !hasFolders -> {
                    showMessage(getString(R.string.offline_scan_select_folder_hint))
                    launchScanFolderPicker()
                }
                else -> {
                    val result = snackbarHostState.showSnackbar(
                        message = getString(R.string.offline_downloads_up_to_date),
                        actionLabel = getString(R.string.action_add_folder),
                        duration = SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        launchScanFolderPicker()
                    }
                }
            }
        }
    }

    private fun playOfflineQueue(tracks: List<LocalTrack>, startIndex: Int) {
        if (tracks.none { it.isPlayableOffline }) return
        ensureNotificationPermission()
        ensureServiceStarted()
        uiState.update { it.copy(isMusicPlaying = false) }
        mediaService?.playOfflineQueue(tracks, startIndex)
    }

    private fun shufflePlayOffline(tracks: List<LocalTrack>) {
        val playable = tracks.filter { it.isPlayableOffline }
        if (playable.isEmpty()) return
        playOfflineQueue(playable.shuffled(), 0)
    }

    private fun toggleOfflinePlayPause() {
        ensureNotificationPermission()
        ensureServiceStarted()
        mediaService?.toggleOfflinePlayPause()
    }

    private fun playTrackNext(track: LocalTrack) {
        ensureNotificationPermission()
        ensureServiceStarted()
        mediaService?.playOfflineNext(track)
        showMessage(getString(R.string.queue_added_next, track.title))
    }

    private fun addTrackToQueue(track: LocalTrack) {
        ensureNotificationPermission()
        ensureServiceStarted()
        mediaService?.addOfflineToQueue(track)
        showMessage(getString(R.string.queue_added_end, track.title))
    }

    private fun editTrackMetadata(track: LocalTrack, title: String, artist: String, album: String) {
        lifecycleScope.launch {
            val updated = repository.updateTrackMetadata(track.id, title, artist, album)
            if (updated != null) {
                mediaService?.syncUpdatedTrackMetadata(updated)
                showMessage(getString(R.string.track_updated))
            }
        }
    }

    private fun cancelDownloadItem(item: DownloadQueueItem) {
        val cancelled = downloadQueueManager.cancelItem(item.id)
        activeInternalDownloads.remove(item.id)?.cancel()
        if (cancelled?.isBlob == true) {
            val active = activeBlobDownloads.remove(item.id)
            if (active != null) {
                try {
                    active.output.close()
                } catch (_: Exception) {
                    // Ignore
                }
                active.tempFile.delete()
            }
        }
    }

    private fun retryDownloadItem(item: DownloadQueueItem) {
        if (!item.canRetry) {
            showMessage(getString(R.string.downloads_retry_unavailable))
            return
        }
        downloadQueueManager.removeItem(item.id)
        if (item.isAudio) {
            onInternalDownloadRequested(
                url = item.sourceUrl,
                fileName = item.fileName,
                mimeType = item.mimeType,
                userAgent = musicWebView.settings.userAgentString,
                contentDisposition = null,
                contentLength = item.totalBytes,
                refererUrl = WebUrlConfig.currentUrl(AppTab.MUSIC),
                isAudio = true,
            )
        } else {
            WebViewConfigurator.enqueueDirectDownload(
                context = this,
                url = item.sourceUrl,
                userAgent = musicWebView.settings.userAgentString,
                contentDisposition = null,
                mimeType = item.mimeType,
                suggestedName = item.fileName,
                forceAudio = false,
                callbacks = this,
            )
        }
    }

    private fun resolveDownloadedFile(localUriStr: String?, fallbackName: String): File? {
        if (!localUriStr.isNullOrBlank()) {
            val parsed = android.net.Uri.parse(localUriStr)
            if ("file".equals(parsed.scheme, ignoreCase = true)) {
                val path = parsed.path
                if (!path.isNullOrBlank()) {
                    val f = File(path)
                    if (f.exists()) return f
                }
            }
        }
        val musicDir = getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        return musicDir?.let { File(it, fallbackName) }?.takeIf { it.exists() }
    }

    private fun startInternalAudioDownload(
        url: String,
        suggestedFileName: String,
        mimeType: String?,
        userAgent: String,
        contentDispositionHint: String?,
        contentLengthHint: Long,
        refererUrl: String,
    ) {
        val queueId = "in_${System.currentTimeMillis()}_${url.hashCode()}"
        val (initialName, initialMime) = WebViewConfigurator.resolveAudioFileNameAndMime(
            url = url,
            suggestedName = suggestedFileName,
            contentDisposition = contentDispositionHint,
            mimeType = mimeType,
        )
        downloadQueueManager.registerInternalItem(
            id = queueId,
            fileName = initialName,
            sourceUrl = url,
            mimeType = initialMime,
            totalBytes = contentLengthHint,
            isAudio = true,
        )
        showMessage(getString(R.string.download_audio_started, initialName))

        val job = lifecycleScope.launch(Dispatchers.IO) {
            try {
                downloadHttpsAudioInternal(
                    queueId = queueId,
                    url = url,
                    suggestedFileName = initialName,
                    mimeType = initialMime,
                    userAgent = userAgent,
                    contentLengthHint = contentLengthHint,
                    refererUrl = refererUrl,
                )
            } finally {
                activeInternalDownloads.remove(queueId)
            }
        }
        activeInternalDownloads[queueId] = job
    }

    private suspend fun downloadHttpsAudioInternal(
        queueId: String,
        url: String,
        suggestedFileName: String,
        mimeType: String?,
        userAgent: String,
        contentLengthHint: Long,
        refererUrl: String,
    ) {
        var tempFile: File? = null
        var conn: javax.net.ssl.HttpsURLConnection? = null
        var activeFileName = suggestedFileName
        try {
            var currentUrl = url
            var redirects = 0
            val safeReferer = refererUrl.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: WebUrlConfig.currentUrl(AppTab.MUSIC)
            while (redirects < 5) {
                kotlin.coroutines.coroutineContext.ensureActive()
                if (!currentUrl.startsWith("https://", ignoreCase = true)) {
                    throw IllegalStateException("Non-HTTPS redirect blocked")
                }
                conn?.disconnect()
                conn = (java.net.URL(currentUrl).openConnection() as javax.net.ssl.HttpsURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = false
                    if (userAgent.isNotBlank()) setRequestProperty("User-Agent", userAgent)
                    val cookies = CookieManager.getInstance().getCookie(currentUrl)
                        ?: CookieManager.getInstance().getCookie(WebUrlConfig.currentUrl(AppTab.MUSIC))
                    if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
                    setRequestProperty("Referer", safeReferer)
                    setRequestProperty("Origin", WebUrlConfig.currentOrigin(AppTab.MUSIC))
                    setRequestProperty("Accept", "audio/*,*/*;q=0.8")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: break
                    currentUrl = java.net.URL(java.net.URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                break
            }

            val activeConn = conn ?: throw IllegalStateException("No connection")
            val contentLength = activeConn.contentLengthLong.takeIf { it > 0L } ?: contentLengthHint.coerceAtLeast(0L)
            val responseDisposition = activeConn.getHeaderField("Content-Disposition")
            val responseMime = activeConn.contentType?.substringBefore(';')?.trim()?.ifBlank { null }
                ?: mimeType
            val (resolvedName, resolvedMime) = WebViewConfigurator.resolveAudioFileNameAndMime(
                url = currentUrl,
                suggestedName = suggestedFileName,
                contentDisposition = responseDisposition,
                mimeType = responseMime,
            )
            activeFileName = resolvedName
            downloadQueueManager.updateItemMeta(
                id = queueId,
                fileName = activeFileName,
                mimeType = resolvedMime,
                totalBytes = contentLength,
            )

            tempFile = File(cacheDir, "dl_${System.currentTimeMillis()}_${queueId.hashCode()}.tmp")
            val buffer = ByteArray(16 * 1024)
            activeConn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloadQueueManager.updateItemProgress(queueId, read.toLong())
                    }
                    output.flush()
                }
            }

            downloadQueueManager.markSaving(queueId)
            val snapshot = uiState.value
            val savedTrack = repository.saveTempAudioToStorage(
                tempFile = tempFile,
                requestedFileName = activeFileName,
                mimeType = resolvedMime,
                titleHint = snapshot.currentTrackTitle,
                artistHint = snapshot.currentTrackArtist,
                albumHint = snapshot.currentTrackAlbum,
            )
            if (savedTrack != null) {
                downloadQueueManager.markCompleted(queueId, savedTrack.title)
                showMessage(getString(R.string.download_saved_storage, savedTrack.title))
            } else {
                downloadQueueManager.markFailed(queueId, "invalid_audio")
                showMessage(getString(R.string.download_failed_named, activeFileName))
            }
        } catch (ce: CancellationException) {
            tempFile?.delete()
            throw ce
        } catch (_: Exception) {
            tempFile?.delete()
            downloadQueueManager.markFailed(queueId, "network_error")
            showMessage(getString(R.string.download_failed_named, activeFileName))
        } finally {
            conn?.disconnect()
        }
    }

    private fun toggleFavoriteWebTrack() {
        val state = uiState.value
        val fallbackUrl = musicWebView.url ?: WebUrlConfig.currentUrl(AppTab.MUSIC)
        WebBridge.readActiveTrack(musicWebView) { liveTitle, liveArtist, liveAlbum, liveUrl ->
            val resolvedTitle = liveTitle.trim().ifBlank { state.currentTrackTitle.trim() }
            if (resolvedTitle.isBlank()) {
                showMessage(getString(R.string.playlist_no_active_web_track))
                return@readActiveTrack
            }
            val resolvedArtist = if (liveTitle.isNotBlank()) liveArtist.trim() else state.currentTrackArtist.trim()
            val resolvedAlbum = if (liveTitle.isNotBlank()) liveAlbum.trim().ifBlank { state.currentTrackAlbum.trim() } else state.currentTrackAlbum.trim()
            val safeUrl = liveUrl.takeIf { it.startsWith("https://", ignoreCase = true) } ?: fallbackUrl
            uiState.update {
                it.copy(
                    currentTrackTitle = resolvedTitle,
                    currentTrackArtist = resolvedArtist,
                    currentTrackAlbum = resolvedAlbum,
                )
            }
            lifecycleScope.launch {
                val nowFav = repository.toggleWebTrackFavorite(
                    title = resolvedTitle,
                    artist = resolvedArtist,
                    album = resolvedAlbum,
                    url = safeUrl,
                )
                mediaService?.setCurrentTrackFavorited(nowFav)
                showMessage(
                    getString(if (nowFav) R.string.playlist_favorited else R.string.playlist_unfavorited),
                )
            }
        }
    }

    private fun openWebTrackPlaylistPicker() {
        val state = uiState.value
        val fallbackUrl = musicWebView.url ?: WebUrlConfig.currentUrl(AppTab.MUSIC)
        WebBridge.readActiveTrack(musicWebView) { liveTitle, liveArtist, liveAlbum, liveUrl ->
            val resolvedTitle = liveTitle.trim().ifBlank { state.currentTrackTitle.trim() }
            if (resolvedTitle.isBlank()) {
                showMessage(getString(R.string.playlist_no_active_web_track))
                return@readActiveTrack
            }
            val resolvedArtist = if (liveTitle.isNotBlank()) liveArtist.trim() else state.currentTrackArtist.trim()
            val resolvedAlbum = if (liveTitle.isNotBlank()) liveAlbum.trim().ifBlank { state.currentTrackAlbum.trim() } else state.currentTrackAlbum.trim()
            val safeUrl = liveUrl.takeIf { it.startsWith("https://", ignoreCase = true) } ?: fallbackUrl
            val pendingTrack = LocalTrack(
                id = "web_pending",
                title = resolvedTitle,
                artist = resolvedArtist.ifBlank { "StreamHub Music" },
                album = resolvedAlbum,
                uriString = safeUrl,
                isDownloaded = false,
                isWebBookmark = true,
            )
            uiState.update {
                it.copy(
                    currentTrackTitle = resolvedTitle,
                    currentTrackArtist = resolvedArtist,
                    currentTrackAlbum = resolvedAlbum,
                    webPlaylistPickerTrack = pendingTrack,
                )
            }
        }
    }

    private fun addPendingWebTrackToPlaylist(playlistId: String, track: LocalTrack) {
        uiState.update { it.copy(webPlaylistPickerTrack = null) }
        lifecycleScope.launch {
            val saved = repository.saveWebTrackBookmark(
                title = track.title,
                artist = track.artist,
                album = track.album,
                url = track.uriString,
                playlistId = playlistId,
            )
            if (saved != null) {
                val name = repository.playlists.value.firstOrNull { it.id == playlistId }?.name ?: "Playlist"
                showMessage(getString(R.string.playlist_added_to, name))
            }
        }
    }

    private fun toggleFavoriteTrack(track: LocalTrack) {
        lifecycleScope.launch {
            val nowFav = repository.toggleFavorite(track.id)
            if (uiState.value.offlinePlayer.currentTrack?.id == track.id) {
                mediaService?.setCurrentTrackFavorited(nowFav)
            }
            showMessage(
                getString(if (nowFav) R.string.playlist_favorited else R.string.playlist_unfavorited),
            )
        }
    }

    private fun removeOfflineTrack(track: LocalTrack) {
        lifecycleScope.launch {
            if (uiState.value.offlinePlayer.currentTrack?.id == track.id) {
                mediaService?.pauseOffline()
            }
            repository.removeTrack(track.id)
            showMessage(getString(R.string.offline_track_removed))
        }
    }

    private fun createPlaylist(name: String) {
        lifecycleScope.launch {
            val created = repository.createPlaylist(name)
            if (created != null) {
                showMessage(getString(R.string.playlist_created, created.name))
            }
        }
    }

    private fun renamePlaylist(playlistId: String, newName: String) {
        lifecycleScope.launch { repository.renamePlaylist(playlistId, newName) }
    }

    private fun deletePlaylist(playlistId: String) {
        lifecycleScope.launch { repository.deletePlaylist(playlistId) }
    }

    private fun addTrackToPlaylist(playlistId: String, track: LocalTrack) {
        lifecycleScope.launch {
            repository.addTrackToPlaylist(playlistId, track.id)
            val name = uiState.value.playlists.firstOrNull { it.id == playlistId }?.name ?: "Playlist"
            showMessage(getString(R.string.playlist_added_to, name))
        }
    }

    private fun addTracksToPlaylist(playlistId: String, trackIds: List<String>) {
        lifecycleScope.launch {
            repository.addTracksToPlaylist(playlistId, trackIds)
            val name = uiState.value.playlists.firstOrNull { it.id == playlistId }?.name ?: "Playlist"
            showMessage(getString(R.string.playlist_added_to, name))
        }
    }

    private fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        lifecycleScope.launch { repository.removeTrackFromPlaylist(playlistId, trackId) }
    }

    private fun openWebTrackInMusic(track: LocalTrack) {
        showMessage(getString(R.string.playlist_web_bookmark_notice))
        selectTab(AppTab.MUSIC)
        if (track.uriString.startsWith("https://") && WebViewConfigurator.isAllowedHost(android.net.Uri.parse(track.uriString).host, AppTab.MUSIC)) {
            if (musicWebView.url != track.uriString) {
                musicWebView.loadUrl(track.uriString)
            }
        }
    }

    private fun openPlaylistInMusic(playlist: Playlist) {
        val url = playlist.sourceUrl.trim()
        selectTab(AppTab.MUSIC)
        if (url.startsWith("https://", ignoreCase = true) &&
            WebViewConfigurator.isAllowedHost(android.net.Uri.parse(url).host, AppTab.MUSIC)
        ) {
            if (musicWebView.url != url) {
                musicWebView.loadUrl(url)
            }
        }
    }

    private fun syncSitePlaylistsManually() {
        WebBridge.syncSitePlaylists(musicWebView, force = true) { json ->
            val remote = parseSitePlaylistsJson(json)
            if (remote.isEmpty()) {
                showMessage(getString(R.string.playlist_sync_empty))
                return@syncSitePlaylists
            }
            lifecycleScope.launch {
                val changed = repository.syncSitePlaylists(remote)
                if (changed > 0) {
                    showMessage(getString(R.string.playlist_synced_count, changed))
                } else {
                    showMessage(getString(R.string.playlist_sync_up_to_date))
                }
            }
        }
    }

    private fun parseSitePlaylistsJson(json: String): List<SitePlaylistInfo> {
        if (json.isBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(json)
            val result = mutableListOf<SitePlaylistInfo>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isBlank()) continue
                result.add(
                    SitePlaylistInfo(
                        name = name,
                        url = obj.optString("url", "").trim(),
                        artworkUrl = obj.optString("artworkUrl", "").trim(),
                        isFavorites = obj.optBoolean("isFavorites", false),
                    ),
                )
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parseSiteTracksJson(json: String): List<SiteTrackInfo> {
        if (json.isBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(json)
            val result = mutableListOf<SiteTrackInfo>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val title = obj.optString("title", "").trim()
                if (title.isBlank()) continue
                result.add(
                    SiteTrackInfo(
                        title = title,
                        artist = obj.optString("artist", "").trim(),
                        album = obj.optString("album", "").trim(),
                        url = obj.optString("url", "").trim(),
                    ),
                )
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // ---- Fullscreen video & PiP ----

    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        savedOrientation = requestedOrientation

        if (uiState.value.selectedTab == AppTab.MOVIES) {
            uiState.update { it.copy(isMovieVideoPlaying = true) }
            pauseAllMusicForVideo()
        }

        fullscreenContainer.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        fullscreenContainer.visibility = View.VISIBLE
        uiState.update { it.copy(isFullscreen = true) }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        hideSystemBars()
    }

    override fun onHideCustomView() {
        exitFullscreen()
    }

    private fun exitFullscreen() {
        val view = customView ?: return
        fullscreenContainer.removeView(view)
        fullscreenContainer.visibility = View.GONE
        customView = null

        try {
            customViewCallback?.onCustomViewHidden()
        } catch (_: Throwable) {
            // Ignore callback errors during teardown
        }
        customViewCallback = null

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = savedOrientation
        showSystemBars()
        uiState.update { it.copy(isFullscreen = false) }
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun showSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun enterVideoPipIfPossible() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        } else {
            showMessage(getString(R.string.pip_not_supported))
        }
    }

    // ---- WebViewConfigurator.TabWebCallbacks ----

    override fun onProgressChanged(tab: AppTab, progress: Int) {
        uiState.update { state ->
            if (tab == AppTab.MUSIC) state.copy(musicProgress = progress)
            else state.copy(moviesProgress = progress)
        }
    }

    override fun onPageError(tab: AppTab, isError: Boolean, failedUrl: String?) {
        updateTabError(tab, if (isError) (failedUrl ?: WebUrlConfig.currentUrl(tab)) else null)
    }

    override fun onRenderProcessGone(tab: AppTab, failedUrl: String?) {
        runOnUiThread {
            if (isFinishing || isDestroyed || !::webViewContainer.isInitialized) return@runOnUiThread
            recreateWebView(tab, failedUrl)
        }
    }

    private fun recreateWebView(tab: AppTab, recoverUrl: String?) {
        val oldView = if (tab == AppTab.MUSIC) musicWebView else moviesWebView
        val oldIndex = webViewContainer.indexOfChild(oldView)
        webViewContainer.removeView(oldView)
        try {
            oldView.stopLoading()
            oldView.destroy()
        } catch (_: Exception) {
            // Best-effort cleanup of terminated WebView renderer
        }

        val freshView = BackgroundFriendlyWebView(this, keepAliveInBackground = false).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setLayerType(View.LAYER_TYPE_NONE, null)
            visibility = if (uiState.value.selectedTab == tab) View.VISIBLE else View.GONE
        }

        val bridge = WebBridge(if (tab == AppTab.MUSIC) musicBridgeListener else moviesBridgeListener)
        WebViewConfigurator.configure(
            context = this,
            webView = freshView,
            tab = tab,
            bridge = bridge,
            callbacks = this,
        )

        if (tab == AppTab.MUSIC) {
            musicWebView = freshView
            uiState.update { it.copy(hasMusicDrawer = false, isMusicDrawerOpen = false, musicProgress = 0) }
        } else {
            moviesWebView = freshView
            uiState.update { it.copy(moviesProgress = 0) }
        }

        if (oldIndex >= 0) {
            webViewContainer.addView(freshView, oldIndex)
        } else {
            webViewContainer.addView(freshView)
        }

        val safeHost = recoverUrl?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
        val targetUrl = if (
            !recoverUrl.isNullOrBlank() &&
            recoverUrl.startsWith("https://", ignoreCase = true) &&
            WebViewConfigurator.isAllowedHost(safeHost, tab)
        ) {
            recoverUrl
        } else {
            WebUrlConfig.currentUrl(tab)
        }
        updateTabError(tab, null)
        freshView.loadUrl(targetUrl)
    }

    override fun onExternalLinkError() {
        showMessage(getString(R.string.external_link_unavailable))
    }

    override fun onBlockedRedirect(tab: AppTab, url: String) {
        showMessage(getString(R.string.blocked_redirect))
    }

    override fun onDownloadEvent(messageRes: Int, fileName: String?, isAudio: Boolean) {
        val message = if (fileName != null) getString(messageRes, fileName) else getString(messageRes)
        showMessage(message)
    }

    override fun onDownloadEnqueued(
        downloadId: Long,
        fileName: String,
        mimeType: String?,
        isAudio: Boolean,
        sourceUrl: String,
    ) {
        if (isAudio) ensureLegacyStorageWritePermission()
        val ua = if (::musicWebView.isInitialized) musicWebView.settings.userAgentString else ""
        pendingDmDownloads[downloadId] = PendingDmDownload(fileName, mimeType, isAudio, sourceUrl, ua)
        downloadQueueManager.registerDownloadManagerItem(
            downloadId = downloadId,
            fileName = fileName,
            sourceUrl = sourceUrl,
            mimeType = mimeType,
            isAudio = isAudio,
        )
    }

    override fun onInternalDownloadRequested(
        url: String,
        fileName: String,
        mimeType: String?,
        userAgent: String?,
        contentDisposition: String?,
        contentLength: Long,
        refererUrl: String,
        isAudio: Boolean,
    ): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) {
            showMessage(getString(R.string.download_failed))
            return true
        }
        if (isAudio) ensureLegacyStorageWritePermission()
        val ua = userAgent?.takeIf { it.isNotBlank() }
            ?: if (::musicWebView.isInitialized) musicWebView.settings.userAgentString else ""
        startInternalAudioDownload(
            url = url,
            suggestedFileName = fileName,
            mimeType = mimeType,
            userAgent = ua,
            contentDispositionHint = contentDisposition,
            contentLengthHint = contentLength,
            refererUrl = refererUrl,
        )
        return true
    }

    override fun onPageFinished(tab: AppTab, view: WebView) {
        if (tab == AppTab.MUSIC) {
            mediaService?.setWebDspHandlingAudio(false)
            WebBridge.applyDspSettings(view, uiState.value.advancedEqSettings.toJson().toString())
            if (uiState.value.advancedEqSettings.enabled) {
                scheduleWebDspStatusCheck(view)
            }
        }
    }

    private fun updateTabError(tab: AppTab, errorUrl: String?) {
        uiState.update { state ->
            if (tab == AppTab.MUSIC) state.copy(musicErrorUrl = errorUrl)
            else state.copy(moviesErrorUrl = errorUrl)
        }
    }

    // ---- MediaPlaybackService binding & commands ----

    private fun bindMediaService() {
        val intent = Intent(this, MediaPlaybackService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun ensureServiceStarted() {
        val intent = Intent(this, MediaPlaybackService::class.java)
        try {
            startService(intent)
        } catch (_: Exception) {
            // Safe fallback if system restricts background service start
        }
    }

    private fun observeMediaService(service: MediaPlaybackService) {
        serviceStateJob?.cancel()
        serviceStateJob = lifecycleScope.launch {
            launch {
                service.sleepTimerRemainingSeconds.collect { remaining ->
                    uiState.update { it.copy(sleepTimerRemainingSeconds = remaining) }
                }
            }
            launch {
                service.outputDevice.collect { device ->
                    musicWebView.keepAliveInBackground = uiState.value.isMusicPlaying ||
                        device.isBluetooth ||
                        service.hasActiveWebPlaybackSession()
                    uiState.update { it.copy(outputDevice = device) }
                }
            }
            launch {
                service.behaviorSettings.collect { settings ->
                    uiState.update { it.copy(bluetoothSettings = settings) }
                }
            }
            launch {
                service.isDucked.collect { ducked ->
                    uiState.update { it.copy(isAudioDucked = ducked) }
                }
            }
            launch {
                service.offlinePlayerState.collect { offlineState ->
                    uiState.update { it.copy(offlinePlayer = offlineState) }
                    if (service.activeSource.value == PlaybackSource.OFFLINE) {
                        val favIds = repository.playlists.value.firstOrNull { it.isFavorites }?.trackIds?.toSet().orEmpty()
                        val isFav = offlineState.currentTrack?.id in favIds
                        service.setCurrentTrackFavorited(isFav)
                    }
                }
            }
            launch {
                service.dspTelemetry.collect { telemetry ->
                    if (uiState.value.offlinePlayer.isPlaying || !uiState.value.isMusicPlaying) {
                        uiState.update { it.copy(dspTelemetry = telemetry) }
                    }
                }
            }
            launch {
                service.systemDspActive.collect { active ->
                    uiState.update { it.copy(systemDspActive = active) }
                }
            }
            launch {
                service.systemDspEngineName.collect { name ->
                    uiState.update { it.copy(systemDspEngineName = name) }
                }
            }
            launch {
                service.activeSource.collect { source ->
                    if (source == PlaybackSource.OFFLINE) {
                        uiState.update { it.copy(isMusicPlaying = false) }
                        val favIds = repository.playlists.value.firstOrNull { it.isFavorites }?.trackIds?.toSet().orEmpty()
                        service.setCurrentTrackFavorited(service.offlinePlayerState.value.currentTrack?.id in favIds)
                    } else if (source == PlaybackSource.WEB_MUSIC) {
                        val track = service.trackState.value
                        service.setCurrentTrackFavorited(repository.isWebTrackFavorited(track.title, track.artist))
                    }
                }
            }
            launch {
                service.trackState.collect { track ->
                    if (service.activeSource.value == PlaybackSource.WEB_MUSIC) {
                        val isFav = repository.isWebTrackFavorited(track.title, track.artist)
                        service.setCurrentTrackFavorited(isFav)
                        uiState.update {
                            it.copy(
                                isMusicPlaying = track.isPlaying,
                                currentTrackTitle = track.title,
                                currentTrackArtist = track.artist,
                                currentTrackAlbum = track.album,
                                isCurrentWebTrackFavorited = isFav,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun pauseAllMusicForVideo() {
        val wasAnyPlaying = uiState.value.isMusicPlaying || uiState.value.offlinePlayer.isPlaying
        if (wasAnyPlaying) {
            mediaService?.pauseForMoviesTab()
            WebBridge.sendPause(musicWebView)
            uiState.update { it.copy(isMusicPlaying = false) }
            showMessage(getString(R.string.music_paused_for_video))
        }
    }

    private fun startSleepTimer(minutes: Int) {
        mediaService?.startSleepTimer(minutes)
        showMessage(getString(R.string.sleep_timer_set, minutes))
    }

    private fun cancelSleepTimer() {
        mediaService?.cancelSleepTimer()
        showMessage(getString(R.string.sleep_timer_cancelled))
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationPermissionRequested) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionRequested = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun ensureLegacyStorageWritePermission() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !storagePermissionRequested) {
            runOnUiThread {
                if (storagePermissionRequested) return@runOnUiThread
                val granted = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    storagePermissionRequested = true
                    storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }
    }

    private fun openSystemBluetoothSettings() {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: Exception) {
            showMessage(getString(R.string.bt_settings_unavailable))
        }
    }

    private fun prepareMusicWebViewForCommand() {
        musicWebView.keepAliveInBackground = true
        musicWebView.onResume()
        musicWebView.resumeTimers()
    }

    override fun onCommandPlay() {
        prepareMusicWebViewForCommand()
        WebBridge.sendPlay(musicWebView)
    }

    override fun onCommandPause() {
        WebBridge.sendPause(musicWebView)
    }

    override fun onCommandToggle() {
        prepareMusicWebViewForCommand()
        WebBridge.sendTogglePlayPause(musicWebView)
    }

    override fun onCommandNext() {
        prepareMusicWebViewForCommand()
        WebBridge.sendNext(musicWebView)
    }

    override fun onCommandPrevious() {
        prepareMusicWebViewForCommand()
        WebBridge.sendPrevious(musicWebView)
    }

    override fun onCommandSeekTo(positionMs: Long) {
        prepareMusicWebViewForCommand()
        WebBridge.sendSeekTo(musicWebView, positionMs)
    }

    override fun onCommandSeekBy(deltaMs: Long) {
        prepareMusicWebViewForCommand()
        WebBridge.sendSeekBy(musicWebView, deltaMs)
    }

    override fun onCommandSetVolume(volume: Float) {
        WebBridge.sendSetVolume(musicWebView, volume)
    }

    override fun onCommandToggleFavorite() {
        val svc = mediaService
        if (svc?.activeSource?.value == PlaybackSource.OFFLINE) {
            val track = uiState.value.offlinePlayer.currentTrack
            if (track != null) {
                toggleFavoriteTrack(track)
            }
        } else {
            toggleFavoriteWebTrack()
        }
    }

    override fun onBluetoothAutoResumed(deviceName: String) {
        showMessage(getString(R.string.bt_auto_resumed, deviceName))
    }

    override fun onSleepTimerExpired() {
        showMessage(getString(R.string.sleep_timer_ended))
    }

    override fun onOfflinePlaybackError(message: String) {
        showMessage(message)
    }

    override fun onOfflinePlaybackStarted() {
        WebBridge.sendPause(musicWebView)
    }

    private fun applyAndPersistAdvancedEq(settings: AdvancedEqSettings) {
        uiState.update { it.copy(advancedEqSettings = settings) }
        eqRepository.saveSettings(settings)
        mediaService?.applyAdvancedEqSettings(settings)
        WebBridge.applyDspSettings(musicWebView, settings.toJson().toString())
        if (settings.enabled && !uiState.value.offlinePlayer.isPlaying) {
            scheduleWebDspStatusCheck(musicWebView)
        }
    }

    private fun scheduleWebDspStatusCheck(webView: WebView) {
        webDspCheckJob?.cancel()
        webDspCheckJob = lifecycleScope.launch {
            kotlinx.coroutines.delay(500L)
            if (uiState.value.offlinePlayer.isPlaying) return@launch
            WebBridge.pollDspTelemetry(webView) { tel ->
                if (!uiState.value.offlinePlayer.isPlaying) {
                    mediaService?.setWebDspHandlingAudio(tel.webAttached && !tel.webCorsBlocked)
                    uiState.update { it.copy(dspTelemetry = tel) }
                }
            }
        }
    }

    private fun setAdvancedEqVisible(visible: Boolean) {
        isAdvancedEqVisible = visible
        mediaService?.setVisualizerActive(visible)
        WebBridge.setDspVisualizerActive(musicWebView, visible)
        webTelemetryJob?.cancel()
        if (visible) {
            // Ensure Web DSP has latest settings when opened
            WebBridge.applyDspSettings(musicWebView, uiState.value.advancedEqSettings.toJson().toString())
            webTelemetryJob = lifecycleScope.launch {
                while (true) {
                    val offlineActive = uiState.value.offlinePlayer.isPlaying
                    if (!offlineActive && (uiState.value.isMusicPlaying || uiState.value.selectedTab == AppTab.MUSIC)) {
                        WebBridge.pollDspTelemetry(musicWebView) { tel ->
                            if (!uiState.value.offlinePlayer.isPlaying) {
                                mediaService?.setWebDspHandlingAudio(tel.webAttached && !tel.webCorsBlocked)
                                uiState.update { it.copy(dspTelemetry = tel) }
                            }
                        }
                    }
                    kotlinx.coroutines.delay(90L)
                }
            }
        }
    }

    private fun showMessage(message: String) {
        lifecycleScope.launch {
            snackbarHostState.showSnackbar(message)
        }
    }

    companion object {
        private const val PREFS_NAME = "streamhub_prefs"
        private const val KEY_SELECTED_TAB = "last_selected_tab"
        private const val KEY_MUSIC_WEBVIEW_STATE = "music_webview_state"
        private const val KEY_MOVIES_WEBVIEW_STATE = "movies_webview_state"
    }
}
