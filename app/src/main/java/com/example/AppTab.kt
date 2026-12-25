package com.example

import android.content.Context
import android.net.Uri
import java.util.Locale

/**
 * Defines the three persistent navigation tabs in StreamHub.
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
        url = "https://music.1412520.xyz/new",
        baseHost = "music.1412520.xyz",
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
    );

    companion object {
        fun fromId(id: String?): AppTab = entries.firstOrNull { it.id == id } ?: MUSIC
    }
}

enum class UrlValidationError {
    EMPTY,
    HTTPS_REQUIRED,
    INVALID_URL,
}

sealed class UrlSaveResult {
    data class Success(val url: String) : UrlSaveResult()
    data class Error(val reason: UrlValidationError) : UrlSaveResult()
}

/**
 * Persists user-configurable HTTPS source URLs for the Music and Movies WebViews so
 * broken links can be swapped or reset directly in Settings without an app rebuild.
 */
object WebUrlConfig {
    private const val PREFS_NAME = "streamhub_url_prefs"
    private const val KEY_MUSIC_URL = "custom_music_url"
    private const val KEY_MOVIES_URL = "custom_movies_url"

    @Volatile
    private var cachedMusicUrl: String = AppTab.MUSIC.url

    @Volatile
    private var cachedMoviesUrl: String = AppTab.MOVIES.url

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        cachedMusicUrl = prefs.getString(KEY_MUSIC_URL, null)
            ?.let(::normalizeSavedOrNull)
            ?: AppTab.MUSIC.url
        cachedMoviesUrl = prefs.getString(KEY_MOVIES_URL, null)
            ?.let(::normalizeSavedOrNull)
            ?: AppTab.MOVIES.url
    }

    fun currentUrl(tab: AppTab): String = when (tab) {
        AppTab.MUSIC -> cachedMusicUrl
        AppTab.MOVIES -> cachedMoviesUrl
        AppTab.OFFLINE -> ""
    }

    fun currentHost(tab: AppTab): String {
        if (!tab.isWebTab) return tab.baseHost
        return hostFromUrl(currentUrl(tab), tab.baseHost)
    }

    fun hostFromUrl(url: String, fallbackHost: String): String {
        val host = runCatching { Uri.parse(url).host }.getOrNull()
        return host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.takeIf { it.isNotBlank() }
            ?: fallbackHost
    }

    fun currentOrigin(tab: AppTab): String {
        val uri = runCatching { Uri.parse(currentUrl(tab)) }.getOrNull()
        val scheme = uri?.scheme?.takeIf { it.equals("https", ignoreCase = true) } ?: "https"
        val authority = uri?.encodedAuthority?.takeIf { it.isNotBlank() }
        if (authority != null) return "$scheme://$authority"
        val defaultUri = runCatching { Uri.parse(tab.url) }.getOrNull()
        val defaultAuth = defaultUri?.encodedAuthority?.takeIf { it.isNotBlank() }
        return if (defaultAuth != null) "https://$defaultAuth" else "https://${tab.baseHost}"
    }

    fun isUsingCustomUrl(context: Context, tab: AppTab): Boolean {
        val key = keyFor(tab) ?: return false
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(key, null)
        return !saved.isNullOrBlank() && saved != tab.url
    }

    fun saveCustomUrl(context: Context, tab: AppTab, rawInput: String): UrlSaveResult {
        val key = keyFor(tab) ?: return UrlSaveResult.Error(UrlValidationError.INVALID_URL)
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return UrlSaveResult.Error(UrlValidationError.EMPTY)
        }

        val withScheme = if (trimmed.contains("://")) {
            trimmed
        } else if (trimmed.contains(':') && !trimmed.substringBefore(':').contains('.')) {
            // e.g. javascript:, data:, file:, about:
            trimmed
        } else {
            "https://$trimmed"
        }

        val lowerScheme = withScheme.substringBefore("://", missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
        if (!withScheme.contains("://") || lowerScheme != "https") {
            return if (lowerScheme == "http") {
                UrlSaveResult.Error(UrlValidationError.HTTPS_REQUIRED)
            } else if (withScheme.contains(':')) {
                UrlSaveResult.Error(UrlValidationError.HTTPS_REQUIRED)
            } else {
                UrlSaveResult.Error(UrlValidationError.INVALID_URL)
            }
        }

        if (withScheme.any { it.isWhitespace() || it.isISOControl() }) {
            return UrlSaveResult.Error(UrlValidationError.INVALID_URL)
        }

        val uri = runCatching { Uri.parse(withScheme) }.getOrNull()
            ?: return UrlSaveResult.Error(UrlValidationError.INVALID_URL)
        val host = uri.host?.trim().orEmpty()
        if (!isValidHost(host)) {
            return UrlSaveResult.Error(UrlValidationError.INVALID_URL)
        }

        val normalized = uri.toString()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (normalized == tab.url) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, normalized).apply()
        }
        updateCache(tab, normalized)
        return UrlSaveResult.Success(normalized)
    }

    fun resetToDefault(context: Context, tab: AppTab): String {
        val key = keyFor(tab) ?: return tab.url
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(key)
            .apply()
        updateCache(tab, tab.url)
        return tab.url
    }

    private fun keyFor(tab: AppTab): String? = when (tab) {
        AppTab.MUSIC -> KEY_MUSIC_URL
        AppTab.MOVIES -> KEY_MOVIES_URL
        AppTab.OFFLINE -> null
    }

    private fun updateCache(tab: AppTab, value: String) {
        when (tab) {
            AppTab.MUSIC -> cachedMusicUrl = value
            AppTab.MOVIES -> cachedMoviesUrl = value
            AppTab.OFFLINE -> Unit
        }
    }

    private fun normalizeSavedOrNull(raw: String): String? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val host = runCatching { Uri.parse(trimmed).host }.getOrNull().orEmpty()
        return if (isValidHost(host)) trimmed else null
    }

    private fun isValidHost(host: String): Boolean {
        if (host.isBlank() || host.length > 253) return false
        if (!host.contains('.')) return false
        if (host.startsWith('.') || host.endsWith('.')) return false
        return host.all { ch ->
            ch.isLetterOrDigit() || ch == '.' || ch == '-'
        }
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
