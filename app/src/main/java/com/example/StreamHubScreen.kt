package com.example

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale

data class MainUiState(
    val selectedTab: AppTab = AppTab.MUSIC,
    val musicProgress: Int = 0,
    val moviesProgress: Int = 0,
    val musicErrorUrl: String? = null,
    val moviesErrorUrl: String? = null,
    val isFullscreen: Boolean = false,
    val isInPipMode: Boolean = false,
    val isMovieVideoPlaying: Boolean = false,
    val isMusicPlaying: Boolean = false,
    val currentTrackTitle: String = "",
    val currentTrackArtist: String = "",
    val currentTrackAlbum: String = "",
    val isCurrentWebTrackFavorited: Boolean = false,
    val webPlaylistPickerTrack: LocalTrack? = null,
    val hasMusicDrawer: Boolean = false,
    val isMusicDrawerOpen: Boolean = false,
    val sleepTimerRemainingSeconds: Int? = null,
    val outputDevice: AudioOutputInfo = AudioOutputInfo(),
    val bluetoothSettings: PlaybackBehaviorSettings = PlaybackBehaviorSettings(),
    val isAudioDucked: Boolean = false,
    val offlineTracks: List<LocalTrack> = emptyList(),
    val downloadItems: List<DownloadQueueItem> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val offlinePlayer: OfflinePlayerState = OfflinePlayerState(),
    val advancedEqSettings: AdvancedEqSettings = AdvancedEqSettings(),
    val eqPresets: List<EqPreset> = AdvancedEqRepository.BUILT_IN_PRESETS,
    val headphoneProfiles: List<HeadphoneProfile> = emptyList(),
    val dspTelemetry: DspTelemetry = DspTelemetry(),
    val systemDspActive: Boolean = false,
    val systemDspEngineName: String = "",
    val linkedFolders: List<LinkedMusicFolder> = emptyList(),
    val musicUrl: String = AppTab.MUSIC.url,
    val moviesUrl: String = AppTab.MOVIES.url,
    val isMusicUrlCustom: Boolean = false,
    val isMoviesUrlCustom: Boolean = false,
)

