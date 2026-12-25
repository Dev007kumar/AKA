package com.example

import android.content.Context
import android.widget.FrameLayout
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.ui.theme.StreamHubTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamHubSettingsAndUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WebUrlConfig.resetToDefault(context, AppTab.MUSIC)
        WebUrlConfig.resetToDefault(context, AppTab.MOVIES)
        WebUrlConfig.init(context)
    }

    @After
    fun tearDown() {
        WebUrlConfig.resetToDefault(context, AppTab.MUSIC)
        WebUrlConfig.resetToDefault(context, AppTab.MOVIES)
    }

    @Test
    fun `WebUrlConfig returns path-free origins and dynamic hosts`() {
        assertEquals("https://music.1412520.xyz/new", WebUrlConfig.currentUrl(AppTab.MUSIC))
        assertEquals("music.1412520.xyz", WebUrlConfig.currentHost(AppTab.MUSIC))
        assertEquals("https://music.1412520.xyz", WebUrlConfig.currentOrigin(AppTab.MUSIC))

        assertEquals("https://www.movy.sx/", WebUrlConfig.currentUrl(AppTab.MOVIES))
        assertEquals("movy.sx", WebUrlConfig.currentHost(AppTab.MOVIES))
        assertEquals("https://www.movy.sx", WebUrlConfig.currentOrigin(AppTab.MOVIES))
    }

    @Test
    fun `WebUrlConfig validates HTTPS-only URLs and persists custom values`() {
        assertEquals(
            UrlSaveResult.Error(UrlValidationError.EMPTY),
            WebUrlConfig.saveCustomUrl(context, AppTab.MUSIC, "   "),
        )
        assertEquals(
            UrlSaveResult.Error(UrlValidationError.HTTPS_REQUIRED),
            WebUrlConfig.saveCustomUrl(context, AppTab.MUSIC, "http://example.com/app"),
        )
        assertEquals(
            UrlSaveResult.Error(UrlValidationError.HTTPS_REQUIRED),
            WebUrlConfig.saveCustomUrl(context, AppTab.MUSIC, "javascript:alert(1)"),
        )
        assertEquals(
            UrlSaveResult.Error(UrlValidationError.INVALID_URL),
            WebUrlConfig.saveCustomUrl(context, AppTab.MUSIC, "https://not_a_host"),
        )
        assertEquals(
            UrlSaveResult.Error(UrlValidationError.INVALID_URL),
            WebUrlConfig.saveCustomUrl(context, AppTab.MUSIC, "https://bad host.com"),
        )

        val autoHttps = WebUrlConfig.saveCustomUrl(context, AppTab.MUSIC, "mirror.music.org/new")
        assertTrue(autoHttps is UrlSaveResult.Success)
        assertEquals("https://mirror.music.org/new", (autoHttps as UrlSaveResult.Success).url)
        assertEquals("mirror.music.org", WebUrlConfig.currentHost(AppTab.MUSIC))
        assertEquals("https://mirror.music.org", WebUrlConfig.currentOrigin(AppTab.MUSIC))
        assertTrue(WebUrlConfig.isUsingCustomUrl(context, AppTab.MUSIC))

        // Reloading from SharedPreferences preserves the custom URL
        WebUrlConfig.init(context)
        assertEquals("https://mirror.music.org/new", WebUrlConfig.currentUrl(AppTab.MUSIC))

        // Reset restores the built-in default
        val reset = WebUrlConfig.resetToDefault(context, AppTab.MUSIC)
        assertEquals(AppTab.MUSIC.url, reset)
        assertFalse(WebUrlConfig.isUsingCustomUrl(context, AppTab.MUSIC))
    }

    @Test
    fun `WebViewConfigurator isAllowedHost tracks custom URLs dynamically`() {
        assertTrue(WebViewConfigurator.isAllowedHost("music.1412520.xyz", AppTab.MUSIC))
        assertTrue(WebViewConfigurator.isAllowedHost("cdn.music.1412520.xyz", AppTab.MUSIC))
        assertFalse(WebViewConfigurator.isAllowedHost("other.example.com", AppTab.MUSIC))

        WebUrlConfig.saveCustomUrl(context, AppTab.MUSIC, "https://alt.example.com/home")
        assertTrue(WebViewConfigurator.isAllowedHost("alt.example.com", AppTab.MUSIC))
        assertTrue(WebViewConfigurator.isAllowedHost("www.alt.example.com", AppTab.MUSIC))
        assertFalse(WebViewConfigurator.isAllowedHost("music.1412520.xyz", AppTab.MUSIC))

        WebUrlConfig.saveCustomUrl(context, AppTab.MOVIES, "https://movies2.example.org/")
        assertTrue(WebViewConfigurator.isAllowedHost("movies2.example.org", AppTab.MOVIES))
        assertFalse(WebViewConfigurator.isAllowedHost("movy.sx", AppTab.MOVIES))
    }

    @Test
    fun `WebViewConfigurator extracts filenames from Content-Disposition`() {
        assertEquals(
            "My Song.mp3",
            WebViewConfigurator.extractFileNameFromDisposition("attachment; filename=\"My Song.mp3\""),
        )
        assertEquals(
            "Track Name.flac",
            WebViewConfigurator.extractFileNameFromDisposition("attachment; filename*=UTF-8''Track%20Name.flac"),
        )
    }

    @Test
    fun `SettingsSheet validates input, saves custom HTTPS URL, and resets`() {
        var savedUrl: String? = null
        var resetCalled = false
        var currentUrl by mutableStateOf(AppTab.MUSIC.url)
        var isCustom by mutableStateOf(false)

        composeTestRule.setContent {
            StreamHubTheme {
                SettingsSheet(
                    musicUrl = currentUrl,
                    moviesUrl = AppTab.MOVIES.url,
                    isMusicCustom = isCustom,
                    isMoviesCustom = false,
                    advancedEqEnabled = false,
                    outputInfo = AudioOutputInfo(),
                    onDismiss = {},
                    onSaveUrl = { tab, raw ->
                        val res = WebUrlConfig.saveCustomUrl(context, tab, raw)
                        if (res is UrlSaveResult.Success && tab == AppTab.MUSIC) {
                            savedUrl = res.url
                            currentUrl = res.url
                            isCustom = true
                        }
                        res
                    },
                    onResetUrl = { tab ->
                        resetCalled = true
                        val def = WebUrlConfig.resetToDefault(context, tab)
                        if (tab == AppTab.MUSIC) {
                            currentUrl = def
                            isCustom = false
                        }
                        def
                    },
                    onOpenAdvancedEq = {},
                    onOpenBluetoothControls = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Initially unchanged, Save & Load is disabled
        composeTestRule.onNodeWithTag("settings_music_url_save").assertIsNotEnabled()

        // Enter HTTP link -> validation error displayed
        composeTestRule.onNodeWithTag("settings_music_url_input").performTextClearance()
        composeTestRule.onNodeWithTag("settings_music_url_input").performTextInput("http://insecure.example.com")
        composeTestRule.onNodeWithTag("settings_music_url_save").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_url_error_https)).assertIsDisplayed()

        // Enter valid HTTPS link -> saved and custom badge appears
        composeTestRule.onNodeWithTag("settings_music_url_input").performTextClearance()
        composeTestRule.onNodeWithTag("settings_music_url_input").performTextInput("https://newmusic.example.com/app")
        composeTestRule.onNodeWithTag("settings_music_url_save").performClick()
        composeTestRule.waitForIdle()
        assertEquals("https://newmusic.example.com/app", savedUrl)
        composeTestRule.onNodeWithText(context.getString(R.string.settings_badge_custom)).assertIsDisplayed()

        // Reset restores default
        composeTestRule.onNodeWithTag("settings_music_url_reset").performClick()
        composeTestRule.waitForIdle()
        assertTrue(resetCalled)
        assertEquals(AppTab.MUSIC.url, currentUrl)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w412dp-h915dp-xhdpi")
    fun `OfflineErrorOverlay Change URL opens SettingsSheet`() {
        val dummyContainer = FrameLayout(context)
        val snackbarHostState = SnackbarHostState()
        val errorState = MainUiState(
            selectedTab = AppTab.MUSIC,
            musicErrorUrl = "https://broken.example.com/new",
            musicUrl = "https://broken.example.com/new",
            isMusicUrlCustom = true,
        )

        composeTestRule.setContent {
            StreamHubTheme {
                StreamHubScreen(
                    uiState = errorState,
                    webViewContainer = dummyContainer,
                    snackbarHostState = snackbarHostState,
                    onSelectTab = {},
                    onReloadActive = {},
                    onHomeActive = {},
                    onRetryActive = {},
                    onToggleMusicSidebar = {},
                    onEnterPip = {},
                    onSetSleepTimer = {},
                    onCancelSleepTimer = {},
                    onToggleFavoriteWebTrack = {},
                    onOpenWebTrackPlaylistPicker = {},
                    onDismissWebTrackPlaylistPicker = {},
                    onAddWebTrackToPlaylist = { _, _ -> },
                    onDownloadCurrentSong = {},
                    onImportAudio = {},
                    onScanDownloads = {},
                    onCancelDownload = {},
                    onRetryDownload = {},
                    onRemoveDownload = {},
                    onClearFinishedDownloads = {},
                    onPlayOfflineQueue = { _, _ -> },
                    onShufflePlayOffline = {},
                    onPlayNext = {},
                    onAddToQueue = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                    onJumpToQueueIndex = {},
                    onEditTrack = { _, _, _, _ -> },
                    onToggleOfflinePlayPause = {},
                    onOfflineNext = {},
                    onOfflinePrevious = {},
                    onOfflineSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectSpeed = {},
                    onToggleEqualizer = {},
                    onSelectEqPreset = {},
                    onEqBandLevelChanged = { _, _ -> },
                    onToggleFavoriteTrack = {},
                    onRemoveOfflineTrack = {},
                    onCreatePlaylist = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onUpdateBluetoothSettings = {},
                    onOpenBluetoothSettings = {},
                    onActiveTogglePlayPause = {},
                    onActivePrevious = {},
                    onActiveNext = {},
                    onActiveSeekBy = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("broken.example.com").assertIsDisplayed()
        composeTestRule.onNodeWithTag("retry_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("error_change_url_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_music_url_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_movies_url_input").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `WebViewConfigurator neutralizes speculation rules and ignores prefetch or aborted errors`() {
        val songUrl = "https://music.1412520.xyz/https://music.apple.com/ca/song/snookie/684879"

        // Cloudflare Speed Brain speculation-rules endpoint on allowed host is neutralized
        assertTrue(WebViewConfigurator.isSpeculationRulesRequest("https://music.1412520.xyz/cdn-cgi/speculation", AppTab.MUSIC))
        assertFalse(WebViewConfigurator.isSpeculationRulesRequest("https://evil.example.com/cdn-cgi/speculation", AppTab.MUSIC))
        assertFalse(WebViewConfigurator.isSpeculationRulesRequest(songUrl, AppTab.MUSIC))

        // Prefetch headers are detected case-insensitively
        assertTrue(WebViewConfigurator.isPrefetchRequest(mapOf("Sec-Purpose" to "prefetch")))
        assertTrue(WebViewConfigurator.isPrefetchRequest(mapOf("purpose" to "prerender")))
        assertFalse(WebViewConfigurator.isPrefetchRequest(mapOf("Accept" to "text/html")))

        // Aborted, cache-miss, prefetch, non-HTTPS, and external-host errors must NOT trigger No Connection
        assertFalse(
            WebViewConfigurator.shouldReportMainFrameError(
                url = songUrl,
                errorCode = -1,
                description = "net::ERR_ABORTED",
                headers = emptyMap(),
                tab = AppTab.MUSIC,
            ),
        )
        assertFalse(
            WebViewConfigurator.shouldReportMainFrameError(
                url = songUrl,
                errorCode = -1,
                description = "net::ERR_CACHE_MISS",
                headers = emptyMap(),
                tab = AppTab.MUSIC,
            ),
        )
        assertFalse(
            WebViewConfigurator.shouldReportMainFrameError(
                url = songUrl,
                errorCode = -2,
                description = "net::ERR_INTERNET_DISCONNECTED",
                headers = mapOf("Sec-Purpose" to "prefetch"),
                tab = AppTab.MUSIC,
            ),
        )
        assertFalse(
            WebViewConfigurator.shouldReportMainFrameError(
                url = "https://other.example.com/page",
                errorCode = -2,
                description = "net::ERR_NAME_NOT_RESOLVED",
                headers = emptyMap(),
                tab = AppTab.MUSIC,
            ),
        )

        // Genuine main-frame offline error on the allowed host IS reported
        assertTrue(
            WebViewConfigurator.shouldReportMainFrameError(
                url = songUrl,
                errorCode = -2,
                description = "net::ERR_INTERNET_DISCONNECTED",
                headers = mapOf("Accept" to "text/html"),
                tab = AppTab.MUSIC,
            ),
        )

        // HTTP 5xx only triggers overlay for real HTML main-frame responses on the allowed host
        assertFalse(
            WebViewConfigurator.shouldReportMainFrameHttpError(
                url = songUrl,
                statusCode = 404,
                mimeType = "text/html",
                headers = emptyMap(),
                tab = AppTab.MUSIC,
            ),
        )
        assertFalse(
            WebViewConfigurator.shouldReportMainFrameHttpError(
                url = songUrl,
                statusCode = 502,
                mimeType = "application/json",
                headers = emptyMap(),
                tab = AppTab.MUSIC,
            ),
        )
        assertFalse(
            WebViewConfigurator.shouldReportMainFrameHttpError(
                url = songUrl,
                statusCode = 503,
                mimeType = "text/html",
                headers = mapOf("Sec-Purpose" to "prefetch"),
                tab = AppTab.MUSIC,
            ),
        )
        assertTrue(
            WebViewConfigurator.shouldReportMainFrameHttpError(
                url = songUrl,
                statusCode = 502,
                mimeType = "text/html; charset=utf-8",
                headers = emptyMap(),
                tab = AppTab.MUSIC,
            ),
        )
    }
}
