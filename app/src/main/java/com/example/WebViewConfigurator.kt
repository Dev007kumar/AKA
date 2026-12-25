package com.example

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
 * and state persistence for both StreamHub tabs.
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
        fun onInternalDownloadRequested(
            url: String,
            fileName: String,
            mimeType: String?,
            userAgent: String?,
            contentDisposition: String?,
            contentLength: Long,
            refererUrl: String,
            isAudio: Boolean,
        ): Boolean = false
        fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback)
        fun onHideCustomView()
        fun onPageFinished(tab: AppTab, view: WebView)
        fun onRenderProcessGone(tab: AppTab, failedUrl: String?) {}
    }

    private val externalSchemes = setOf("mailto", "market", "tel", "sms", "geo")

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(
        context: Context,
        webView: WebView,
        tab: AppTab,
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
            textZoom = 100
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
        if (tab == AppTab.MUSIC) {
            // Prevent top overscroll / pull-to-refresh gestures from reloading the page and stopping audio
            webView.overScrollMode = View.OVER_SCROLL_NEVER
        }

        // Register JS interface bridge per tab
        if (tab == AppTab.MUSIC) {
            webView.addJavascriptInterface(bridge, WebBridge.MUSIC_INTERFACE_NAME)
        } else {
            webView.addJavascriptInterface(bridge, WebBridge.MOVIES_INTERFACE_NAME)
        }

        // Catch every download request inside the app (internal downloader for songs, never handed to browser)
        webView.setDownloadListener(
            StreamHubDownloadListener(
                context = context,
                webView = webView,
                tab = tab,
                callbacks = callbacks,
            ),
        )

        webView.webViewClient = object : WebViewClient() {
            private var mainFrameErrorInCurrentLoad = false

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val urlStr = request.url?.toString()
                if (isSpeculationRulesRequest(urlStr, tab)) {
                    return WebResourceResponse(
                        "application/speculationrules+json",
                        "UTF-8",
                        200,
                        "OK",
                        mapOf("Cache-Control" to "no-store"),
                        """{"prefetch":[]}""".byteInputStream(Charsets.UTF_8),
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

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
                    val urlStr = uri.toString()
                    val pathName = uri.lastPathSegment?.takeIf { LocalMusicRepository.isAudioFileName(it) }
                    val (resolvedName, resolvedMime) = resolveAudioFileNameAndMime(
                        url = urlStr,
                        suggestedName = pathName,
                        contentDisposition = null,
                        mimeType = null,
                    )
                    val referer = view.url?.takeIf { it.startsWith("https://", ignoreCase = true) }
                        ?: WebUrlConfig.currentUrl(tab)
                    val handledInternally = callbacks.onInternalDownloadRequested(
                        url = urlStr,
                        fileName = resolvedName,
                        mimeType = resolvedMime,
                        userAgent = view.settings.userAgentString,
                        contentDisposition = null,
                        contentLength = 0L,
                        refererUrl = referer,
                        isAudio = true,
                    )
                    if (!handledInternally) {
                        enqueueDirectDownload(
                            context = context,
                            url = urlStr,
                            userAgent = view.settings.userAgentString,
                            contentDisposition = null,
                            mimeType = null,
                            suggestedName = pathName,
                            forceAudio = true,
                            tab = tab,
                            callbacks = callbacks,
                        )
                    }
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
                mainFrameErrorInCurrentLoad = false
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
                if (tab == AppTab.MUSIC) {
                    WebBridge.injectMusicBridgeScript(view)
                } else {
                    WebBridge.injectMoviesBridgeScript(view)
                }
                if (!mainFrameErrorInCurrentLoad) {
                    callbacks.onPageError(tab, isError = false, failedUrl = null)
                }
                callbacks.onPageFinished(tab, view)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                super.onReceivedError(view, request, error)
                val reqUrl = request.url?.toString()
                val description = error.description?.toString()
                if (request.isForMainFrame && shouldReportMainFrameError(
                        url = reqUrl,
                        errorCode = error.errorCode,
                        description = description,
                        headers = request.requestHeaders,
                        tab = tab,
                    )
                ) {
                    Log.w(
                        "StreamHubWeb",
                        "Main-frame error on ${tab.id}: code=${error.errorCode} desc=${description.orEmpty()}",
                    )
                    mainFrameErrorInCurrentLoad = true
                    callbacks.onPageError(
                        tab = tab,
                        isError = true,
                        failedUrl = reqUrl,
                    )
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                val reqUrl = request.url?.toString()
                if (request.isForMainFrame && shouldReportMainFrameHttpError(
                        url = reqUrl,
                        statusCode = errorResponse.statusCode,
                        mimeType = errorResponse.mimeType,
                        headers = request.requestHeaders,
                        tab = tab,
                    )
                ) {
                    Log.w(
                        "StreamHubWeb",
                        "Main-frame HTTP ${errorResponse.statusCode} on ${tab.id}",
                    )
                    mainFrameErrorInCurrentLoad = true
                    callbacks.onPageError(
                        tab = tab,
                        isError = true,
                        failedUrl = reqUrl,
                    )
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError,
            ) {
                // Fail closed: never bypass TLS certificate verification
                handler.cancel()
                val errorUrl = error.url.orEmpty()
                val errorHost = try {
                    Uri.parse(errorUrl).host
                } catch (_: Exception) {
                    null
                }
                Log.w(
                    "StreamHubWeb",
                    "Blocked untrusted SSL cert on ${tab.id}: code=${error.primaryError} host=${errorHost ?: "unknown"}",
                )
                val activeTabUrl = WebUrlConfig.currentUrl(tab)
                val isMainFrameHost = errorHost != null && isAllowedHost(errorHost, tab) &&
                    (view.url.isNullOrBlank() || errorUrl == view.url || errorUrl.trimEnd('/') == activeTabUrl.trimEnd('/'))
                if (isMainFrameHost) {
                    mainFrameErrorInCurrentLoad = true
                    callbacks.onPageError(
                        tab = tab,
                        isError = true,
                        failedUrl = errorUrl.ifBlank { activeTabUrl },
                    )
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: android.webkit.RenderProcessGoneDetail,
            ): Boolean {
                val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) detail.didCrash() else false
                Log.w("StreamHubWeb", "Render process gone on ${tab.id}: didCrash=$crashed")
                val recoverUrl = view.url?.takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: WebUrlConfig.currentUrl(tab)
                callbacks.onRenderProcessGone(tab, recoverUrl)
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                callbacks.onProgressChanged(tab, newProgress)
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
        val target = WebUrlConfig.currentHost(tab)
        return normalized == target || normalized.endsWith(".$target")
    }

    private val ignorableMainFrameErrorTokens = listOf(
        "ERR_ABORTED",
        "ERR_CACHE_MISS",
        "ERR_BLOCKED_BY_CLIENT",
        "ERR_BLOCKED_BY_ORB",
        "ERR_BLOCKED_BY_RESPONSE",
        "ERR_DISALLOWED_URL_SCHEME",
        "ERR_UNKNOWN_URL_SCHEME",
        "ERR_UNSAFE_REDIRECT",
    )

    internal fun isPrefetchRequest(headers: Map<String, String>?): Boolean {
        if (headers.isNullOrEmpty()) return false
        for ((key, value) in headers) {
            val lowerKey = key.lowercase(Locale.ROOT)
            if (lowerKey == "sec-purpose" || lowerKey == "purpose" || lowerKey == "x-purpose") {
                val lowerVal = value.lowercase(Locale.ROOT)
                if ("prefetch" in lowerVal || "prerender" in lowerVal || "preview" in lowerVal) {
                    return true
                }
            }
        }
        return false
    }

    internal fun isSpeculationRulesRequest(url: String?, tab: AppTab): Boolean {
        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) return false
        val parsed = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        if (!isAllowedHost(parsed.host, tab)) return false
        return parsed.encodedPath?.lowercase(Locale.ROOT) == "/cdn-cgi/speculation"
    }

    internal fun shouldReportMainFrameError(
        url: String?,
        errorCode: Int,
        description: String?,
        headers: Map<String, String>?,
        tab: AppTab,
    ): Boolean {
        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) return false
        if (isPrefetchRequest(headers)) return false
        if (errorCode == WebViewClient.ERROR_UNSUPPORTED_SCHEME) return false
        val host = try {
            Uri.parse(url).host
        } catch (_: Exception) {
            null
        }
        if (!isAllowedHost(host, tab)) return false
        val upperDesc = description.orEmpty().uppercase(Locale.ROOT)
        if (ignorableMainFrameErrorTokens.any { it in upperDesc }) return false
        return true
    }

    internal fun shouldReportMainFrameHttpError(
        url: String?,
        statusCode: Int,
        mimeType: String?,
        headers: Map<String, String>?,
        tab: AppTab,
    ): Boolean {
        if (statusCode < 500) return false
        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) return false
        if (isPrefetchRequest(headers)) return false
        val host = try {
            Uri.parse(url).host
        } catch (_: Exception) {
            null
        }
        if (!isAllowedHost(host, tab)) return false
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalizedMime.isNotEmpty() && normalizedMime != "text/html" && normalizedMime != "application/xhtml+xml") {
            return false
        }
        return true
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
        tab: AppTab = AppTab.MUSIC,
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
            tab = tab,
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
        tab: AppTab = AppTab.MUSIC,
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
                val tabUrl = WebUrlConfig.currentUrl(tab)
                val cookies = CookieManager.getInstance().getCookie(uri.toString())
                    ?: tabUrl.takeIf { it.isNotBlank() }?.let { CookieManager.getInstance().getCookie(it) }
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                if (tabUrl.startsWith("https://", ignoreCase = true)) {
                    addRequestHeader("Referer", tabUrl)
                    addRequestHeader("Origin", WebUrlConfig.currentOrigin(tab))
                }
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

    private class StreamHubDownloadListener(
        private val context: Context,
        private val webView: WebView,
        private val tab: AppTab,
        private val callbacks: TabWebCallbacks,
    ) : DownloadListener {
        override fun onDownloadStart(
            url: String?,
            userAgent: String?,
            contentDisposition: String?,
            mimeType: String?,
            contentLength: Long,
        ) {
            if (url.isNullOrBlank()) {
                callbacks.onDownloadEvent(R.string.download_failed, null, false)
                return
            }

            val parsedName = extractFileNameFromDisposition(contentDisposition)

            // Catch blob: and data: song downloads and stream them through the in-app JS bridge
            if (url.startsWith("blob:", ignoreCase = true) || url.startsWith("data:", ignoreCase = true)) {
                WebBridge.handleBrowserDownloadUrl(webView, url, parsedName)
                return
            }

            val parsed = Uri.parse(url)
            if (!"https".equals(parsed.scheme, ignoreCase = true)) {
                callbacks.onDownloadEvent(R.string.download_failed, null, false)
                return
            }

            val guessed = parsedName
                ?: URLUtil.guessFileName(url, contentDisposition, mimeType)
            val isExplicitNonAudio = isExplicitNonAudioExtension(guessed)
            val isAudio = !isExplicitNonAudio &&
                (tab == AppTab.MUSIC || LocalMusicRepository.isAudioDownload(guessed, mimeType))

            // Route song downloads directly into the app's internal HTTPS downloader
            if (isAudio) {
                val (safeFileName, resolvedMime) = resolveAudioFileNameAndMime(
                    url = url,
                    suggestedName = parsedName,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                )
                val referer = webView.url
                    ?.takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: WebUrlConfig.currentUrl(tab)
                val handledInternally = callbacks.onInternalDownloadRequested(
                    url = url,
                    fileName = safeFileName,
                    mimeType = resolvedMime,
                    userAgent = userAgent ?: webView.settings.userAgentString,
                    contentDisposition = contentDisposition,
                    contentLength = contentLength.coerceAtLeast(0L),
                    refererUrl = referer,
                    isAudio = true,
                )
                if (handledInternally) return
            }

            // Non-audio files (or fallback) stay inside the app via DownloadManager
            startDownload(
                context = context,
                uri = parsed,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                suggestedName = parsedName,
                forceAudio = isAudio,
                tab = tab,
                callbacks = callbacks,
            )
        }
    }

    private fun isExplicitNonAudioExtension(fileName: String): Boolean {
        val lowerExt = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return lowerExt in setOf(
            "pdf", "zip", "rar", "jpg", "jpeg", "png", "gif", "webp",
            "txt", "json", "apk", "mp4", "mkv",
        )
    }

    internal fun resolveAudioFileNameAndMime(
        url: String,
        suggestedName: String?,
        contentDisposition: String?,
        mimeType: String?,
    ): Pair<String, String> {
        val dispositionName = extractFileNameFromDisposition(contentDisposition)
        val raw = dispositionName
            ?: suggestedName?.takeIf { it.isNotBlank() }
            ?: URLUtil.guessFileName(url, contentDisposition, mimeType)
        val ext = LocalMusicRepository.guessAudioExtension(raw, mimeType)
        val safeName = LocalMusicRepository.sanitizeFileName(raw, ext)
        val resolvedMime = mimeType?.takeIf { it.startsWith("audio/") }
            ?: LocalMusicRepository.mimeForExtension(ext)
        return safeName to resolvedMime
    }

    internal fun extractFileNameFromDisposition(contentDisposition: String?): String? {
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