@Composable
fun StreamHubScreen(
    uiState: MainUiState,
    webViewContainer: FrameLayout,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (AppTab) -> Unit,
    onReloadActive: () -> Unit,
    onHomeActive: () -> Unit,
    onRetryActive: () -> Unit,
    onToggleMusicSidebar: () -> Unit,
    onEnterPip: () -> Unit,
    onSetSleepTimer: (Int) -> Unit,
    onCancelSleepTimer: () -> Unit,
    onToggleFavoriteWebTrack: () -> Unit,
    onOpenWebTrackPlaylistPicker: () -> Unit,
    onDismissWebTrackPlaylistPicker: () -> Unit,
    onAddWebTrackToPlaylist: (String, LocalTrack) -> Unit,
    onDownloadCurrentSong: () -> Unit,
    onImportAudio: () -> Unit,
    onImportFolder: () -> Unit = {},
    onRemoveLinkedFolder: (String) -> Unit = {},
    onScanDownloads: () -> Unit,
    onCancelDownload: (DownloadQueueItem) -> Unit,
    onRetryDownload: (DownloadQueueItem) -> Unit,
    onRemoveDownload: (DownloadQueueItem) -> Unit,
    onClearFinishedDownloads: () -> Unit,
    onPlayOfflineQueue: (List<LocalTrack>, Int) -> Unit,
    onShufflePlayOffline: (List<LocalTrack>) -> Unit,
    onPlayNext: (LocalTrack) -> Unit,
    onAddToQueue: (LocalTrack) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveQueueItem: (Int) -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onEditTrack: (LocalTrack, String, String, String) -> Unit,
    onToggleOfflinePlayPause: () -> Unit,
    onOfflineNext: () -> Unit,
    onOfflinePrevious: () -> Unit,
    onOfflineSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onToggleEqualizer: (Boolean) -> Unit,
    onSelectEqPreset: (String) -> Unit,
    onEqBandLevelChanged: (Int, Int) -> Unit,
    onToggleFavoriteTrack: (LocalTrack) -> Unit,
    onRemoveOfflineTrack: (LocalTrack) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onAddTrackToPlaylist: (String, LocalTrack) -> Unit,
    onUpdateBluetoothSettings: (PlaybackBehaviorSettings) -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onActiveTogglePlayPause: () -> Unit,
    onActivePrevious: () -> Unit,
    onActiveNext: () -> Unit,
    onActiveSeekBy: (Long) -> Unit,
    onAdvancedEqVisibilityChanged: (Boolean) -> Unit = {},
    onUpdateAdvancedEq: (AdvancedEqSettings) -> Unit = {},
    onApplyEqPreset: (EqPreset) -> Unit = {},
    onSaveCustomEqPreset: (String) -> Unit = {},
    onRenameCustomEqPreset: (String, String) -> Unit = { _, _ -> },
    onDeleteCustomEqPreset: (String) -> Unit = {},
    onRestoreDefaultEqPresets: () -> Unit = {},
    onImportEqPresets: () -> Unit = {},
    onExportEqPresets: () -> Unit = {},
    onSelectHeadphoneProfile: (HeadphoneProfile) -> Unit = {},
    onClearHeadphoneProfile: () -> Unit = {},
    onToggleFavoriteHeadphone: (String) -> Unit = {},
    onDeleteHeadphoneProfile: (String) -> Unit = {},
    onCreateCustomHeadphoneProfile: (String, String) -> Unit = { _, _ -> },
    onImportAutoEq: () -> Unit = {},
    onExportHeadphones: () -> Unit = {},
    onSaveWebUrl: (AppTab, String) -> UrlSaveResult = { tab, _ -> UrlSaveResult.Success(tab.url) },
    onResetWebUrl: (AppTab) -> String = { it.url },
) {
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var showBluetoothSheet by remember { mutableStateOf(false) }
    var showImportSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showNowPlayingSheet by remember { mutableStateOf(false) }
    var showUpNextSheet by remember { mutableStateOf(false) }
    var showEffectsSheet by remember { mutableStateOf(false) }
    var showAdvancedEqScreen by remember { mutableStateOf(false) }
    var editTrackTarget by remember { mutableStateOf<LocalTrack?>(null) }
    var playlistTargetTrack by remember { mutableStateOf<LocalTrack?>(null) }
    var showQuickCreatePlaylist by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(showAdvancedEqScreen) {
        onAdvancedEqVisibilityChanged(showAdvancedEqScreen)
    }

    val activeDownloadCount = remember(uiState.downloadItems) {
        uiState.downloadItems.count { it.isActive }
    }

    val favoriteIds = remember(uiState.playlists) {
        uiState.playlists.firstOrNull { it.isFavorites }?.trackIds?.toSet().orEmpty()
    }

    val showChrome = !uiState.isFullscreen && !uiState.isInPipMode
    val activeProgress = when (uiState.selectedTab) {
        AppTab.MUSIC -> uiState.musicProgress
        AppTab.MOVIES -> uiState.moviesProgress
        else -> 0
    }
    val activeErrorUrl = when (uiState.selectedTab) {
        AppTab.MUSIC -> uiState.musicErrorUrl
        AppTab.MOVIES -> uiState.moviesErrorUrl
        else -> null
    }
    val showMiniPlayer = showChrome &&
        uiState.offlinePlayer.currentTrack != null &&
        uiState.selectedTab != AppTab.MOVIES

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp && showChrome

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (showChrome && !useNavigationRail) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (showMiniPlayer) {
                            OfflineMiniPlayer(
                                playerState = uiState.offlinePlayer,
                                onOpenSheet = { showNowPlayingSheet = true },
                                onPrevious = onOfflinePrevious,
                                onTogglePlayPause = onToggleOfflinePlayPause,
                                onNext = onOfflineNext,
                            )
                        }
                        StreamHubBottomBar(
                            selectedTab = uiState.selectedTab,
                            isWebMusicPlaying = uiState.isMusicPlaying,
                            isOfflinePlaying = uiState.offlinePlayer.isPlaying,
                            activeDownloadCount = activeDownloadCount,
                            onSelectTab = onSelectTab,
                        )
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavigationRail) {
                    StreamHubNavRail(
                        selectedTab = uiState.selectedTab,
                        isWebMusicPlaying = uiState.isMusicPlaying,
                        isOfflinePlaying = uiState.offlinePlayer.isPlaying,
                        activeDownloadCount = activeDownloadCount,
                        onSelectTab = onSelectTab,
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    if (showChrome) {
                        StreamHubTopBar(
                            selectedTab = uiState.selectedTab,
                            progress = activeProgress,
                            hasNavRail = useNavigationRail,
                            hasMusicDrawer = uiState.hasMusicDrawer,
                            isMusicDrawerOpen = uiState.isMusicDrawerOpen,
                            isMusicPlaying = uiState.isMusicPlaying,
                            isOfflinePlaying = uiState.offlinePlayer.isPlaying,
                            isMovieVideoPlaying = uiState.isMovieVideoPlaying,
                            isCurrentWebTrackFavorited = uiState.isCurrentWebTrackFavorited,
                            sleepTimerRemainingSeconds = uiState.sleepTimerRemainingSeconds,
                            outputDevice = uiState.outputDevice,
                            advancedEqEnabled = uiState.advancedEqSettings.enabled,
                            activeHost = when (uiState.selectedTab) {
                                AppTab.MUSIC -> WebUrlConfig.hostFromUrl(uiState.musicUrl, AppTab.MUSIC.baseHost)
                                AppTab.MOVIES -> WebUrlConfig.hostFromUrl(uiState.moviesUrl, AppTab.MOVIES.baseHost)
                                AppTab.OFFLINE -> AppTab.OFFLINE.baseHost
                            },
                            onReload = onReloadActive,
                            onHome = onHomeActive,
                            onToggleMusicSidebar = onToggleMusicSidebar,
                            onOpenSleepTimer = { showSleepTimerDialog = true },
                            onOpenBluetoothControls = { showBluetoothSheet = true },
                            onOpenAdvancedEq = { showAdvancedEqScreen = true },
                            onOpenSettings = { showSettingsSheet = true },
                            onToggleFavoriteWebTrack = onToggleFavoriteWebTrack,
                            onAddWebTrackToPlaylist = onOpenWebTrackPlaylistPicker,
                            onDownloadCurrentSong = onDownloadCurrentSong,
                            onImportAudio = { showImportSheet = true },
                            onScanDownloads = onScanDownloads,
                            onEnterPip = onEnterPip,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background)
                            .then(
                                if (showChrome) {
                                    Modifier.windowInsetsPadding(
                                        WindowInsets.displayCutout.only(
                                            if (useNavigationRail) WindowInsetsSides.End else WindowInsetsSides.Horizontal,
                                        ),
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        // ALWAYS keep the WebView container attached so Music & Movies never reload
                        AndroidView(
                            factory = {
                                (webViewContainer.parent as? ViewGroup)?.removeView(webViewContainer)
                                webViewContainer
                            },
                            modifier = Modifier.fillMaxSize(),
                        )

                        // Offline / error overlay over failing active WebView tab
                        androidx.compose.animation.AnimatedVisibility(
                            visible = activeErrorUrl != null && showChrome && uiState.selectedTab.isWebTab,
                            enter = fadeIn(tween(220)),
                            exit = fadeOut(tween(180)),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            OfflineErrorOverlay(
                                failedUrl = activeErrorUrl ?: when (uiState.selectedTab) {
                                    AppTab.MUSIC -> uiState.musicUrl
                                    AppTab.MOVIES -> uiState.moviesUrl
                                    AppTab.OFFLINE -> ""
                                },
                                onRetry = onRetryActive,
                                onOpenSettings = { showSettingsSheet = true },
                            )
                        }

                        // Offline Music Library overlay
                        if (uiState.selectedTab == AppTab.OFFLINE && showChrome) {
                            OfflineMusicScreen(
                                tracks = uiState.offlineTracks,
                                downloadItems = uiState.downloadItems,
                                favoriteIds = favoriteIds,
                                currentPlayingTrackId = uiState.offlinePlayer.currentTrack?.id,
                                isOfflinePlaying = uiState.offlinePlayer.isPlaying,
                                onPlayQueue = onPlayOfflineQueue,
                                onShufflePlay = onShufflePlayOffline,
                                onPlayNext = onPlayNext,
                                onAddToQueue = onAddToQueue,
                                onEditTrack = { track -> editTrackTarget = track },
                                onImportAudio = { showImportSheet = true },
                                onScanDownloads = onScanDownloads,
                                onCancelDownload = onCancelDownload,
                                onRetryDownload = onRetryDownload,
                                onRemoveDownload = onRemoveDownload,
                                onClearFinishedDownloads = onClearFinishedDownloads,
                                onToggleFavorite = onToggleFavoriteTrack,
                                onAddToPlaylist = { track -> playlistTargetTrack = track },
                                onRemoveTrack = onRemoveOfflineTrack,
                            )
                        }
                    }

                    // Show Mini-Player at bottom of content pane on tablet NavigationRail layout
                    if (useNavigationRail && showMiniPlayer) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .navigationBarsPadding()
                                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End)),
                        ) {
                            OfflineMiniPlayer(
                                playerState = uiState.offlinePlayer,
                                onOpenSheet = { showNowPlayingSheet = true },
                                onPrevious = onOfflinePrevious,
                                onTogglePlayPause = onToggleOfflinePlayPause,
                                onNext = onOfflineNext,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSleepTimerDialog) {
        SleepTimerDialog(
            remainingSeconds = uiState.sleepTimerRemainingSeconds,
            onSelectMinutes = { minutes ->
                onSetSleepTimer(minutes)
                showSleepTimerDialog = false
            },
            onCancelTimer = {
                onCancelSleepTimer()
                showSleepTimerDialog = false
            },
            onDismiss = { showSleepTimerDialog = false },
        )
    }

    if (showNowPlayingSheet && uiState.offlinePlayer.currentTrack != null) {
        val currentTrack = uiState.offlinePlayer.currentTrack
        NowPlayingSheet(
            playerState = uiState.offlinePlayer,
            isFavorite = currentTrack.id in favoriteIds,
            sleepTimerRemainingSeconds = uiState.sleepTimerRemainingSeconds,
            onDismiss = { showNowPlayingSheet = false },
            onTogglePlayPause = onToggleOfflinePlayPause,
            onPrevious = onOfflinePrevious,
            onNext = onOfflineNext,
            onSeekTo = onOfflineSeekTo,
            onToggleShuffle = onToggleShuffle,
            onCycleRepeat = onCycleRepeat,
            onToggleFavorite = { onToggleFavoriteTrack(currentTrack) },
            onAddToPlaylist = {
                showNowPlayingSheet = false
                playlistTargetTrack = currentTrack
            },
            onOpenSleepTimer = {
                showNowPlayingSheet = false
                showSleepTimerDialog = true
            },
            onOpenQueue = {
                showNowPlayingSheet = false
                showUpNextSheet = true
            },
            onOpenEffects = {
                showNowPlayingSheet = false
                showEffectsSheet = true
            },
        )
    }

    if (showUpNextSheet) {
        UpNextQueueSheet(
            queue = uiState.offlinePlayer.queue,
            currentIndex = uiState.offlinePlayer.currentIndex,
            onJumpTo = onJumpToQueueIndex,
            onMoveItem = onMoveQueueItem,
            onRemoveItem = onRemoveQueueItem,
            onDismiss = { showUpNextSheet = false },
        )
    }

    if (showEffectsSheet) {
        AudioEffectsSheet(
            playbackSpeed = uiState.offlinePlayer.playbackSpeed,
            equalizerState = uiState.offlinePlayer.equalizer,
            onSelectSpeed = onSelectSpeed,
            onToggleEqualizer = onToggleEqualizer,
            onSelectPreset = onSelectEqPreset,
            onBandLevelChanged = onEqBandLevelChanged,
            onOpenProEqualizer = { showAdvancedEqScreen = true },
            onDismiss = { showEffectsSheet = false },
        )
    }

    if (showBluetoothSheet) {
        val isOfflineActive = uiState.offlinePlayer.isPlaying ||
            (!uiState.isMusicPlaying && uiState.offlinePlayer.currentTrack != null && uiState.selectedTab == AppTab.OFFLINE)
        val sheetTitle = if (isOfflineActive) {
            uiState.offlinePlayer.currentTrack?.title.orEmpty()
        } else {
            uiState.currentTrackTitle.ifBlank { uiState.offlinePlayer.currentTrack?.title.orEmpty() }
        }
        val sheetArtist = if (isOfflineActive) {
            uiState.offlinePlayer.currentTrack?.artist.orEmpty()
        } else {
            uiState.currentTrackArtist.ifBlank { uiState.offlinePlayer.currentTrack?.artist.orEmpty() }
        }
        BluetoothControlsSheet(
            outputInfo = uiState.outputDevice,
            settings = uiState.bluetoothSettings,
            isPlaying = uiState.isMusicPlaying || uiState.offlinePlayer.isPlaying,
            hasActiveTrack = sheetTitle.isNotBlank(),
            trackTitle = sheetTitle,
            trackArtist = sheetArtist,
            isDucked = uiState.isAudioDucked,
            onDismiss = { showBluetoothSheet = false },
            onTogglePlayPause = onActiveTogglePlayPause,
            onPrevious = onActivePrevious,
            onNext = onActiveNext,
            onRewind10 = { onActiveSeekBy(-10_000L) },
            onForward10 = { onActiveSeekBy(10_000L) },
            onUpdateSettings = onUpdateBluetoothSettings,
            onOpenBluetoothSettings = onOpenBluetoothSettings,
        )
    }

    if (showImportSheet) {
        ImportAudioSheet(
            linkedFolders = uiState.linkedFolders,
            onDismiss = { showImportSheet = false },
            onAddFolder = onImportFolder,
            onPickFiles = onImportAudio,
            onScanNow = onScanDownloads,
            onRemoveFolder = onRemoveLinkedFolder,
        )
    }

    if (showSettingsSheet) {
        SettingsSheet(
            musicUrl = uiState.musicUrl,
            moviesUrl = uiState.moviesUrl,
            isMusicCustom = uiState.isMusicUrlCustom,
            isMoviesCustom = uiState.isMoviesUrlCustom,
            advancedEqEnabled = uiState.advancedEqSettings.enabled,
            outputInfo = uiState.outputDevice,
            onDismiss = { showSettingsSheet = false },
            onSaveUrl = onSaveWebUrl,
            onResetUrl = onResetWebUrl,
            onOpenAdvancedEq = { showAdvancedEqScreen = true },
            onOpenBluetoothControls = { showBluetoothSheet = true },
        )
    }

    editTrackTarget?.let { target ->
        EditTrackMetadataDialog(
            track = target,
            onSave = { title, artist, album ->
                onEditTrack(target, title, artist, album)
                editTrackTarget = null
            },
            onDismiss = { editTrackTarget = null },
        )
    }

    playlistTargetTrack?.let { target ->
        AddToPlaylistDialog(
            trackTitle = target.title,
            playlists = uiState.playlists,
            onSelectPlaylist = { playlist ->
                onAddTrackToPlaylist(playlist.id, target)
                playlistTargetTrack = null
            },
            onRequestCreatePlaylist = { showQuickCreatePlaylist = true },
            onDismiss = { playlistTargetTrack = null },
        )
    }

    uiState.webPlaylistPickerTrack?.let { target ->
        AddToPlaylistDialog(
            trackTitle = target.title,
            playlists = uiState.playlists,
            onSelectPlaylist = { playlist ->
                onAddWebTrackToPlaylist(playlist.id, target)
            },
            onRequestCreatePlaylist = { showQuickCreatePlaylist = true },
            onDismiss = onDismissWebTrackPlaylistPicker,
        )
    }

    if (showQuickCreatePlaylist) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_create_title),
            confirmLabel = stringResource(R.string.action_create),
            initialName = "",
            onConfirm = { name ->
                onCreatePlaylist(name)
                showQuickCreatePlaylist = false
            },
            onDismiss = { showQuickCreatePlaylist = false },
        )
    }

    if (showAdvancedEqScreen) {
        AdvancedEqualizerScreen(
            settings = uiState.advancedEqSettings,
            presets = uiState.eqPresets,
            headphoneProfiles = uiState.headphoneProfiles,
            telemetry = uiState.dspTelemetry,
            isWebMusicActive = !uiState.offlinePlayer.isPlaying && (uiState.isMusicPlaying || uiState.selectedTab == AppTab.MUSIC),
            systemDspActive = uiState.systemDspActive,
            systemDspEngineName = uiState.systemDspEngineName,
            onDismiss = { showAdvancedEqScreen = false },
            onUpdateSettings = onUpdateAdvancedEq,
            onApplyPreset = onApplyEqPreset,
            onSaveCustomPreset = onSaveCustomEqPreset,
            onRenameCustomPreset = onRenameCustomEqPreset,
            onDeleteCustomPreset = onDeleteCustomEqPreset,
            onRestoreDefaultPresets = onRestoreDefaultEqPresets,
            onImportPresetsClick = onImportEqPresets,
            onExportPresetsClick = onExportEqPresets,
            onSelectHeadphone = onSelectHeadphoneProfile,
            onClearHeadphone = onClearHeadphoneProfile,
            onToggleFavoriteHeadphone = onToggleFavoriteHeadphone,
            onDeleteHeadphone = onDeleteHeadphoneProfile,
            onCreateCustomHeadphone = onCreateCustomHeadphoneProfile,
            onImportAutoEqClick = onImportAutoEq,
            onExportHeadphonesClick = onExportHeadphones,
        )
    }
}

