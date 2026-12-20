package com.example

/**
 * Identifies which audio source is currently driving MediaPlaybackService controls.
 */
enum class PlaybackSource {
    NONE,
    WEB_MUSIC,
    OFFLINE,
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE;

    fun next(): RepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }
}

enum class OfflineSortMode {
    RECENT,
    TITLE,
    ARTIST,
    DURATION,
}

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    SAVING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/**
 * Tracks a single active, completed, failed, or cancelled download in the in-app Download Queue.
 */
data class DownloadQueueItem(
    val id: String,
    val fileName: String,
    val sourceUrl: String = "",
    val mimeType: String? = null,
    val downloadManagerId: Long? = null,
    val isBlob: Boolean = false,
    val isAudio: Boolean = true,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val progressPercent: Int = 0,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.SAVING

    val canRetry: Boolean
        get() = (status == DownloadStatus.FAILED || status == DownloadStatus.CANCELLED) &&
            !isBlob && sourceUrl.startsWith("https://")
}

/**
 * Equalizer preset metadata and live band settings.
 */
data class EqualizerBandState(
    val index: Int,
    val label: String,
    val levelMb: Int,
)

data class EqualizerState(
    val isAvailable: Boolean = false,
    val isEnabled: Boolean = false,
    val minLevelMb: Int = -1500,
    val maxLevelMb: Int = 1500,
    val activePreset: String = "Flat",
    val bands: List<EqualizerBandState> = emptyList(),
)

/**
 * Represents a locally playable offline audio track (either downloaded in-app or imported via SAF)
 * or a bookmarked web track saved from the Music tab.
 */
data class LocalTrack(
    val id: String,
    val title: String,
    val artist: String = "Unknown Artist",
    val album: String = "",
    val uriString: String,
    val artworkPath: String = "",
    val durationMs: Long = 0L,
    val addedAtMs: Long = System.currentTimeMillis(),
    val isDownloaded: Boolean = false,
    val isWebBookmark: Boolean = false,
) {
    val isPlayableOffline: Boolean
        get() = !isWebBookmark && uriString.isNotBlank()
}

/**
 * User-created playlist, synced Music-site playlist, or the pinned built-in Favorites collection.
 */
data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val isFavorites: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val isSitePlaylist: Boolean = false,
    val sourceUrl: String = "",
    val artworkPath: String = "",
    val artworkUrl: String = "",
    val remoteTrackCount: Int = 0,
)

data class SitePlaylistInfo(
    val name: String,
    val url: String = "",
    val artworkUrl: String = "",
    val isFavorites: Boolean = false,
)

data class SiteTrackInfo(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val url: String = "",
)

/**
 * Snapshot state exposed by OfflineAudioPlayer to UI and MediaPlaybackService.
 */
data class OfflinePlayerState(
    val currentTrack: LocalTrack? = null,
    val queue: List<LocalTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val equalizer: EqualizerState = EqualizerState(),
    val errorMessage: String? = null,
)
