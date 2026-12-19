package com.example

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.util.Locale

/**
 * Custom WebView that keeps JavaScript timers and HTML5 audio active when the Music tab
 * is hidden or the app moves to the background.
 */
class BackgroundFriendlyWebView(
    context: Context,
    @Volatile var keepAliveInBackground: Boolean = false,
) : WebView(context) {

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (keepAliveInBackground && visibility != View.VISIBLE) {
            // Keep JS/audio timers active only while background audio playback is active
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
        }
    }
}

/**
 * Centralizes WebView security settings, domain locking, downloads, fullscreen hooks,
 * pull-to-refresh integration, and state persistence for both StreamHub tabs.
 */
object WebViewConfigurator {

    interface TabWebCallbacks {
        fun onProgressChanged(tab: AppTab, progress: Int)
        fun onPageError(tab: AppTab, isError: Boolean, failedUrl: String?)
        fun onExternalLinkError()
        fun onBlockedRedirect(tab: AppTab, url: String)
        fun onDownloadEvent(messageRes: Int, fileName: String?, isAudio: Boolean = false)
        fun onDownloadEnqueued(
            downloadId: Long,
            fileName: String,
            mimeType: String?,
            isAudio: Boolean,
            sourceUrl: String = "",
        ) {}
        fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback)
        fun onHideCustomView()
        fun onPageFinished(tab: AppTab, view: WebView)
    }

    private val externalSchemes = setOf("mailto", "market", "tel", "sms", "geo")

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(
        context: Context,
        webView: WebView,
        tab: AppTab,
        swipeRefreshLayout: SwipeRefreshLayout?,
        bridge: WebBridge,
        callbacks: TabWebCallbacks,
    ) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false

            // Hardened file & content access restrictions
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false

            // HTTPS only: block mixed HTTP content inside HTTPS pages
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            // Block popup windows
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false

            // Modern rendering & viewport behavior
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
        }

        // Enable cookies & third-party cookies (required for embedded media auth/players)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        // Disable long-press visual noise and configure smooth scrolling
        webView.isLongClickable = true
        webView.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY

        // Register JS interface bridge per tab
        if (tab == AppTab.MUSIC) {
            webView.addJavascriptInterface(bridge, WebBridge.MUSIC_INTERFACE_NAME)
        } else {
            webView.addJavascriptInterface(bridge, WebBridge.MOVIES_INTERFACE_NAME)
        }

        // Pull-to-refresh only when WebView is scrolled to the very top
        swipeRefreshLayout?.setOnChildScrollUpCallback { _, _ ->
            webView.scrollY > 0
        }
        swipeRefreshLayout?.setOnRefreshListener {
            callbacks.onPageError(tab, isError = false, failedUrl = null)
            webView.reload()
        }

        // File downloads routed through Android DownloadManager (and WebBridge for blob:/data:)
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.isNullOrBlank()) {
                callbacks.onDownloadEvent(R.string.download_failed, null, false)
                return@setDownloadListener
            }
            val parsedName = extractFileNameFromDisposition(contentDisposition)
            if (url.startsWith("blob:", ignoreCase = true) || url.startsWith("data:", ignoreCase = true)) {
                WebBridge.handleBrowserDownloadUrl(webView, url, parsedName)
                return@setDownloadListener
            }
            val parsed = Uri.parse(url)
            if (!"https".equals(parsed.scheme, ignoreCase = true)) {
                callbacks.onDownloadEvent(R.string.download_failed, null, false)
                return@setDownloadListener
            }
            startDownload(
                context = context,
                uri = parsed,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                suggestedName = parsedName,
                forceAudio = (tab == AppTab.MUSIC),
                callbacks = callbacks,
            )
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                val uri = request.url ?: return true
                val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()

                // Handle genuinely external links only when explicitly tapped by the user
                if (scheme in externalSchemes) {
                    if (request.hasGesture()) {
                        openExternalHandler(context, uri, callbacks)
                    }
                    return true
                }

                // Block non-HTTPS schemes completely
                if (scheme != "https") {
                    return true
                }

                // Allow explicit user-tapped audio or download links even on CDN domains
                val looksLikeDownload = LocalMusicRepository.isAudioFileName(uri.lastPathSegment.orEmpty()) ||
                    Regex("(/download|/dl)([/?]|$)|[?&](download|dl|export|attachment)=", RegexOption.IGNORE_CASE)
                        .containsMatchIn(uri.toString())
                if (tab == AppTab.MUSIC && looksLikeDownload && (request.hasGesture() || !isAllowedHost(uri.host, tab))) {
                    enqueueDirectDownload(
                        context = context,
                        url = uri.toString(),
                        userAgent = view.settings.userAgentString,
                        contentDisposition = null,
                        mimeType = null,
                        suggestedName = uri.lastPathSegment?.takeIf { LocalMusicRepository.isAudioFileName(it) },
                        forceAudio = true,
                        callbacks = callbacks,
                    )
                    return true
                }

                // Keep each tab strictly on its own domain for main-frame navigations
                if (request.isForMainFrame && !isAllowedHost(uri.host, tab)) {
                    callbacks.onBlockedRedirect(tab, uri.toString())
                    return true
                }

                return false
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                callbacks.onPageError(tab, isError = false, failedUrl = null)
            }

            override fun onPageCommitVisible(view: WebView, url: String?) {
                super.onPageCommitVisible(view, url)
                if (tab == AppTab.MUSIC) {
                    WebBridge.injectMusicBridgeScript(view)
                } else {
                    WebBridge.injectMoviesBridgeScript(view)
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                swipeRefreshLayout?.isRefreshing = false
                if (tab == AppTab.MUSIC) {
                    WebBridge.injectMusicBridgeScript(view)
                } else {
                    WebBridge.injectMoviesBridgeScript(view)
                }
                callbacks.onPageFinished(tab, view)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    swipeRefreshLayout?.isRefreshing = false
                    callbacks.onPageError(
                        tab = tab,
                        isError = true,
                        failedUrl = request.url?.toString(),
                    )
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request.isForMainFrame && errorResponse.statusCode >= 500) {
                    swipeRefreshLayout?.isRefreshing = false
                    callbacks.onPageError(
                        tab = tab,
                        isError = true,
                        failedUrl = request.url?.toString(),
                    )
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: android.webkit.RenderProcessGoneDetail,
            ): Boolean {
                swipeRefreshLayout?.isRefreshing = false
                callbacks.onPageError(
                    tab = tab,
                    isError = true,
                    failedUrl = view.url ?: tab.url,
                )
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                callbacks.onProgressChanged(tab, newProgress)
                if (newProgress >= 100) {
                    swipeRefreshLayout?.isRefreshing = false
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view != null && callback != null) {
                    callbacks.onShowCustomView(view, callback)
                } else {
                    super.onShowCustomView(view, callback)
                }
            }

            override fun onHideCustomView() {
                callbacks.onHideCustomView()
            }
        }
    }

    fun isAllowedHost(host: String?, tab: AppTab): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.lowercase(Locale.ROOT).removePrefix("www.")
        val target = tab.baseHost.lowercase(Locale.ROOT).removePrefix("www.")
        return normalized == target || normalized.endsWith(".$target")
    }

    fun saveState(webView: WebView?, bundle: Bundle, key: String) {
        if (webView == null) return
        val state = Bundle()
        webView.saveState(state)
        bundle.putBundle(key, state)
    }

    fun restoreState(webView: WebView?, bundle: Bundle?, key: String): Boolean {
        if (webView == null || bundle == null) return false
        val state = bundle.getBundle(key) ?: return false
        return webView.restoreState(state) != null
    }

    private fun openExternalHandler(
        context: Context,
        uri: Uri,
        callbacks: TabWebCallbacks,
    ) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            callbacks.onExternalLinkError()
        } catch (_: SecurityException) {
            callbacks.onExternalLinkError()
        }
    }

    fun enqueueDirectDownload(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        suggestedName: String? = null,
        forceAudio: Boolean = false,
        callbacks: TabWebCallbacks,
    ) {
        val parsed = Uri.parse(url)
        if (!"https".equals(parsed.scheme, ignoreCase = true)) {
            callbacks.onDownloadEvent(R.string.download_failed, null, false)
            return
        }
        startDownload(
            context = context,
            uri = parsed,
            userAgent = userAgent,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            suggestedName = suggestedName,
            forceAudio = forceAudio,
            callbacks = callbacks,
        )
    }

    private fun startDownload(
        context: Context,
        uri: Uri,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        suggestedName: String? = null,
        forceAudio: Boolean = false,
        callbacks: TabWebCallbacks,
    ) {
        try {
            val dispositionName = extractFileNameFromDisposition(contentDisposition)
            val guessed = suggestedName?.takeIf { it.isNotBlank() }
                ?: dispositionName
                ?: URLUtil.guessFileName(uri.toString(), contentDisposition, mimeType)
            val lowerExt = guessed.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val isExplicitNonAudio = lowerExt in setOf("pdf", "zip", "rar", "jpg", "jpeg", "png", "gif", "webp", "txt", "json", "apk", "mp4", "mkv")
            val isAudio = !isExplicitNonAudio && (forceAudio || LocalMusicRepository.isAudioDownload(guessed, mimeType))
            val fileName = if (isAudio) {
                val ext = LocalMusicRepository.guessAudioExtension(guessed, mimeType)
                LocalMusicRepository.sanitizeFileName(guessed, ext)
            } else {
                guessed
            }
            val request = DownloadManager.Request(uri).apply {
                setTitle(fileName)
                setDescription(context.getString(R.string.app_name))
                val resolvedMime = if (isAudio) {
                    mimeType?.takeIf { it.startsWith("audio/") }
                        ?: LocalMusicRepository.mimeForExtension(
                            LocalMusicRepository.guessAudioExtension(fileName, mimeType),
                        )
                } else {
                    mimeType
                }
                if (!resolvedMime.isNullOrBlank()) setMimeType(resolvedMime)
                if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                val cookies = CookieManager.getInstance().getCookie(uri.toString())
                    ?: CookieManager.getInstance().getCookie(AppTab.MUSIC.url)
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                addRequestHeader("Referer", AppTab.MUSIC.url)
                addRequestHeader("Origin", AppTab.MUSIC.url.trimEnd('/'))
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                if (isAudio) {
                    setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MUSIC, fileName)
                } else {
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                }
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            if (dm != null) {
                val downloadId = dm.enqueue(request)
                callbacks.onDownloadEnqueued(downloadId, fileName, mimeType, isAudio, uri.toString())
                callbacks.onDownloadEvent(
                    if (isAudio) R.string.download_audio_started else R.string.download_started,
                    fileName,
                    isAudio,
                )
            } else {
                callbacks.onDownloadEvent(R.string.download_failed, null, false)
            }
        } catch (_: Exception) {
            callbacks.onDownloadEvent(R.string.download_failed, null, false)
        }
    }

    private fun extractFileNameFromDisposition(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val utf8Match = Regex("filename\\*\\s*=\\s*UTF-8''([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
            .find(contentDisposition)
        if (utf8Match != null) {
            val decoded = try {
                java.net.URLDecoder.decode(utf8Match.groupValues[1].trim().trim('"'), "UTF-8")
            } catch (_: Exception) {
                utf8Match.groupValues[1].trim().trim('"')
            }
            if (decoded.isNotBlank()) return decoded
        }
        val plainMatch = Regex("filename\\s*=\\s*\"?([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE)
            .find(contentDisposition)
        return plainMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
    }
}
