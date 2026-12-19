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
 * User-created playlist or the pinned built-in Favorites collection.
 */
data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val isFavorites: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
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
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val errorMessage: String? = null,
)
