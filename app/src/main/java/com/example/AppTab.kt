package com.example

/**
 * Defines the four persistent navigation tabs in StreamHub.
 */
enum class AppTab(
    val id: String,
    val url: String,
    val baseHost: String,
    val titleRes: Int,
    val isWebTab: Boolean,
) {
    MUSIC(
        id = "music",
        url = "https://music.ak1ra.de5.net/",
        baseHost = "music.ak1ra.de5.net",
        titleRes = R.string.tab_music,
        isWebTab = true,
    ),
    MOVIES(
        id = "movies",
        url = "https://www.movy.sx/",
        baseHost = "movy.sx",
        titleRes = R.string.tab_movies,
        isWebTab = true,
    ),
    OFFLINE(
        id = "offline",
        url = "",
        baseHost = "local library",
        titleRes = R.string.tab_offline,
        isWebTab = false,
    ),
    PLAYLISTS(
        id = "playlists",
        url = "",
        baseHost = "saved collections",
        titleRes = R.string.tab_playlists,
        isWebTab = false,
    );

    companion object {
        fun fromId(id: String?): AppTab = entries.firstOrNull { it.id == id } ?: MUSIC
    }
}

/**
 * Track metadata extracted from the Music WebView via WebBridge.
 */
data class TrackMetadata(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artworkUrl: String = "",
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val isPlaying: Boolean = false,
)