@Composable
private fun StreamHubTopBar(
    selectedTab: AppTab,
    progress: Int,
    hasNavRail: Boolean,
    hasMusicDrawer: Boolean,
    isMusicDrawerOpen: Boolean,
    isMusicPlaying: Boolean,
    isOfflinePlaying: Boolean,
    isMovieVideoPlaying: Boolean,
    isCurrentWebTrackFavorited: Boolean,
    sleepTimerRemainingSeconds: Int?,
    outputDevice: AudioOutputInfo,
    advancedEqEnabled: Boolean,
    activeHost: String,
    onReload: () -> Unit,
    onHome: () -> Unit,
    onToggleMusicSidebar: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenBluetoothControls: () -> Unit,
    onOpenAdvancedEq: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleFavoriteWebTrack: () -> Unit,
    onAddWebTrackToPlaylist: () -> Unit,
    onDownloadCurrentSong: () -> Unit,
    onImportAudio: () -> Unit,
    onScanDownloads: () -> Unit,
    onEnterPip: () -> Unit,
) {
    var overflowExpanded by remember(selectedTab) { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .windowInsetsPadding(
                    WindowInsets.displayCutout.only(
                        if (hasNavRail) WindowInsetsSides.End else WindowInsetsSides.Horizontal,
                    ),
                ),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isVeryCompact = maxWidth < 360.dp
                val hideSubtitle = maxWidth < 400.dp
                val collapseMusicPlaylist = selectedTab == AppTab.MUSIC && maxWidth < 380.dp
                val collapseMusicSecondary = selectedTab == AppTab.MUSIC && maxWidth < 560.dp
                val collapseOfflineSecondary = selectedTab == AppTab.OFFLINE && maxWidth < 460.dp
                val showOverflowMenu = collapseMusicSecondary || collapseOfflineSecondary
                val showMusicDrawerButton = selectedTab == AppTab.MUSIC && hasMusicDrawer

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(
                            start = if (showMusicDrawerButton) 4.dp else if (isVeryCompact) 12.dp else 16.dp,
                            end = 4.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showMusicDrawerButton) {
                        val iconTint by animateColorAsState(
                            targetValue = if (isMusicDrawerOpen) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            animationSpec = tween(durationMillis = 200),
                            label = "music_drawer_icon_tint",
                        )
                        IconButton(
                            onClick = onToggleMusicSidebar,
                            modifier = Modifier.testTag("music_sidebar_button"),
                        ) {
                            AnimatedContent(
                                targetState = isMusicDrawerOpen,
                                transitionSpec = {
                                    (fadeIn(tween(180)) + scaleIn(initialScale = 0.78f, animationSpec = tween(180))) togetherWith
                                        (fadeOut(tween(120)) + scaleOut(targetScale = 0.78f, animationSpec = tween(120)))
                                },
                                label = "music_drawer_icon_swap",
                            ) { open ->
                                Icon(
                                    imageVector = if (open) Icons.Filled.Close else Icons.Filled.Menu,
                                    contentDescription = stringResource(
                                        if (open) R.string.action_close else R.string.action_menu,
                                    ),
                                    tint = iconTint,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                    } else {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        selectedTab == AppTab.MUSIC && isMusicPlaying -> MaterialTheme.colorScheme.secondary
                                        selectedTab == AppTab.OFFLINE && isOfflinePlaying -> MaterialTheme.colorScheme.secondary
                                        selectedTab == AppTab.MOVIES && isMovieVideoPlaying -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                    },
                                ),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(selectedTab.titleRes),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!hideSubtitle) {
                            Text(
                                text = activeHost,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Download & Favorite actions for the current web music song
                    if (selectedTab == AppTab.MUSIC) {
                        IconButton(
                            onClick = onDownloadCurrentSong,
                            modifier = Modifier.testTag("music_download_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = stringResource(R.string.action_download_song),
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(
                            onClick = onToggleFavoriteWebTrack,
                            modifier = Modifier.testTag("music_favorite_button"),
                        ) {
                            Icon(
                                imageVector = if (isCurrentWebTrackFavorited) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = stringResource(R.string.action_favorite),
                                tint = if (isCurrentWebTrackFavorited) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        if (!collapseMusicPlaylist) {
                            IconButton(
                                onClick = onAddWebTrackToPlaylist,
                                modifier = Modifier.testTag("music_add_to_playlist_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                    contentDescription = stringResource(R.string.action_add_to_playlist),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }

                    // Pro Equalizer, Bluetooth/Audio Output & Sleep timer icons on Music and Offline tabs
                    if (selectedTab != AppTab.MOVIES && !collapseMusicSecondary) {
                        IconButton(
                            onClick = onOpenAdvancedEq,
                            modifier = Modifier.testTag("pro_equalizer_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = stringResource(R.string.action_pro_equalizer),
                                tint = if (advancedEqEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(
                            onClick = onOpenBluetoothControls,
                            modifier = Modifier.testTag("bluetooth_controls_button"),
                        ) {
                            Icon(
                                imageVector = when (outputDevice.kind) {
                                    AudioOutputKind.BLUETOOTH -> Icons.Filled.BluetoothAudio
                                    AudioOutputKind.WIRED, AudioOutputKind.USB -> Icons.Filled.Headphones
                                    AudioOutputKind.SPEAKER -> Icons.Outlined.Headphones
                                },
                                contentDescription = stringResource(R.string.action_bluetooth_controls),
                                tint = when {
                                    outputDevice.isBluetooth -> MaterialTheme.colorScheme.primary
                                    outputDevice.isExternal -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        if (!collapseOfflineSecondary) {
                            if (sleepTimerRemainingSeconds != null) {
                                Surface(
                                    onClick = onOpenSleepTimer,
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier
                                        .padding(end = 2.dp)
                                        .testTag("sleep_timer_badge"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Bedtime,
                                            contentDescription = stringResource(R.string.action_sleep_timer),
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = formatCountdown(sleepTimerRemainingSeconds),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            } else {
                                IconButton(
                                    onClick = onOpenSleepTimer,
                                    modifier = Modifier.testTag("sleep_timer_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Bedtime,
                                        contentDescription = stringResource(R.string.action_sleep_timer),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                        }
                    }

                    // Offline tab quick actions
                    if (selectedTab == AppTab.OFFLINE) {
                        IconButton(
                            onClick = onScanDownloads,
                            modifier = Modifier.testTag("topbar_scan_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Sync,
                                contentDescription = stringResource(R.string.action_scan_downloads),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        IconButton(
                            onClick = onImportAudio,
                            modifier = Modifier.testTag("topbar_import_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.FileOpen,
                                contentDescription = stringResource(R.string.action_import_audio),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    // Movies PiP action
                    if (selectedTab == AppTab.MOVIES && isMovieVideoPlaying) {
                        IconButton(
                            onClick = onEnterPip,
                            modifier = Modifier.testTag("pip_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PictureInPictureAlt,
                                contentDescription = stringResource(R.string.action_pip),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    // WebView Home & Reload controls
                    if (selectedTab.isWebTab) {
                        if (!collapseMusicSecondary) {
                            IconButton(
                                onClick = onHome,
                                modifier = Modifier.testTag("home_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Home,
                                    contentDescription = stringResource(R.string.action_home),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        IconButton(
                            onClick = onReload,
                            modifier = Modifier.testTag("reload_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.action_reload),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    // Direct Settings button when there is room in the top bar
                    if (!showOverflowMenu) {
                        IconButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.testTag("settings_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = stringResource(R.string.action_settings),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    // Overflow menu for secondary actions on narrow phones
                    if (showOverflowMenu) {
                        Box {
                            IconButton(
                                onClick = { overflowExpanded = true },
                                modifier = Modifier.testTag("topbar_more_button"),
                            ) {
                                Box {
                                    Icon(
                                        imageVector = Icons.Filled.MoreVert,
                                        contentDescription = stringResource(R.string.action_more_options),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    if (sleepTimerRemainingSeconds != null || (collapseMusicSecondary && outputDevice.isBluetooth)) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (collapseMusicSecondary && outputDevice.isBluetooth) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.secondary,
                                                )
                                                .align(Alignment.TopEnd),
                                        )
                                    }
                                }
                            }
                            DropdownMenu(
                                expanded = overflowExpanded,
                                onDismissRequest = { overflowExpanded = false },
                            ) {
                                if (collapseMusicPlaylist) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_add_to_playlist)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            overflowExpanded = false
                                            onAddWebTrackToPlaylist()
                                        },
                                    )
                                }
                                if (collapseMusicSecondary) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_pro_equalizer)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Filled.GraphicEq,
                                                contentDescription = null,
                                                tint = if (advancedEqEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            overflowExpanded = false
                                            onOpenAdvancedEq()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_bluetooth_controls)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = if (outputDevice.isBluetooth) Icons.Filled.BluetoothAudio else Icons.Outlined.Headphones,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            overflowExpanded = false
                                            onOpenBluetoothControls()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (sleepTimerRemainingSeconds != null) {
                                                "${stringResource(R.string.action_sleep_timer)} (${formatCountdown(sleepTimerRemainingSeconds)})"
                                            } else {
                                                stringResource(R.string.action_sleep_timer)
                                            },
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (sleepTimerRemainingSeconds != null) Icons.Filled.Bedtime else Icons.Outlined.Bedtime,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        onOpenSleepTimer()
                                    },
                                )
                                if (collapseMusicSecondary) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_home)) },
                                        leadingIcon = {
                                            Icon(imageVector = Icons.Filled.Home, contentDescription = null)
                                        },
                                        onClick = {
                                            overflowExpanded = false
                                            onHome()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_settings)) },
                                    leadingIcon = {
                                        Icon(imageVector = Icons.Outlined.Settings, contentDescription = null)
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        onOpenSettings()
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Thin Material 3 loading bar for WebView tabs
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
            ) {
                if (progress in 1..99 && selectedTab.isWebTab) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("webview_progress_bar"),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamHubBottomBar(
    selectedTab: AppTab,
    isWebMusicPlaying: Boolean,
    isOfflinePlaying: Boolean,
    activeDownloadCount: Int,
    onSelectTab: (AppTab) -> Unit,
) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        windowInsets = WindowInsets.navigationBars,
    ) {
        AppTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            val label = stringResource(tab.titleRes)
            val showDownloadBadge = tab == AppTab.OFFLINE && activeDownloadCount > 0
            val showDot = !selected && !showDownloadBadge && (
                (tab == AppTab.MUSIC && isWebMusicPlaying) ||
                    (tab == AppTab.OFFLINE && isOfflinePlaying)
                )
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                modifier = Modifier.testTag("nav_tab_${tab.id}"),
                icon = {
                    Box {
                        Icon(imageVector = tabIcon(tab, selected), contentDescription = label)
                        if (showDownloadBadge) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .align(Alignment.TopEnd),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (activeDownloadCount > 9) "9+" else activeDownloadCount.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else if (showDot) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondary)
                                    .align(Alignment.TopEnd),
                            )
                        }
                    }
                },
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun StreamHubNavRail(
    selectedTab: AppTab,
    isWebMusicPlaying: Boolean,
    isOfflinePlaying: Boolean,
    activeDownloadCount: Int,
    onSelectTab: (AppTab) -> Unit,
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        AppTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            val label = stringResource(tab.titleRes)
            val showDownloadBadge = tab == AppTab.OFFLINE && activeDownloadCount > 0
            val showDot = !selected && !showDownloadBadge && (
                (tab == AppTab.MUSIC && isWebMusicPlaying) ||
                    (tab == AppTab.OFFLINE && isOfflinePlaying)
                )
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                modifier = Modifier.testTag("rail_tab_${tab.id}"),
                icon = {
                    Box {
                        Icon(imageVector = tabIcon(tab, selected), contentDescription = label)
                        if (showDownloadBadge) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .align(Alignment.TopEnd),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (activeDownloadCount > 9) "9+" else activeDownloadCount.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else if (showDot) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondary)
                                    .align(Alignment.TopEnd),
                            )
                        }
                    }
                },
                label = { Text(label, maxLines = 1) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

private fun tabIcon(tab: AppTab, selected: Boolean) = when (tab) {
    AppTab.MUSIC -> if (selected) Icons.Filled.MusicNote else Icons.Outlined.MusicNote
    AppTab.MOVIES -> if (selected) Icons.Filled.Movie else Icons.Outlined.Movie
    AppTab.OFFLINE -> if (selected) Icons.Filled.DownloadForOffline else Icons.Outlined.DownloadForOffline
}

@Composable
private fun OfflineErrorOverlay(
    failedUrl: String,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        val isShortScreen = maxHeight < 520.dp
        val imageHeight = if (isShortScreen) 136.dp else 210.dp
        val sectionGap = if (isShortScreen) 16.dp else 24.dp

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = if (isShortScreen) 16.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 400.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_offline_state_1797666716584),
                    contentDescription = stringResource(R.string.offline_illustration_desc),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(imageHeight)
                        .clip(RoundedCornerShape(24.dp)),
                )
                Spacer(modifier = Modifier.height(sectionGap))
                Text(
                    text = stringResource(R.string.offline_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.offline_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Text(
                        text = failedUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                Spacer(modifier = Modifier.height(sectionGap))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onRetry,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .height(50.dp)
                            .testTag("retry_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.action_retry),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .height(50.dp)
                            .testTag("error_change_url_button"),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_change_url),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SleepTimerDialog(
    remainingSeconds: Int?,
    onSelectMinutes: (Int) -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val presets = listOf(15, 30, 45, 60)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = {
            Icon(
                imageVector = Icons.Filled.Bedtime,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
            )
        },
        title = {
            Text(
                text = stringResource(R.string.sleep_timer_title),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (remainingSeconds != null) {
                        stringResource(R.string.sleep_timer_active, formatCountdown(remainingSeconds))
                    } else {
                        stringResource(R.string.sleep_timer_subtitle)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                presets.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { minutes ->
                            FilledTonalButton(
                                onClick = { onSelectMinutes(minutes) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("sleep_timer_${minutes}_min"),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(text = stringResource(R.string.sleep_timer_minutes, minutes))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (remainingSeconds != null) {
                TextButton(
                    onClick = onCancelTimer,
                    modifier = Modifier.testTag("sleep_timer_cancel"),
                ) {
                    Text(
                        text = stringResource(R.string.action_cancel_timer),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_close))
            }
        },
    )
}

private fun formatCountdown(totalSeconds: Int): String {
    val mins = totalSeconds / 60
    val secs = totalSeconds % 60
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
