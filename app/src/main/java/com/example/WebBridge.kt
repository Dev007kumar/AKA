package com.example

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView

/**
 * JavaScript bridge connecting the Music and Movies WebViews to native Android playback
 * controls and song download handling (including blob:, data:, and direct HTTPS audio files).
 */
class WebBridge(
    private val listener: BridgeListener,
) {
    interface BridgeListener {
        fun onMetadataChanged(title: String, artist: String, album: String, artworkUrl: String) {}
        fun onPlaybackStateChanged(isPlaying: Boolean) {}
        fun onPositionChanged(positionMs: Long, durationMs: Long) {}
        fun onMovieVideoStarted() {}
        fun onMovieVideoPaused() {}

        // Song download bridge callbacks
        fun onBeginBlobDownload(downloadId: String, fileName: String, mimeType: String, totalLength: Long = 0L) {}
        fun onAppendBlobChunk(downloadId: String, base64Chunk: String) {}
        fun onFinishBlobDownload(downloadId: String) {}
        fun onFailBlobDownload(downloadId: String, reason: String) {}
        fun onDirectAudioDownloadRequested(url: String, fileName: String, mimeType: String) {}
        fun onDownloadUnavailable(reason: String) {}
        fun onMusicSidebarAvailabilityChanged(available: Boolean) {}
        fun onMusicSidebarOpenChanged(isOpen: Boolean) {}
        fun onWebFavoriteAction(
            action: String,
            title: String,
            artist: String,
            album: String,
            artworkUrl: String,
            pageUrl: String,
        ) {}
        fun onWebAddToPlaylistAction(
            playlistName: String,
            title: String,
            artist: String,
            album: String,
            artworkUrl: String,
            pageUrl: String,
        ) {}
        fun onSitePlaylistsSynced(playlistsJson: String) {}
        fun onSitePlaylistTracksSynced(playlistName: String, playlistUrl: String, tracksJson: String) {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onMetadata(title: String?, artist: String?, album: String?, artworkUrl: String?) {
        val safeTitle = title?.trim().orEmpty()
        val safeArtist = artist?.trim().orEmpty()
        val safeAlbum = album?.trim().orEmpty()
        val safeArtwork = artworkUrl?.trim().orEmpty()
        mainHandler.post {
            listener.onMetadataChanged(safeTitle, safeArtist, safeAlbum, safeArtwork)
        }
    }

    @JavascriptInterface
    fun onPlaybackState(isPlaying: Boolean) {
        mainHandler.post {
            listener.onPlaybackStateChanged(isPlaying)
        }
    }

    @JavascriptInterface
    fun onPosition(positionMs: Double, durationMs: Double) {
        val pos = if (positionMs.isFinite() && positionMs >= 0) positionMs.toLong() else 0L
        val dur = if (durationMs.isFinite() && durationMs >= 0) durationMs.toLong() else 0L
        mainHandler.post {
            listener.onPositionChanged(pos, dur)
        }
    }

    @JavascriptInterface
    fun onVideoStarted() {
        mainHandler.post {
            listener.onMovieVideoStarted()
        }
    }

    @JavascriptInterface
    fun onVideoPaused() {
        mainHandler.post {
            listener.onMovieVideoPaused()
        }
    }

    // Chunked blob/data download callbacks run directly on the bridge thread for fast binary streaming
    @JavascriptInterface
    fun beginBlobDownload(downloadId: String?, fileName: String?, mimeType: String?, totalLength: Double) {
        val id = downloadId?.trim().orEmpty()
        if (id.isEmpty()) return
        val safeTotal = if (totalLength.isFinite() && totalLength > 0) totalLength.toLong() else 0L
        listener.onBeginBlobDownload(
            downloadId = id,
            fileName = fileName?.trim().orEmpty(),
            mimeType = mimeType?.trim().orEmpty(),
            totalLength = safeTotal,
        )
    }

    @JavascriptInterface
    fun appendBlobChunk(downloadId: String?, base64Chunk: String?) {
        val id = downloadId?.trim().orEmpty()
        val chunk = base64Chunk.orEmpty()
        if (id.isEmpty() || chunk.isEmpty()) return
        listener.onAppendBlobChunk(id, chunk)
    }

    @JavascriptInterface
    fun finishBlobDownload(downloadId: String?) {
        val id = downloadId?.trim().orEmpty()
        if (id.isEmpty()) return
        listener.onFinishBlobDownload(id)
    }

    @JavascriptInterface
    fun failBlobDownload(downloadId: String?, reason: String?) {
        val id = downloadId?.trim().orEmpty()
        if (id.isEmpty()) return
        listener.onFailBlobDownload(id, reason?.trim().orEmpty())
    }

    @JavascriptInterface
    fun onDirectDownload(url: String?, fileName: String?, mimeType: String?) {
        val safeUrl = url?.trim().orEmpty()
        if (safeUrl.isEmpty()) return
        mainHandler.post {
            listener.onDirectAudioDownloadRequested(
                url = safeUrl,
                fileName = fileName?.trim().orEmpty(),
                mimeType = mimeType?.trim().orEmpty(),
            )
        }
    }

    @JavascriptInterface
    fun onDownloadUnavailable(reason: String?) {
        val safeReason = reason?.trim().orEmpty()
        mainHandler.post {
            listener.onDownloadUnavailable(safeReason)
        }
    }

    @JavascriptInterface
    fun onSidebarState(available: Boolean, isOpen: Boolean) {
        mainHandler.post {
            listener.onMusicSidebarAvailabilityChanged(available)
            listener.onMusicSidebarOpenChanged(isOpen)
        }
    }

    @JavascriptInterface
    fun onFavoriteAction(
        action: String?,
        title: String?,
        artist: String?,
        album: String?,
        artworkUrl: String?,
        pageUrl: String?,
    ) {
        val safeAction = when (action?.trim()?.lowercase()) {
            "add" -> "add"
            "remove" -> "remove"
            else -> "toggle"
        }
        val safeTitle = title?.trim().orEmpty()
        val safeArtist = artist?.trim().orEmpty()
        val safeAlbum = album?.trim().orEmpty()
        val safeArtwork = artworkUrl?.trim().orEmpty()
        val safeUrl = pageUrl?.trim().orEmpty()
        mainHandler.post {
            listener.onWebFavoriteAction(
                action = safeAction,
                title = safeTitle,
                artist = safeArtist,
                album = safeAlbum,
                artworkUrl = safeArtwork,
                pageUrl = safeUrl,
            )
        }
    }

    @JavascriptInterface
    fun onAddToPlaylistAction(
        playlistName: String?,
        title: String?,
        artist: String?,
        album: String?,
        artworkUrl: String?,
        pageUrl: String?,
    ) {
        val safePlaylist = playlistName?.trim().orEmpty()
        val safeTitle = title?.trim().orEmpty()
        if (safePlaylist.isEmpty() || safeTitle.isEmpty()) return
        val safeArtist = artist?.trim().orEmpty()
        val safeAlbum = album?.trim().orEmpty()
        val safeArtwork = artworkUrl?.trim().orEmpty()
        val safeUrl = pageUrl?.trim().orEmpty()
        mainHandler.post {
            listener.onWebAddToPlaylistAction(
                playlistName = safePlaylist,
                title = safeTitle,
                artist = safeArtist,
                album = safeAlbum,
                artworkUrl = safeArtwork,
                pageUrl = safeUrl,
            )
        }
    }

    @JavascriptInterface
    fun onSitePlaylists(playlistsJson: String?) {
        val safeJson = playlistsJson?.trim().orEmpty()
        if (safeJson.isEmpty()) return
        mainHandler.post {
            listener.onSitePlaylistsSynced(safeJson)
        }
    }

    @JavascriptInterface
    fun onSitePlaylistTracks(playlistName: String?, playlistUrl: String?, tracksJson: String?) {
        val safeName = playlistName?.trim().orEmpty()
        val safeUrl = playlistUrl?.trim().orEmpty()
        val safeTracks = tracksJson?.trim().orEmpty()
        if (safeTracks.isEmpty() || (safeName.isEmpty() && safeUrl.isEmpty())) return
        mainHandler.post {
            listener.onSitePlaylistTracksSynced(safeName, safeUrl, safeTracks)
        }
    }

    companion object {
        const val MUSIC_INTERFACE_NAME = "AndroidMediaBridge"
        const val MOVIES_INTERFACE_NAME = "AndroidVideoBridge"

        fun sendPlay(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.play();")
        }

        fun sendPause(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.pause();")
        }

        fun sendTogglePlayPause(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.toggle();")
        }

        fun sendNext(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.next();")
        }

        fun sendPrevious(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.previous();")
        }

        fun sendSeekTo(webView: WebView?, positionMs: Long) {
            val sec = positionMs.coerceAtLeast(0L) / 1000.0
            evaluate(webView, "window.__streamhub && window.__streamhub.seekTo($sec);")
        }

        fun sendSeekBy(webView: WebView?, deltaMs: Long) {
            val deltaSec = deltaMs / 1000.0
            evaluate(webView, "window.__streamhub && window.__streamhub.seekBy($deltaSec);")
        }

        fun sendSetVolume(webView: WebView?, volume: Float) {
            val safeVol = volume.coerceIn(0f, 1f)
            evaluate(webView, "window.__streamhub && window.__streamhub.setVolume($safeVol);")
        }

        fun requestDownloadCurrentSong(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.downloadCurrentSong();")
        }

        fun toggleMusicSidebar(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.toggleSidebar();")
        }

        fun closeMusicSidebar(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.closeSidebar();")
        }

        fun syncSitePlaylists(
            webView: WebView?,
            force: Boolean = true,
            callback: ((json: String) -> Unit)? = null,
        ) {
            if (webView == null) {
                callback?.invoke("[]")
                return
            }
            val script = "(function(){return window.__streamhub && window.__streamhub.syncSitePlaylists ? window.__streamhub.syncSitePlaylists($force) : '[]';})();"
            val run: () -> Unit = {
                try {
                    webView.evaluateJavascript(script) { raw ->
                        if (callback == null) return@evaluateJavascript
                        try {
                            if (raw.isNullOrBlank() || raw == "null") {
                                callback("[]")
                                return@evaluateJavascript
                            }
                            val unwrapped = org.json.JSONTokener(raw).nextValue()
                            val jsonStr = if (unwrapped is String) unwrapped else raw
                            callback(jsonStr.ifBlank { "[]" })
                        } catch (_: Throwable) {
                            callback("[]")
                        }
                    }
                } catch (_: Throwable) {
                    callback?.invoke("[]")
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                run()
            } else {
                webView.post(run)
            }
        }

        fun readActiveTrack(
            webView: WebView?,
            callback: (title: String, artist: String, album: String, url: String) -> Unit,
        ) {
            if (webView == null) {
                callback("", "", "", "")
                return
            }
            val run = {
                try {
                    webView.evaluateJavascript(
                        "(function(){return window.__streamhub && window.__streamhub.getActiveTrack ? JSON.stringify(window.__streamhub.getActiveTrack()) : '';})();",
                    ) { raw ->
                        try {
                            if (raw.isNullOrBlank() || raw == "null") {
                                callback("", "", "", "")
                                return@evaluateJavascript
                            }
                            val unwrapped = org.json.JSONTokener(raw).nextValue()
                            val jsonStr = if (unwrapped is String) unwrapped else raw
                            if (jsonStr.isBlank()) {
                                callback("", "", "", "")
                                return@evaluateJavascript
                            }
                            val obj = org.json.JSONObject(jsonStr)
                            callback(
                                obj.optString("title", "").trim(),
                                obj.optString("artist", "").trim(),
                                obj.optString("album", "").trim(),
                                obj.optString("url", "").trim(),
                            )
                        } catch (_: Throwable) {
                            callback("", "", "", "")
                        }
                    }
                } catch (_: Throwable) {
                    callback("", "", "", "")
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                run()
            } else {
                webView.post(run)
            }
        }

        fun handleBrowserDownloadUrl(webView: WebView?, url: String, suggestedName: String?) {
            val escapedUrl = org.json.JSONObject.quote(url)
            val escapedName = org.json.JSONObject.quote(suggestedName.orEmpty())
            evaluate(
                webView,
                "window.__streamhub && window.__streamhub.handleExternalDownload($escapedUrl, $escapedName);",
            )
        }

        fun applyDspSettings(webView: WebView?, settingsJson: String) {
            val escaped = org.json.JSONObject.quote(settingsJson)
            evaluate(
                webView,
                WEB_DSP_JS + "\nwindow.__streamhubDsp && window.__streamhubDsp.applySettings($escaped);",
            )
        }

        fun setDspVisualizerActive(webView: WebView?, active: Boolean) {
            evaluate(
                webView,
                "window.__streamhubDsp && window.__streamhubDsp.setVisualizerActive($active);",
            )
        }

        fun pollDspTelemetry(webView: WebView?, callback: (DspTelemetry) -> Unit) {
            if (webView == null) return
            val run: () -> Unit = {
                try {
                    webView.evaluateJavascript(
                        "(function(){return window.__streamhubDsp && window.__streamhubDsp.getTelemetry ? JSON.stringify(window.__streamhubDsp.getTelemetry()) : '';})();",
                    ) { raw ->
                        try {
                            if (raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
                            val unwrapped = org.json.JSONTokener(raw).nextValue()
                            val jsonStr = if (unwrapped is String) unwrapped else raw
                            if (jsonStr.isBlank()) return@evaluateJavascript
                            val obj = org.json.JSONObject(jsonStr)
                            val specArr = obj.optJSONArray("spectrum")
                            val spec = if (specArr != null) {
                                List(specArr.length()) { i -> specArr.optDouble(i, 0.0).toFloat().coerceIn(0f, 1f) }
                            } else emptyList()
                            val waveArr = obj.optJSONArray("waveform")
                            val wave = if (waveArr != null) {
                                List(waveArr.length()) { i -> waveArr.optDouble(i, 0.0).toFloat().coerceIn(-1f, 1f) }
                            } else emptyList()
                            callback(
                                DspTelemetry(
                                    spectrum = spec,
                                    waveform = wave,
                                    bassEnergy = obj.optDouble("bassEnergy", 0.0).toFloat().coerceIn(0f, 1f),
                                    gainReductionDb = obj.optDouble("gainReductionDb", 0.0).toFloat().coerceIn(-36f, 0f),
                                    peakDb = obj.optDouble("peakDb", -60.0).toFloat().coerceIn(-60f, 0f),
                                    sampleRateHz = obj.optInt("sampleRateHz", 44100),
                                    channelCount = obj.optInt("channelCount", 2),
                                    isLive = obj.optBoolean("isLive", false),
                                    webCorsBlocked = obj.optBoolean("webCorsBlocked", false),
                                    webAttached = obj.optBoolean("webAttached", false),
                                ),
                            )
                        } catch (_: Throwable) {
                            // Ignore transient parse errors
                        }
                    }
                } catch (_: Throwable) {
                    // Ignore if WebView destroyed
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                run()
            } else {
                webView.post(run)
            }
        }

        fun injectMusicBridgeScript(webView: WebView?) {
            evaluate(webView, MUSIC_OBSERVER_JS)
            evaluate(webView, WEB_DSP_JS)
        }

        fun injectMoviesBridgeScript(webView: WebView?) {
            evaluate(webView, MOVIES_OBSERVER_JS)
        }

        private fun evaluate(webView: WebView?, script: String) {
            if (webView == null) return
            val run = {
                try {
                    webView.evaluateJavascript(script, null)
                } catch (_: Throwable) {
                    // Ignore if WebView is already destroyed
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                run()
            } else {
                webView.post(run)
            }
        }

        /**
         * Injects:
         * 1. navigator.mediaSession + HTML5 media metadata/state observer
         * 2. window.__streamhub native transport commands + downloadCurrentSong()
         * 3. URL.createObjectURL blob cache + <a download> click interceptor so blob:, data:,
         *    and direct audio downloads stream reliably into Android device storage.
         */
        private val MUSIC_OBSERVER_JS = """
            (function() {
                if (window.__streamhubInstalled) {
                    if (window.__streamhub && window.__streamhub.syncNow) {
                        window.__streamhub.syncNow();
                    }
                    return;
                }
                window.__streamhubInstalled = true;

                var actionHandlers = {};
                var lastMetaSig = "";
                var lastPlaying = null;
                var lastPosSent = 0;
                var lastMeta = { title: "", artist: "", album: "" };
                var blobRegistry = new Map();
                var dlCounter = 0;

                // Track created Blob objects so even immediately-revoked blob: URLs can be saved
                try {
                    var origCreateObjectURL = URL.createObjectURL.bind(URL);
                    var origRevokeObjectURL = URL.revokeObjectURL.bind(URL);
                    URL.createObjectURL = function(obj) {
                        var url = origCreateObjectURL(obj);
                        try {
                            if (obj && typeof obj.size === "number" && obj.size > 0 && typeof obj.arrayBuffer === "function") {
                                blobRegistry.set(url, obj);
                                if (blobRegistry.size > 24) {
                                    var firstKey = blobRegistry.keys().next().value;
                                    blobRegistry.delete(firstKey);
                                }
                            }
                        } catch (e) {}
                        return url;
                    };
                    URL.revokeObjectURL = function(url) {
                        setTimeout(function() {
                            try { origRevokeObjectURL(url); } catch (e) {}
                        }, 15000);
                    };
                } catch (e) {}

                function isLikelyAudioName(name) {
                    if (!name) return false;
                    return /\.(mp3|m4a|aac|flac|wav|ogg|opus|webm)(\?.*)?$/i.test(String(name));
                }

                function buildSuggestedFileName(rawName, mimeType) {
                    var cleaned = (rawName || "").toString().trim();
                    if (!cleaned && (lastMeta.artist || lastMeta.title)) {
                        cleaned = (lastMeta.artist ? lastMeta.artist + " - " : "") + (lastMeta.title || "track");
                    }
                    if (!cleaned) cleaned = "streamhub_song_" + Date.now();
                    if (!isLikelyAudioName(cleaned)) {
                        var ext = "mp3";
                        var mt = (mimeType || "").toLowerCase();
                        if (mt.indexOf("flac") >= 0) ext = "flac";
                        else if (mt.indexOf("wav") >= 0) ext = "wav";
                        else if (mt.indexOf("ogg") >= 0) ext = "ogg";
                        else if (mt.indexOf("opus") >= 0) ext = "opus";
                        else if (mt.indexOf("mp4") >= 0 || mt.indexOf("m4a") >= 0) ext = "m4a";
                        else if (mt.indexOf("aac") >= 0) ext = "aac";
                        else if (mt.indexOf("webm") >= 0) ext = "webm";
                        cleaned = cleaned + "." + ext;
                    }
                    return cleaned;
                }

                function sendBlobToNative(blob, fileName, mimeHint) {
                    if (!window.AndroidMediaBridge || !blob) return;
                    var id = "dl_" + Date.now() + "_" + (++dlCounter);
                    var mime = mimeHint || blob.type || "audio/mpeg";
                    var finalName = buildSuggestedFileName(fileName, mime);
                    try {
                        window.AndroidMediaBridge.beginBlobDownload(id, finalName, mime, blob.size || 0);
                    } catch (e) {
                        return;
                    }
                    var reader = new FileReader();
                    reader.onerror = function() {
                        try { window.AndroidMediaBridge.failBlobDownload(id, "read_error"); } catch (e) {}
                    };
                    reader.onload = function() {
                        try {
                            var dataUrl = String(reader.result || "");
                            var comma = dataUrl.indexOf(",");
                            var base64 = comma >= 0 ? dataUrl.substring(comma + 1) : dataUrl;
                            var chunkSize = 262144; // 256 KB chars per JNI call (aligned to 4)
                            for (var offset = 0; offset < base64.length; offset += chunkSize) {
                                window.AndroidMediaBridge.appendBlobChunk(id, base64.substring(offset, offset + chunkSize));
                            }
                            window.AndroidMediaBridge.finishBlobDownload(id);
                        } catch (e) {
                            try { window.AndroidMediaBridge.failBlobDownload(id, String(e)); } catch (err) {}
                        }
                    };
                    reader.readAsDataURL(blob);
                }

                function handleDataUrlDownload(dataUrl, fileName) {
                    if (!window.AndroidMediaBridge || !dataUrl) return;
                    var id = "dl_" + Date.now() + "_" + (++dlCounter);
                    var header = dataUrl.substring(0, Math.min(dataUrl.length, 128));
                    var semi = header.indexOf(";");
                    var comma = dataUrl.indexOf(",");
                    var mime = "audio/mpeg";
                    if (header.indexOf("data:") === 0) {
                        var endIdx = semi > 5 ? semi : comma;
                        if (endIdx > 5) mime = header.substring(5, endIdx);
                    }
                    var finalName = buildSuggestedFileName(fileName, mime);
                    var base64 = comma >= 0 ? dataUrl.substring(comma + 1) : "";
                    if (!base64) return;
                    var estBytes = Math.floor(base64.length * 0.75);
                    try {
                        window.AndroidMediaBridge.beginBlobDownload(id, finalName, mime, estBytes);
                        var chunkSize = 262144;
                        for (var offset = 0; offset < base64.length; offset += chunkSize) {
                            window.AndroidMediaBridge.appendBlobChunk(id, base64.substring(offset, offset + chunkSize));
                        }
                        window.AndroidMediaBridge.finishBlobDownload(id);
                    } catch (e) {
                        try { window.AndroidMediaBridge.failBlobDownload(id, String(e)); } catch (err) {}
                    }
                }

                function isLikelyDownloadUrl(url) {
                    if (!url) return false;
                    return /\/download\b|\/dl\b|[?&](download|dl|export|attachment)=/i.test(String(url));
                }

                function handleDownloadHref(href, downloadAttr, hasDownloadAttr) {
                    if (!href) return false;
                    var url = String(href).trim();
                    if (url.indexOf("blob:") === 0) {
                        var cached = blobRegistry.get(url);
                        if (cached) {
                            sendBlobToNative(cached, downloadAttr, cached.type);
                            return true;
                        }
                        fetch(url)
                            .then(function(r) { return r.blob(); })
                            .then(function(b) { sendBlobToNative(b, downloadAttr, b.type); })
                            .catch(function() {
                                if (window.AndroidMediaBridge) {
                                    try { window.AndroidMediaBridge.onDownloadUnavailable("blob_expired"); } catch (e) {}
                                }
                            });
                        return true;
                    }
                    if (url.indexOf("data:audio") === 0 || (url.indexOf("data:") === 0 && (hasDownloadAttr || isLikelyAudioName(downloadAttr)))) {
                        handleDataUrlDownload(url, downloadAttr);
                        return true;
                    }
                    if (url.indexOf("https://") === 0 && (hasDownloadAttr || isLikelyAudioName(url) || isLikelyDownloadUrl(url))) {
                        if (window.AndroidMediaBridge) {
                            try {
                                var fallbackPart = "";
                                try {
                                    var lastSeg = url.split("/").pop().split("?")[0];
                                    if (isLikelyAudioName(lastSeg)) fallbackPart = decodeURIComponent(lastSeg);
                                } catch (err) {}
                                window.AndroidMediaBridge.onDirectDownload(url, buildSuggestedFileName(downloadAttr || fallbackPart, ""), "");
                                return true;
                            } catch (e) {}
                        }
                    }
                    return false;
                }

                // Intercept programmatic <a download> clicks used by SPAs (even detached or empty download="")
                try {
                    var origAnchorClick = HTMLAnchorElement.prototype.click;
                    HTMLAnchorElement.prototype.click = function() {
                        var dlAttr = this.getAttribute("download");
                        var hasDl = dlAttr !== null;
                        var href = this.href || this.getAttribute("href") || "";
                        if ((hasDl || href.indexOf("blob:") === 0 || href.indexOf("data:audio") === 0 || isLikelyDownloadUrl(href)) && handleDownloadHref(href, dlAttr || "", hasDl)) {
                            return;
                        }
                        return origAnchorClick.apply(this, arguments);
                    };
                } catch (e) {}

                // Intercept synthetic MouseEvent('click') dispatched onto detached <a download> elements
                try {
                    var origDispatchEvent = EventTarget.prototype.dispatchEvent;
                    EventTarget.prototype.dispatchEvent = function(ev) {
                        try {
                            if (this && this.tagName === "A" && ev && ev.type === "click") {
                                var dlAttr = this.getAttribute("download");
                                var hasDl = dlAttr !== null;
                                var href = this.href || this.getAttribute("href") || "";
                                if ((hasDl || href.indexOf("blob:") === 0 || href.indexOf("data:audio") === 0) && handleDownloadHref(href, dlAttr || "", hasDl)) {
                                    return false;
                                }
                            }
                        } catch (e) {}
                        return origDispatchEvent.apply(this, arguments);
                    };
                } catch (e) {}

                // Intercept window.open(...) calls used by sites to trigger file downloads
                try {
                    var origWindowOpen = window.open;
                    window.open = function(url) {
                        var href = url ? String(url).trim() : "";
                        if (href && (href.indexOf("blob:") === 0 || href.indexOf("data:audio") === 0 || isLikelyAudioName(href) || isLikelyDownloadUrl(href))) {
                            if (handleDownloadHref(href, "", true)) {
                                return null;
                            }
                        }
                        return origWindowOpen ? origWindowOpen.apply(this, arguments) : null;
                    };
                } catch (e) {}

                // Intercept user-tapped <a download> links
                document.addEventListener("click", function(ev) {
                    var el = ev.target;
                    while (el && el.tagName !== "A") {
                        el = el.parentElement;
                    }
                    if (!el) return;
                    var dlAttr = el.getAttribute("download");
                    var hasDl = dlAttr !== null;
                    var href = el.href || el.getAttribute("href") || "";
                    if ((hasDl || href.indexOf("blob:") === 0 || href.indexOf("data:audio") === 0 || isLikelyDownloadUrl(href)) && handleDownloadHref(href, dlAttr || "", hasDl)) {
                        ev.preventDefault();
                        ev.stopPropagation();
                    }
                }, true);

                function safePostMeta(meta) {
                    if (!window.AndroidMediaBridge) return;
                    var title = (meta.title || "").toString().trim();
                    var artist = (meta.artist || "").toString().trim();
                    var album = (meta.album || "").toString().trim();
                    var artwork = (meta.artwork || "").toString().trim();
                    if (title) lastMeta.title = title;
                    if (artist) lastMeta.artist = artist;
                    if (album) lastMeta.album = album;
                    var sig = title + "|" + artist + "|" + album + "|" + artwork;
                    if (sig !== lastMetaSig && (title || artist || artwork)) {
                        lastMetaSig = sig;
                        try {
                            window.AndroidMediaBridge.onMetadata(title, artist, album, artwork);
                        } catch (e) {}
                    }
                }

                function safePostState(playing) {
                    if (!window.AndroidMediaBridge) return;
                    if (lastPlaying !== playing) {
                        lastPlaying = playing;
                        try {
                            window.AndroidMediaBridge.onPlaybackState(!!playing);
                        } catch (e) {}
                    }
                }

                function safePostPos(posSec, durSec) {
                    if (!window.AndroidMediaBridge) return;
                    var now = Date.now();
                    if (now - lastPosSent < 900) return;
                    lastPosSent = now;
                    try {
                        window.AndroidMediaBridge.onPosition((posSec || 0) * 1000, (durSec || 0) * 1000);
                    } catch (e) {}
                }

                function extractArtwork(artList) {
                    if (!artList || !artList.length) return "";
                    var best = artList[0];
                    var bestSize = 0;
                    for (var i = 0; i < artList.length; i++) {
                        var item = artList[i];
                        var src = item && item.src ? item.src : "";
                        if (!src) continue;
                        var sz = 0;
                        if (item.sizes) {
                            var parts = String(item.sizes).split("x");
                            if (parts.length > 0) sz = parseInt(parts[0], 10) || 0;
                        }
                        if (sz >= bestSize) {
                            bestSize = sz;
                            best = item;
                        }
                    }
                    return best && best.src ? best.src : "";
                }

                function pickDomText(selectors) {
                    for (var i = 0; i < selectors.length; i++) {
                        var el = document.querySelector(selectors[i]);
                        if (el && el.textContent && el.textContent.trim()) {
                            return el.textContent.trim().substring(0, 140);
                        }
                    }
                    return "";
                }

                function pickDomImage(selectors) {
                    for (var i = 0; i < selectors.length; i++) {
                        var img = document.querySelector(selectors[i]);
                        if (img && img.src && (img.src.indexOf("https://") === 0 || img.src.indexOf("data:image") === 0)) {
                            return img.src;
                        }
                    }
                    return "";
                }

                function isGenericSiteTitle(text) {
                    if (!text) return true;
                    var low = String(text).trim().toLowerCase();
                    return low.length === 0 ||
                        low === "music" ||
                        low === "apple music" ||
                        low === "am-hook" ||
                        low === "fantastic" ||
                        low === "streamhub" ||
                        low === "music.1412520.xyz" ||
                        low === String(window.location.hostname || "").toLowerCase() ||
                        low === "home" ||
                        low === "new" ||
                        low === "radio" ||
                        low === "settings" ||
                        low === "search" ||
                        low === "library";
                }

                function isTimestampText(text) {
                    return /^\d{1,2}:\d{2}(:\d{2})?$/.test(String(text || "").trim());
                }

                function extractCleanTextLines(container) {
                    var lines = [];
                    if (!container) return lines;
                    var seen = {};
                    var nodes = container.querySelectorAll("h1, h2, h3, h4, p, span, a, div");
                    for (var i = 0; i < nodes.length && lines.length < 4; i++) {
                        var n = nodes[i];
                        if (n.closest && n.closest("button, [role='button']")) continue;
                        var hasBlockChild = false;
                        for (var c = 0; c < n.children.length; c++) {
                            var tag = (n.children[c].tagName || "").toUpperCase();
                            if (tag === "DIV" || tag === "P" || tag === "H1" || tag === "H2" || tag === "H3" || tag === "H4") {
                                hasBlockChild = true;
                                break;
                            }
                        }
                        if (hasBlockChild) continue;
                        var t = (n.textContent || "").replace(/\s+/g, " ").trim();
                        if (!t || t.length < 2 || t.length > 140) continue;
                        if (isTimestampText(t) || isGenericSiteTitle(t)) continue;
                        var key = t.toLowerCase();
                        if (seen[key]) continue;
                        seen[key] = true;
                        lines.push(t);
                    }
                    return lines;
                }

                function extractTrackFromPlayerBar() {
                    var bar = document.querySelector("[data-sh-player-card='1'], [data-sh-player-bar='1']");
                    if (!bar) return null;
                    var lines = extractCleanTextLines(bar);
                    var img = bar.querySelector("img");
                    var art = img && img.src && (img.src.indexOf("https://") === 0 || img.src.indexOf("data:image") === 0) ? img.src : "";
                    if (lines.length === 0 && !art) return null;
                    return {
                        title: lines.length > 0 ? lines[0] : "",
                        artist: lines.length > 1 ? lines[1] : "",
                        album: "",
                        artwork: art
                    };
                }

                function extractTrackNearElement(el) {
                    if (!el) return null;
                    var inBar = el.closest ? el.closest("[data-sh-player-card='1'], [data-sh-player-bar='1']") : null;
                    if (inBar) {
                        var barMeta = extractTrackFromPlayerBar();
                        if (barMeta && barMeta.title) return barMeta;
                    }
                    var node = el.parentElement;
                    var depth = 0;
                    while (node && node !== document.body && node !== document.documentElement && depth < 6) {
                        var r = node.getBoundingClientRect();
                        if (r.height >= 36 && r.height <= 128 && r.width >= 180) {
                            var lines = extractCleanTextLines(node);
                            if (lines.length >= 1) {
                                var img = node.querySelector("img");
                                var art = img && img.src && (img.src.indexOf("https://") === 0 || img.src.indexOf("data:image") === 0) ? img.src : "";
                                return {
                                    title: lines[0],
                                    artist: lines.length > 1 ? lines[1] : "",
                                    album: "",
                                    artwork: art
                                };
                            }
                        }
                        node = node.parentElement;
                        depth++;
                    }
                    return null;
                }

                function readActiveTrackObject() {
                    try {
                        if (navigator.mediaSession && navigator.mediaSession.metadata) {
                            var m = navigator.mediaSession.metadata;
                            var art = extractArtwork(m.artwork);
                            var mTitle = (m.title || "").trim();
                            if (mTitle && !isGenericSiteTitle(mTitle)) {
                                return {
                                    title: mTitle,
                                    artist: (m.artist || "").trim(),
                                    album: (m.album || "").trim(),
                                    artwork: art,
                                    url: window.location.href || ""
                                };
                            }
                        }
                    } catch (e) {}

                    var domTitle = pickDomText([
                        '[data-testid="track-title"]',
                        '[class*="now-playing"] [class*="title"]',
                        '[class*="player"] [class*="title"]',
                        '[class*="track-title"]',
                        '[class*="song-title"]',
                        '[class*="trackTitle"]',
                        '[class*="songTitle"]'
                    ]);
                    var domArtist = pickDomText([
                        '[data-testid="track-artist"]',
                        '[class*="now-playing"] [class*="artist"]',
                        '[class*="player"] [class*="artist"]',
                        '[class*="track-artist"]',
                        '[class*="song-artist"]',
                        '[class*="trackArtist"]',
                        '[class*="artist-name"]'
                    ]);
                    var domArt = pickDomImage([
                        '[class*="now-playing"] img',
                        '[class*="player"] img',
                        '[class*="cover"] img',
                        '[class*="artwork"] img',
                        'img[class*="cover"]',
                        'img[class*="album"]'
                    ]);
                    if (domTitle && !isGenericSiteTitle(domTitle)) {
                        return {
                            title: domTitle,
                            artist: domArtist || "",
                            album: "",
                            artwork: domArt || "",
                            url: window.location.href || ""
                        };
                    }

                    var barTrack = extractTrackFromPlayerBar();
                    if (barTrack && barTrack.title) {
                        barTrack.url = window.location.href || "";
                        return barTrack;
                    }

                    if (lastMeta && lastMeta.title && !isGenericSiteTitle(lastMeta.title)) {
                        return {
                            title: lastMeta.title,
                            artist: lastMeta.artist || "",
                            album: lastMeta.album || "",
                            artwork: "",
                            url: window.location.href || ""
                        };
                    }

                    var docTitle = document.title ? document.title.replace(/\s*[-|•].*$/, "").trim() : "";
                    if (docTitle && !isGenericSiteTitle(docTitle)) {
                        return {
                            title: docTitle,
                            artist: domArtist || "",
                            album: "",
                            artwork: domArt || "",
                            url: window.location.href || ""
                        };
                    }
                    return { title: "", artist: "", album: "", artwork: "", url: window.location.href || "" };
                }

                function isTextInputActive() {
                    try {
                        var el = document.activeElement;
                        if (!el) return false;
                        var tag = (el.tagName || "").toUpperCase();
                        if (tag === "INPUT") {
                            var type = (el.getAttribute("type") || "text").toLowerCase();
                            return type === "text" || type === "search" || type === "url" || type === "email" || type === "tel" || type === "password" || type === "number";
                        }
                        return tag === "TEXTAREA" || !!el.isContentEditable;
                    } catch (e) {
                        return false;
                    }
                }

                function readMetadata() {
                    // While typing in a search bar without active audio, avoid expensive DOM fallback scans
                    if (isTextInputActive() && !anyMediaPlaying()) {
                        try {
                            if (navigator.mediaSession && navigator.mediaSession.metadata) {
                                var m = navigator.mediaSession.metadata;
                                var mTitle = (m.title || "").trim();
                                if (mTitle && !isGenericSiteTitle(mTitle)) {
                                    safePostMeta({
                                        title: mTitle,
                                        artist: (m.artist || "").trim(),
                                        album: (m.album || "").trim(),
                                        artwork: extractArtwork(m.artwork),
                                        url: window.location.href || ""
                                    });
                                }
                            }
                        } catch (e) {}
                        return;
                    }
                    var active = readActiveTrackObject();
                    if (active && (active.title || active.artist || active.artwork)) {
                        safePostMeta(active);
                    }
                }

                var pendingPlaylistTrack = null;
                var pendingPlaylistTrackAt = 0;

                function rememberPendingPlaylistTrack(btn) {
                    var meta = extractTrackNearElement(btn);
                    if (!meta || !meta.title) meta = readActiveTrackObject();
                    if (meta && meta.title) {
                        pendingPlaylistTrack = meta;
                        pendingPlaylistTrackAt = Date.now();
                    }
                }

                function getPendingPlaylistTrack() {
                    if (pendingPlaylistTrack && pendingPlaylistTrack.title && (Date.now() - pendingPlaylistTrackAt) < 45000) {
                        return pendingPlaylistTrack;
                    }
                    return readActiveTrackObject();
                }

                function extractPlaylistNameFromItem(btn) {
                    if (!btn) return "";
                    var lines = extractCleanTextLines(btn);
                    var raw = "";
                    if (lines.length > 0) {
                        raw = lines[0];
                    } else {
                        raw = (btn.textContent || "").replace(/\s+/g, " ").trim();
                    }
                    // Strip trailing track count badges like "12 songs", "3 tracks", or bare count "12"
                    raw = raw.replace(/\s*[•·\-|]?\s*\d+\s*(songs?|tracks?|items?)?\s*$/i, "").trim();
                    if (!raw || raw.length < 1 || raw.length > 72) return "";
                    var low = raw.toLowerCase();
                    if (/^(cancel|close|done|save|create|create playlist|new playlist|add|add to playlist|select playlist|choose playlist|delete|rename|remove|share|download|play|play next|play last|all playlists|go to album|go to artist|copy link|lyrics)$/.test(low)) {
                        return "";
                    }
                    return raw;
                }

                // Sync web-page Favorite / Heart button & "Add to Playlist" dialog clicks into StreamHub
                document.addEventListener("click", function(ev) {
                    try {
                        if (!ev || !ev.target || !window.AndroidMediaBridge) return;
                        var el = ev.target;
                        if (detectedSidebarEl && detectedSidebarEl.contains(el)) return;
                        var btn = null;
                        while (el && el !== document.body && el !== document.documentElement) {
                            var tag = (el.tagName || "").toUpperCase();
                            var role = (el.getAttribute && (el.getAttribute("role") || "")).toLowerCase();
                            if (tag === "BUTTON" || role === "button" || role === "menuitem" || role === "option" || tag === "LI") {
                                btn = el;
                                break;
                            }
                            el = el.parentElement;
                        }
                        if (!btn) return;
                        if (btn.closest && btn.closest("nav, aside, [data-sh-sidebar='1']")) return;

                        var aria = (btn.getAttribute("aria-label") || "").trim().toLowerCase();
                        var titleAttr = (btn.getAttribute("title") || "").trim().toLowerCase();
                        var testId = (btn.getAttribute("data-testid") || "").trim().toLowerCase();
                        var rawTxt = (btn.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
                        var hasImg = !!(btn.querySelector && btn.querySelector("img"));
                        var attrSig = aria + " | " + titleAttr + " | " + testId;

                        // Capture song context when user taps a "..." menu button or "Add to Playlist" trigger
                        if (
                            /\b(more|options|menu|actions)\b/.test(attrSig) ||
                            /^(add to playlist|save to playlist)$/.test(rawTxt) ||
                            /\b(add to playlist|save to playlist)\b/.test(attrSig)
                        ) {
                            rememberPendingPlaylistTrack(btn);
                            return;
                        }

                        // Detect selecting a playlist inside an "Add to Playlist" dialog/popover/menu
                        if (window.AndroidMediaBridge.onAddToPlaylistAction) {
                            var picker = btn.closest
                                ? btn.closest("[role='dialog'], [role='menu'], [role='listbox'], [class*='modal' i], [class*='dialog' i], [class*='popover' i], [class*='dropdown' i]")
                                : null;
                            if (picker && (!detectedSidebarEl || !picker.contains(detectedSidebarEl))) {
                                var pHeader = picker.querySelector("h1, h2, h3, h4, [class*='title' i], [class*='header' i]");
                                var pHeaderTxt = ((pHeader && pHeader.textContent) || picker.getAttribute("aria-label") || "").toLowerCase();
                                var isPlaylistPicker = /add to playlist|select playlist|choose playlist|save to playlist|playlists/.test(pHeaderTxt);
                                var hasTextInput = !!picker.querySelector("input[type='text'], input:not([type])");
                                var isSubmitBtn = (btn.getAttribute("type") || "").toLowerCase() === "submit";
                                if (isPlaylistPicker && !isSubmitBtn && !(hasTextInput && /\b(create|new|save|submit|add)\b/.test(rawTxt))) {
                                    var playlistName = extractPlaylistNameFromItem(btn);
                                    if (playlistName) {
                                        var pTrack = getPendingPlaylistTrack();
                                        if (pTrack && pTrack.title) {
                                            window.AndroidMediaBridge.onAddToPlaylistAction(
                                                playlistName,
                                                pTrack.title || "",
                                                pTrack.artist || "",
                                                pTrack.album || "",
                                                pTrack.artwork || "",
                                                window.location.href || ""
                                            );
                                            return;
                                        }
                                    }
                                }
                            }
                        }

                        if (!window.AndroidMediaBridge.onFavoriteAction) return;

                        if (/favorite songs|favourite songs|favorites playlist|all playlists|open fav|view fav|show fav/.test(attrSig + " | " + rawTxt)) {
                            return;
                        }

                        var attrMatches =
                            /\b(add to favou?rites?|remove from favou?rites?|unfavou?rite|favou?rite|unlike|unlove|love track|love song|like song|like track)\b/.test(attrSig) ||
                            /\b(favorite|favourite|love|heart|like)[-_]?(btn|button|track|song|toggle)\b/.test(testId);
                        var txtMatches = !hasImg && rawTxt.length <= 26 &&
                            /^(add to favou?rites?|remove from favou?rites?|unfavou?rite|favou?rite|unlike|unlove)$/.test(rawTxt);
                        if (!attrMatches && !txtMatches) return;

                        var pressed = (btn.getAttribute("aria-pressed") || "").toLowerCase();
                        var stateSig = aria + " " + titleAttr + " " + (!hasImg && rawTxt.length <= 26 ? rawTxt : "");
                        var action = "toggle";
                        if (pressed === "true" || /\b(remove from favou?rites?|unfavou?rite|unlike|unlove|favorited|favourited|loved)\b/.test(stateSig)) {
                            action = "remove";
                        } else if (pressed === "false" || /\b(add to favou?rites?)\b/.test(stateSig)) {
                            action = "add";
                        }

                        var meta = extractTrackNearElement(btn);
                        if (!meta || !meta.title) meta = readActiveTrackObject();
                        if (!meta || !meta.title) return;

                        window.AndroidMediaBridge.onFavoriteAction(
                            action,
                            meta.title || "",
                            meta.artist || "",
                            meta.album || "",
                            meta.artwork || "",
                            window.location.href || ""
                        );
                    } catch (e) {}
                }, true);

                function getPrimaryMedia() {
                    var list = Array.prototype.slice.call(document.querySelectorAll("audio, video"));
                    for (var i = 0; i < list.length; i++) {
                        if (!list[i].paused && !list[i].ended) return list[i];
                    }
                    for (var j = 0; j < list.length; j++) {
                        if (list[j].currentSrc || list[j].src) return list[j];
                    }
                    return list.length > 0 ? list[0] : null;
                }

                function anyMediaPlaying() {
                    var list = document.querySelectorAll("audio, video");
                    for (var i = 0; i < list.length; i++) {
                        if (!list[i].paused && !list[i].ended && list[i].readyState >= 1) {
                            return true;
                        }
                    }
                    if (navigator.mediaSession && navigator.mediaSession.playbackState === "playing") {
                        return true;
                    }
                    return false;
                }

                function hookMediaSession() {
                    try {
                        if (!navigator.mediaSession) return;
                        var origSetHandler = navigator.mediaSession.setActionHandler;
                        if (typeof origSetHandler === "function" && !navigator.mediaSession.__shHooked) {
                            navigator.mediaSession.__shHooked = true;
                            navigator.mediaSession.setActionHandler = function(action, handler) {
                                actionHandlers[action] = handler;
                                return origSetHandler.call(navigator.mediaSession, action, handler);
                            };
                        }
                    } catch (e) {}
                }

                function attachMediaElement(el) {
                    if (!el || el.__shAttached) return;
                    el.__shAttached = true;
                    el.addEventListener("play", function() {
                        readMetadata();
                        safePostState(true);
                        scheduleMobileLayoutFix(60);
                    });
                    el.addEventListener("playing", function() {
                        readMetadata();
                        safePostState(true);
                        scheduleMobileLayoutFix(120);
                    });
                    el.addEventListener("pause", function() {
                        setTimeout(function() {
                            safePostState(anyMediaPlaying());
                        }, 120);
                    });
                    el.addEventListener("ended", function() {
                        setTimeout(function() {
                            safePostState(anyMediaPlaying());
                        }, 180);
                    });
                    el.addEventListener("loadedmetadata", function() {
                        readMetadata();
                        safePostPos(el.currentTime, el.duration);
                    });
                    el.addEventListener("timeupdate", function() {
                        if (!el.paused) {
                            safePostPos(el.currentTime, el.duration);
                        }
                    });
                }

                function scanMedia() {
                    var els = document.querySelectorAll("audio, video");
                    for (var i = 0; i < els.length; i++) attachMediaElement(els[i]);
                }

                function clickFirstButton(selectors) {
                    for (var i = 0; i < selectors.length; i++) {
                        var btn = document.querySelector(selectors[i]);
                        if (btn && !btn.disabled) {
                            btn.click();
                            return true;
                        }
                    }
                    return false;
                }

                window.__streamhub = {
                    play: function() {
                        if (typeof actionHandlers["play"] === "function") {
                            try { actionHandlers["play"](); return; } catch (e) {}
                        }
                        var m = getPrimaryMedia();
                        if (m && m.paused) {
                            var p = m.play();
                            if (p && p.catch) p.catch(function() {});
                            return;
                        }
                        clickFirstButton([
                            'button[aria-label*="Play" i]',
                            'button[title*="Play" i]',
                            '[class*="play-btn"]',
                            '[class*="playButton"]',
                            '[data-testid*="play" i]'
                        ]);
                    },
                    pause: function() {
                        if (typeof actionHandlers["pause"] === "function") {
                            try { actionHandlers["pause"](); } catch (e) {}
                        }
                        var list = document.querySelectorAll("audio, video");
                        var pausedAny = false;
                        for (var i = 0; i < list.length; i++) {
                            if (!list[i].paused) {
                                list[i].pause();
                                pausedAny = true;
                            }
                        }
                        if (!pausedAny) {
                            clickFirstButton([
                                'button[aria-label*="Pause" i]',
                                'button[title*="Pause" i]',
                                '[class*="pause-btn"]',
                                '[class*="pauseButton"]'
                            ]);
                        }
                        safePostState(false);
                    },
                    toggle: function() {
                        if (anyMediaPlaying()) {
                            window.__streamhub.pause();
                        } else {
                            window.__streamhub.play();
                        }
                    },
                    next: function() {
                        if (typeof actionHandlers["nexttrack"] === "function") {
                            try { actionHandlers["nexttrack"](); setTimeout(readMetadata, 400); return; } catch (e) {}
                        }
                        clickFirstButton([
                            'button[aria-label*="Next" i]',
                            'button[title*="Next" i]',
                            '[class*="next-btn"]',
                            '[class*="nextButton"]',
                            '[class*="skip-next"]',
                            '[data-testid*="next" i]'
                        ]);
                        setTimeout(readMetadata, 400);
                    },
                    previous: function() {
                        if (typeof actionHandlers["previoustrack"] === "function") {
                            try { actionHandlers["previoustrack"](); setTimeout(readMetadata, 400); return; } catch (e) {}
                        }
                        clickFirstButton([
                            'button[aria-label*="Previous" i]',
                            'button[aria-label*="Prev" i]',
                            'button[title*="Previous" i]',
                            '[class*="prev-btn"]',
                            '[class*="prevButton"]',
                            '[class*="skip-prev"]',
                            '[data-testid*="prev" i]'
                        ]);
                        setTimeout(readMetadata, 400);
                    },
                    seekTo: function(seconds) {
                        if (typeof actionHandlers["seekto"] === "function") {
                            try { actionHandlers["seekto"]({ seekTime: seconds }); return; } catch (e) {}
                        }
                        var m = getPrimaryMedia();
                        if (m && isFinite(seconds)) {
                            try { m.currentTime = seconds; } catch (e) {}
                        }
                    },
                    seekBy: function(deltaSeconds) {
                        if (!isFinite(deltaSeconds)) return;
                        var m = getPrimaryMedia();
                        if (m && isFinite(m.currentTime)) {
                            var dur = isFinite(m.duration) && m.duration > 0 ? m.duration : (m.currentTime + Math.abs(deltaSeconds) + 1);
                            var target = Math.max(0, Math.min(dur, m.currentTime + deltaSeconds));
                            if (typeof actionHandlers["seekto"] === "function") {
                                try { actionHandlers["seekto"]({ seekTime: target }); return; } catch (e) {}
                            }
                            try { m.currentTime = target; } catch (e) {}
                        } else if (deltaSeconds < 0 && typeof actionHandlers["seekbackward"] === "function") {
                            try { actionHandlers["seekbackward"]({ seekOffset: Math.abs(deltaSeconds) }); } catch (e) {}
                        } else if (deltaSeconds > 0 && typeof actionHandlers["seekforward"] === "function") {
                            try { actionHandlers["seekforward"]({ seekOffset: deltaSeconds }); } catch (e) {}
                        }
                    },
                    setVolume: function(targetVol) {
                        var safeGoal = Math.max(0, Math.min(1, Number(targetVol)));
                        if (!isFinite(safeGoal)) return;
                        var list = document.querySelectorAll("audio, video");
                        if (!list || list.length === 0) return;
                        if (window.__shVolTimer) {
                            clearInterval(window.__shVolTimer);
                            window.__shVolTimer = null;
                        }
                        var starts = [];
                        for (var i = 0; i < list.length; i++) {
                            starts.push(isFinite(list[i].volume) ? list[i].volume : 1);
                        }
                        var step = 0;
                        var totalSteps = 8;
                        window.__shVolTimer = setInterval(function() {
                            step++;
                            var t = Math.min(1, step / totalSteps);
                            for (var j = 0; j < list.length; j++) {
                                try {
                                    list[j].volume = Math.max(0, Math.min(1, starts[j] + (safeGoal - starts[j]) * t));
                                } catch (e) {}
                            }
                            if (step >= totalSteps) {
                                clearInterval(window.__shVolTimer);
                                window.__shVolTimer = null;
                            }
                        }, 25);
                    },
                    downloadCurrentSong: function() {
                        readMetadata();
                        var m = getPrimaryMedia();
                        var src = m ? (m.currentSrc || m.src || "") : "";
                        if (!src) {
                            // Try clicking the page's own download button if present
                            var clicked = clickFirstButton([
                                'button[aria-label*="Download" i]',
                                'a[aria-label*="Download" i]',
                                'button[title*="Download" i]',
                                'a[title*="Download" i]',
                                'a[download]'
                            ]);
                            if (!clicked && window.AndroidMediaBridge) {
                                try { window.AndroidMediaBridge.onDownloadUnavailable("no_source"); } catch (e) {}
                            }
                            return;
                        }
                        if (src.indexOf("mediasource:") === 0) {
                            if (window.AndroidMediaBridge) {
                                try { window.AndroidMediaBridge.onDownloadUnavailable("mse_stream"); } catch (e) {}
                            }
                            return;
                        }
                        var fileName = buildSuggestedFileName("", "");
                        if (!handleDownloadHref(src, fileName, true)) {
                            if (window.AndroidMediaBridge) {
                                try { window.AndroidMediaBridge.onDirectDownload(src, fileName, ""); } catch (e) {}
                            }
                        }
                    },
                    handleExternalDownload: function(url, suggestedName) {
                        return handleDownloadHref(url, suggestedName || "", true);
                    },
                    toggleSidebar: function() {
                        toggleMobileSidebar();
                    },
                    closeSidebar: function() {
                        setMobileSidebarOpen(false);
                    },
                    getActiveTrack: function() {
                        return readActiveTrackObject();
                    },
                    syncSitePlaylists: function(force) {
                        var list = scrapeSitePlaylists(!!force);
                        scrapeCurrentPlaylistTracks(!!force);
                        try {
                            return JSON.stringify(list || []);
                        } catch (e) {
                            return "[]";
                        }
                    },
                    syncNow: function() {
                        scanMedia();
                        readMetadata();
                        safePostState(anyMediaPlaying());
                        applyMobileLayoutFix();
                        scrapeSitePlaylists(false);
                        scrapeCurrentPlaylistTracks(false);
                    }
                };

                // ---- Mobile-responsive Music layout & collapsible sidebar drawer ----
                var MOBILE_BREAKPOINT = 768;
                var lastSidebarAvail = null;
                var lastSidebarOpen = null;
                var mobileFixTimer = null;
                var mediaScanTimer = null;
                var metaReadTimer = null;
                var lastLayoutWidth = 0;
                var lastLayoutUrl = "";
                var lastLayoutFixTime = 0;
                var lastIntervalScrapeTime = 0;
                var detectedSidebarEl = null;

                function ensureMobileViewportMeta() {
                    try {
                        var head = document.head || document.getElementsByTagName("head")[0];
                        if (!head) return;
                        var vp = document.querySelector('meta[name="viewport"]');
                        var desired = "width=device-width, initial-scale=1.0, maximum-scale=5.0, viewport-fit=cover";
                        if (!vp) {
                            vp = document.createElement("meta");
                            vp.setAttribute("name", "viewport");
                            vp.setAttribute("content", desired);
                            head.appendChild(vp);
                        } else {
                            var cur = (vp.getAttribute("content") || "").toLowerCase();
                            if (cur.indexOf("width=device-width") < 0) {
                                vp.setAttribute("content", desired);
                            }
                        }
                    } catch (e) {}
                }

                function ensureMobileCss() {
                    try {
                        if (document.getElementById("streamhub-mobile-layout-css")) return;
                        var head = document.head || document.documentElement;
                        if (!head) return;
                        var style = document.createElement("style");
                        style.id = "streamhub-mobile-layout-css";
                        style.textContent = [
                            "html, body {",
                            "  overscroll-behavior-y: none !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled, html.sh-mobile-drawer-enabled body {",
                            "  max-width: 100vw !important;",
                            "  overflow-x: hidden !important;",
                            "  overscroll-behavior-y: none !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-shell='1'] {",
                            "  display: block !important;",
                            "  grid-template-columns: 1fr !important;",
                            "  position: relative !important;",
                            "  width: 100% !important;",
                            "  max-width: 100vw !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-main='1'] {",
                            "  margin-left: 0 !important;",
                            "  width: 100% !important;",
                            "  max-width: 100vw !important;",
                            "  min-width: 0 !important;",
                            "  box-sizing: border-box !important;",
                            "  overflow-x: hidden;",
                            "  overflow-x: clip !important;",
                            "  overscroll-behavior-y: contain !important;",
                            "  flex: 1 1 100% !important;",
                            "  grid-column: 1 / -1 !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-main='1'] * {",
                            "  box-sizing: border-box !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-main='1'] input[type='search'],",
                            "html.sh-mobile-drawer-enabled [data-sh-main='1'] input[type='text'],",
                            "html.sh-mobile-drawer-enabled [data-sh-main='1'] input:not([type]) {",
                            "  min-width: 0 !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-wrap='1'] {",
                            "  flex-wrap: wrap !important;",
                            "  row-gap: 8px !important;",
                            "  column-gap: 8px !important;",
                            "  max-width: 100% !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-scroll-x='1'] {",
                            "  overflow-x: auto !important;",
                            "  max-width: 100% !important;",
                            "  -webkit-overflow-scrolling: touch !important;",
                            "  scrollbar-width: none !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-scroll-x='1']::-webkit-scrollbar {",
                            "  display: none !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled body[data-sh-no-pl='1'] {",
                            "  padding-left: 0 !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-no-pl='1'] {",
                            "  padding-left: 16px !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-no-ml='1'] {",
                            "  margin-left: 0 !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-no-left='1'] {",
                            "  left: 0 !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-full-w='1'] {",
                            "  width: 100% !important;",
                            "  max-width: 100% !important;",
                            "  min-width: 0 !important;",
                            "  flex: 1 1 100% !important;",
                            "  box-sizing: border-box !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-collapse-grid='1'] {",
                            "  display: block !important;",
                            "  grid-template-columns: minmax(0, 1fr) !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-collapse-slot='1'] {",
                            "  width: 0 !important;",
                            "  min-width: 0 !important;",
                            "  max-width: 0 !important;",
                            "  flex: 0 0 0px !important;",
                            "  padding: 0 !important;",
                            "  margin: 0 !important;",
                            "  border: 0 !important;",
                            "  overflow: visible !important;",
                            "  transform: none !important;",
                            "  contain: none !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-hide-spacer='1'] {",
                            "  display: none !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-sidebar='1'] {",
                            "  position: fixed !important;",
                            "  top: 0 !important;",
                            "  bottom: 0 !important;",
                            "  left: 0 !important;",
                            "  width: min(286px, 82vw) !important;",
                            "  max-width: 82vw !important;",
                            "  min-width: 0 !important;",
                            "  height: 100vh !important;",
                            "  height: 100dvh !important;",
                            "  z-index: 9999 !important;",
                            "  transform: translate3d(-104%, 0, 0) !important;",
                            "  will-change: transform;",
                            "  backface-visibility: hidden;",
                            "  -webkit-backface-visibility: hidden;",
                            "  contain: layout style;",
                            "  overscroll-behavior: contain !important;",
                            "  overflow-y: auto !important;",
                            "  overflow-x: hidden !important;",
                            "  box-shadow: 0 8px 28px rgba(0, 0, 0, 0.5) !important;",
                            "  pointer-events: none !important;",
                            "  visibility: hidden;",
                            "}",
                            "html.sh-mobile-drawer-enabled.sh-drawer-ready [data-sh-sidebar='1'] {",
                            "  transition: transform 0.22s cubic-bezier(0.4, 0, 1, 1), visibility 0s linear 0.22s !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-sidebar='1'][data-sh-bg-fallback='1'] {",
                            "  background-color: #16161d !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled.sh-drawer-open [data-sh-sidebar='1'] {",
                            "  transform: translate3d(0, 0, 0) !important;",
                            "  pointer-events: auto !important;",
                            "  visibility: visible !important;",
                            "  transition: transform 0.28s cubic-bezier(0.2, 0, 0, 1), visibility 0s linear 0s !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled.sh-drawer-dragging [data-sh-sidebar='1'] {",
                            "  transition: none !important;",
                            "  visibility: visible !important;",
                            "}",
                            "#sh-drawer-backdrop {",
                            "  position: fixed !important;",
                            "  inset: 0 !important;",
                            "  background: rgba(0, 0, 0, 0.56) !important;",
                            "  z-index: 9998 !important;",
                            "  opacity: 0 !important;",
                            "  will-change: opacity;",
                            "  pointer-events: none !important;",
                            "  touch-action: none !important;",
                            "  transition: opacity 0.22s ease !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled.sh-drawer-open #sh-drawer-backdrop {",
                            "  opacity: 1 !important;",
                            "  pointer-events: auto !important;",
                            "  transition: opacity 0.28s cubic-bezier(0.2, 0, 0, 1) !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled.sh-drawer-dragging #sh-drawer-backdrop {",
                            "  transition: none !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-player-wrap='1'] {",
                            "  left: 0 !important;",
                            "  right: 0 !important;",
                            "  inset-inline-start: 0 !important;",
                            "  inset-inline-end: 0 !important;",
                            "  width: 100% !important;",
                            "  max-width: 100vw !important;",
                            "  min-width: 0 !important;",
                            "  margin-left: 0 !important;",
                            "  margin-right: 0 !important;",
                            "  margin-inline: 0 !important;",
                            "  padding-left: 12px !important;",
                            "  padding-right: 12px !important;",
                            "  padding-inline-start: 12px !important;",
                            "  padding-inline-end: 12px !important;",
                            "  transform: none !important;",
                            "  translate: none !important;",
                            "  box-sizing: border-box !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-player-bar='1'] {",
                            "  position: fixed !important;",
                            "  left: 0 !important;",
                            "  right: 0 !important;",
                            "  inset-inline-start: 0 !important;",
                            "  inset-inline-end: 0 !important;",
                            "  margin-left: auto !important;",
                            "  margin-right: auto !important;",
                            "  margin-inline: auto !important;",
                            "  width: calc(100vw - 24px) !important;",
                            "  max-width: min(560px, calc(100vw - 24px)) !important;",
                            "  min-width: 0 !important;",
                            "  transform: none !important;",
                            "  translate: none !important;",
                            "  box-sizing: border-box !important;",
                            "  overflow-x: hidden;",
                            "  overflow-x: clip !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-player-card='1'] {",
                            "  width: 100% !important;",
                            "  max-width: min(560px, calc(100vw - 24px)) !important;",
                            "  min-width: 0 !important;",
                            "  margin-left: auto !important;",
                            "  margin-right: auto !important;",
                            "  margin-inline: auto !important;",
                            "  transform: none !important;",
                            "  translate: none !important;",
                            "  box-sizing: border-box !important;",
                            "  overflow-x: hidden;",
                            "  overflow-x: clip !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-player-bar='1'] *,",
                            "html.sh-mobile-drawer-enabled [data-sh-player-card='1'] * {",
                            "  box-sizing: border-box !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-player-bar='1'] button,",
                            "html.sh-mobile-drawer-enabled [data-sh-player-card='1'] button,",
                            "html.sh-mobile-drawer-enabled [data-sh-player-bar='1'] [role='button'],",
                            "html.sh-mobile-drawer-enabled [data-sh-player-card='1'] [role='button'],",
                            "html.sh-mobile-drawer-enabled [data-sh-player-bar='1'] img,",
                            "html.sh-mobile-drawer-enabled [data-sh-player-card='1'] img {",
                            "  flex-shrink: 0 !important;",
                            "}",
                            "html.sh-mobile-drawer-enabled [data-sh-player-flex-text='1'] {",
                            "  min-width: 0 !important;",
                            "  max-width: 100% !important;",
                            "  overflow-x: hidden !important;",
                            "}"
                        ].join("\n");
                        head.appendChild(style);
                    } catch (e) {}
                }

                function ensureBackdrop() {
                    var bd = document.getElementById("sh-drawer-backdrop");
                    if (!bd && document.body) {
                        bd = document.createElement("div");
                        bd.id = "sh-drawer-backdrop";
                        bd.addEventListener("click", function() {
                            setMobileSidebarOpen(false);
                        });
                        document.body.appendChild(bd);
                    }
                    return bd;
                }

                function postSidebarState(available, isOpen) {
                    if (!window.AndroidMediaBridge || !window.AndroidMediaBridge.onSidebarState) return;
                    if (lastSidebarAvail === available && lastSidebarOpen === isOpen) return;
                    lastSidebarAvail = available;
                    lastSidebarOpen = isOpen;
                    try {
                        window.AndroidMediaBridge.onSidebarState(!!available, !!isOpen);
                    } catch (e) {}
                }

                var isDrawerAnimating = false;
                var drawerAnimTimer = null;

                function setMobileSidebarOpen(open) {
                    var html = document.documentElement;
                    if (!html) return;
                    var hasDrawer = html.classList.contains("sh-mobile-drawer-enabled");
                    var nextOpen = !!(open && hasDrawer);
                    isDrawerAnimating = true;
                    if (drawerAnimTimer) clearTimeout(drawerAnimTimer);
                    drawerAnimTimer = setTimeout(function() {
                        isDrawerAnimating = false;
                    }, 340);

                    if (detectedSidebarEl) {
                        detectedSidebarEl.style.removeProperty("transform");
                    }
                    var bd = document.getElementById("sh-drawer-backdrop");
                    if (bd) bd.style.removeProperty("opacity");
                    html.classList.remove("sh-drawer-dragging");

                    postSidebarState(hasDrawer, nextOpen);
                    if (nextOpen) {
                        html.classList.add("sh-drawer-ready");
                        requestAnimationFrame(function() {
                            html.classList.add("sh-drawer-open");
                        });
                    } else {
                        html.classList.remove("sh-drawer-open");
                    }
                }

                function toggleMobileSidebar() {
                    var html = document.documentElement;
                    if (!html || !html.classList.contains("sh-mobile-drawer-enabled")) return;
                    var isOpen = html.classList.contains("sh-drawer-open");
                    setMobileSidebarOpen(!isOpen);
                }

                function hasNavKeywords(el) {
                    var txt = (el.textContent || "").toLowerCase();
                    if (txt.length < 15) return false;
                    var keywords = ["home", "charts", "radio", "library", "playlists", "settings", "storefront", "albums", "artists", "songs", "wrapper", "browse", "new"];
                    var hits = 0;
                    for (var i = 0; i < keywords.length; i++) {
                        if (txt.indexOf(keywords[i]) >= 0) hits++;
                    }
                    return hits >= 2;
                }

                function isLeftRailCandidate(el, vw, vh) {
                    if (!el || el === document.body || el === document.documentElement) return false;
                    if (el.id === "sh-drawer-backdrop") return false;
                    var rect = el.getBoundingClientRect();
                    if (rect.width < 95 || rect.width > vw * 0.62) return false;
                    if (rect.height < vh * 0.55) return false;
                    if (rect.left > 32 || rect.top > 100) return false;
                    var cs = getComputedStyle(el);
                    if (cs.display === "none" || cs.visibility === "hidden") return false;
                    return hasNavKeywords(el);
                }

                function findSidebarElement() {
                    var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                    var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                    if (vw <= 0 || vh <= 0) return null;

                    if (detectedSidebarEl && document.body && document.body.contains(detectedSidebarEl)) {
                        return detectedSidebarEl;
                    }

                    var matched = null;
                    var selectorList = "aside, nav, [class*='sidebar' i], [class*='sidenav' i], [data-testid*='sidebar' i]";
                    var candidates = document.querySelectorAll(selectorList);
                    for (var i = 0; i < candidates.length; i++) {
                        if (isLeftRailCandidate(candidates[i], vw, vh)) {
                            matched = candidates[i];
                            break;
                        }
                    }

                    if (!matched) {
                        var shells = document.querySelectorAll("body > div, #app > div, #root > div, #__next > div");
                        for (var s = 0; s < shells.length; s++) {
                            var kids = shells[s].children;
                            if (kids && kids.length >= 2 && isLeftRailCandidate(kids[0], vw, vh)) {
                                matched = kids[0];
                                break;
                            }
                        }
                    }

                    if (!matched) return null;

                    // Climb up to the outermost rail container (logo + nav + footer settings)
                    while (
                        matched.parentElement &&
                        matched.parentElement !== document.body &&
                        matched.parentElement.children.length === 1 &&
                        matched.parentElement.parentElement &&
                        matched.parentElement.parentElement !== document.body
                    ) {
                        matched = matched.parentElement;
                    }
                    while (
                        matched.parentElement &&
                        matched.parentElement !== document.body &&
                        matched.parentElement.parentElement &&
                        matched.parentElement.parentElement !== document.body
                    ) {
                        var p = matched.parentElement;
                        var pr = p.getBoundingClientRect();
                        if (pr.width <= vw * 0.62 && pr.height >= vh * 0.55 && pr.left <= 32 && p.parentElement.children.length >= 2) {
                            matched = p;
                        } else {
                            break;
                        }
                    }

                    return matched;
                }

                function attachSidebarAutoClose(sidebar) {
                    if (!sidebar || sidebar.__shCloseBound) return;
                    sidebar.__shCloseBound = true;

                    // Swipe left to close smoothly with finger tracking
                    var startX = 0;
                    var startY = 0;
                    var lastX = 0;
                    var lastTime = 0;
                    var isDragging = false;
                    var axisLocked = false;
                    var drawerWidth = 280;

                    sidebar.addEventListener("touchstart", function(ev) {
                        var html = document.documentElement;
                        if (!html || !html.classList.contains("sh-drawer-open")) return;
                        if (!ev.touches || ev.touches.length !== 1) return;
                        startX = ev.touches[0].clientX;
                        startY = ev.touches[0].clientY;
                        lastX = startX;
                        lastTime = Date.now();
                        drawerWidth = Math.max(sidebar.getBoundingClientRect().width || 280, 180);
                        isDragging = false;
                        axisLocked = false;
                    }, { passive: true });

                    sidebar.addEventListener("touchmove", function(ev) {
                        var html = document.documentElement;
                        if (!html || !html.classList.contains("sh-drawer-open")) return;
                        if (!ev.touches || ev.touches.length !== 1) return;
                        var curX = ev.touches[0].clientX;
                        var curY = ev.touches[0].clientY;
                        var dx = curX - startX;
                        var dy = curY - startY;
                        if (!axisLocked) {
                            if (Math.abs(dx) < 8 && Math.abs(dy) < 8) return;
                            axisLocked = true;
                            if (Math.abs(dx) > Math.abs(dy) && dx < 0) {
                                isDragging = true;
                                html.classList.add("sh-drawer-dragging");
                            }
                        }
                        if (!isDragging) return;
                        var clampedDx = Math.min(0, Math.max(-drawerWidth, dx));
                        sidebar.style.setProperty("transform", "translate3d(" + clampedDx + "px, 0, 0)", "important");
                        var progress = 1 + (clampedDx / drawerWidth);
                        var bd = document.getElementById("sh-drawer-backdrop");
                        if (bd) bd.style.setProperty("opacity", String(Math.max(0, Math.min(1, progress))), "important");
                        lastX = curX;
                        lastTime = Date.now();
                    }, { passive: true });

                    function finishDrag() {
                        if (!isDragging) return;
                        var html = document.documentElement;
                        var totalDx = lastX - startX;
                        var dt = Math.max(1, Date.now() - lastTime);
                        var fastSwipeLeft = totalDx < -24 && dt < 120;
                        isDragging = false;
                        axisLocked = false;
                        sidebar.style.removeProperty("transform");
                        var bd = document.getElementById("sh-drawer-backdrop");
                        if (bd) bd.style.removeProperty("opacity");
                        if (html) html.classList.remove("sh-drawer-dragging");
                        if (totalDx < -drawerWidth * 0.28 || fastSwipeLeft) {
                            setMobileSidebarOpen(false);
                        } else {
                            setMobileSidebarOpen(true);
                        }
                    }

                    sidebar.addEventListener("touchend", finishDrag, { passive: true });
                    sidebar.addEventListener("touchcancel", finishDrag, { passive: true });

                    sidebar.addEventListener("click", function(ev) {
                        var html = document.documentElement;
                        if (!html || !html.classList.contains("sh-drawer-open")) return;
                        var el = ev.target;
                        while (el && el !== sidebar) {
                            var tag = (el.tagName || "").toUpperCase();
                            if (tag === "SELECT" || tag === "INPUT" || tag === "TEXTAREA" || tag === "OPTION" || tag === "LABEL") {
                                return;
                            }
                            if (tag === "A" || tag === "BUTTON" || el.getAttribute("role") === "link" || el.getAttribute("role") === "menuitem") {
                                // Keep drawer open when toggling inline dropdowns/accordions/settings pickers inside sidebar
                                var hasPopup = el.getAttribute("aria-haspopup") || el.getAttribute("aria-expanded");
                                if (hasPopup !== null) return;
                                setTimeout(function() {
                                    setMobileSidebarOpen(false);
                                }, 90);
                                return;
                            }
                            el = el.parentElement;
                        }
                    }, false);
                }

                function fixMainOverflows(mainEl) {
                    if (!mainEl) return;
                    var rows = mainEl.querySelectorAll("div, header, section, form");
                    var maxChecked = Math.min(rows.length, 160);
                    for (var i = 0; i < maxChecked; i++) {
                        var row = rows[i];
                        if (row.getAttribute("data-sh-wrap") || row.getAttribute("data-sh-scroll-x")) continue;
                        var cs = getComputedStyle(row);
                        if (cs.display !== "flex" && cs.display !== "inline-flex") continue;
                        if (cs.flexDirection && cs.flexDirection.indexOf("column") === 0) continue;
                        if (row.clientWidth < 120 || row.scrollWidth <= row.clientWidth + 1) continue;
                        var hasHeading = !!row.querySelector("h1, h2, h3, h4");
                        var childCount = row.children ? row.children.length : 0;
                        if (hasHeading && childCount >= 2) {
                            row.setAttribute("data-sh-wrap", "1");
                        } else if (childCount >= 2 && row.scrollHeight <= 84) {
                            row.setAttribute("data-sh-scroll-x", "1");
                        }
                    }
                }

                function collapseLeftGap(sidebar, vw, vh) {
                    if (!sidebar) return;

                    // 1. Collapse any ancestor wrapper(s) strictly wrapping the sidebar so no empty flex/grid slot remains
                    var slot = sidebar.parentElement;
                    while (slot && slot !== document.body && slot !== document.documentElement) {
                        var sr = slot.getBoundingClientRect();
                        if (sr.width >= 60 && sr.width <= vw * 0.62 && sr.left <= 32 && sr.height >= vh * 0.4) {
                            var hasOtherContent = false;
                            for (var sc = 0; sc < slot.children.length; sc++) {
                                var child = slot.children[sc];
                                if (child === sidebar || child.contains(sidebar)) continue;
                                var cTag = (child.tagName || "").toUpperCase();
                                if (cTag === "SCRIPT" || cTag === "STYLE") continue;
                                var cr = child.getBoundingClientRect();
                                if (cr.width > 120 && cr.left > 40) {
                                    hasOtherContent = true;
                                    break;
                                }
                            }
                            if (!hasOtherContent) {
                                slot.setAttribute("data-sh-collapse-slot", "1");
                                slot = slot.parentElement;
                                continue;
                            }
                        }
                        break;
                    }

                    // 2. Check the sidebar's ancestor chain for a CSS grid/flex shell reserving a left column
                    var anc = sidebar.parentElement;
                    var depth = 0;
                    while (anc && anc !== document.documentElement && depth < 6) {
                        var acs = getComputedStyle(anc);
                        if ((acs.display === "grid" || acs.display === "inline-grid") && acs.gridTemplateColumns) {
                            var tracks = acs.gridTemplateColumns.trim().split(/\s+/);
                            if (tracks.length >= 2) {
                                var firstTrackPx = parseFloat(tracks[0]) || 0;
                                if (firstTrackPx >= 60) {
                                    anc.setAttribute("data-sh-collapse-grid", "1");
                                }
                            }
                        }
                        var aPadLeft = parseFloat(acs.paddingLeft) || 0;
                        if (aPadLeft >= 60) anc.setAttribute("data-sh-no-pl", "1");
                        var aMarLeft = parseFloat(acs.marginLeft) || 0;
                        if (aMarLeft >= 60) anc.setAttribute("data-sh-no-ml", "1");

                        // Collapse any pure empty left spacer siblings inside flex/grid ancestors
                        if (anc.children && anc.children.length >= 2) {
                            for (var k = 0; k < anc.children.length; k++) {
                                var sib = anc.children[k];
                                if (sib === sidebar || sib.id === "sh-drawer-backdrop") continue;
                                var sTag = (sib.tagName || "").toUpperCase();
                                if (sTag === "SCRIPT" || sTag === "STYLE") continue;
                                var sibRect = sib.getBoundingClientRect();
                                if (sib.contains(sidebar)) {
                                    if (sibRect.width >= 60 && sibRect.width <= vw * 0.62 && sibRect.left <= 32) {
                                        sib.setAttribute("data-sh-collapse-slot", "1");
                                    }
                                    continue;
                                }
                                if (
                                    sibRect.left <= 32 &&
                                    sibRect.width >= 60 &&
                                    sibRect.width <= vw * 0.62 &&
                                    sibRect.height >= vh * 0.4 &&
                                    ((sib.textContent || "").trim().length === 0) &&
                                    !sib.querySelector("img, svg, canvas, video, audio, input, button, a")
                                ) {
                                    sib.setAttribute("data-sh-hide-spacer", "1");
                                }
                            }
                        }
                        anc = anc.parentElement;
                        depth++;
                    }

                    // 3. Measure primary visible content; if it is still pushed right (>= 48px), strip the offending offset
                    var primaryCandidates = document.querySelectorAll("main, [role='main'], h1, h2, section, article");
                    for (var p = 0; p < primaryCandidates.length; p++) {
                        var el = primaryCandidates[p];
                        if (sidebar.contains(el) || el.contains(sidebar) || el.id === "sh-drawer-backdrop") continue;
                        var pr = el.getBoundingClientRect();
                        if (pr.width < 100 || pr.height < 24 || pr.bottom < 0 || pr.top > vh * 0.75) continue;
                        if (pr.left < 48) break; // Content already fills left edge

                        var node = el;
                        var nDepth = 0;
                        while (node && node !== document.documentElement && nDepth < 8) {
                            if (node !== sidebar && !node.contains(sidebar)) {
                                var ncs = getComputedStyle(node);
                                var nPadLeft = parseFloat(ncs.paddingLeft) || 0;
                                if (nPadLeft >= 60) node.setAttribute("data-sh-no-pl", "1");
                                var nMarLeft = parseFloat(ncs.marginLeft) || 0;
                                if (nMarLeft >= 60) node.setAttribute("data-sh-no-ml", "1");
                                if (ncs.position !== "static") {
                                    var nLeft = parseFloat(ncs.left) || 0;
                                    if (nLeft >= 60) node.setAttribute("data-sh-no-left", "1");
                                }
                                var nr = node.getBoundingClientRect();
                                if (nr.left >= 48 && nr.width < vw - 36) {
                                    node.setAttribute("data-sh-full-w", "1");
                                }
                            } else {
                                var pcs = getComputedStyle(node);
                                if ((pcs.display === "grid" || pcs.display === "inline-grid") && pcs.gridTemplateColumns) {
                                    var pTracks = pcs.gridTemplateColumns.trim().split(/\s+/);
                                    if (pTracks.length >= 2 && (parseFloat(pTracks[0]) || 0) >= 60) {
                                        node.setAttribute("data-sh-collapse-grid", "1");
                                    }
                                }
                                var pPadLeft = parseFloat(pcs.paddingLeft) || 0;
                                if (pPadLeft >= 60) node.setAttribute("data-sh-no-pl", "1");
                                var pMarLeft = parseFloat(pcs.marginLeft) || 0;
                                if (pMarLeft >= 60) node.setAttribute("data-sh-no-ml", "1");
                            }
                            node = node.parentElement;
                            nDepth++;
                        }
                        break;
                    }
                }

                function hasVisibleChrome(cs) {
                    if (!cs) return false;
                    var bg = (cs.backgroundColor || "").replace(/\s+/g, "").toLowerCase();
                    if (bg && bg !== "transparent" && bg !== "rgba(0,0,0,0)") return true;
                    var bf = cs.backdropFilter || cs.webkitBackdropFilter || "";
                    if (bf && bf !== "none") return true;
                    var bs = cs.boxShadow || "";
                    if (bs && bs !== "none") return true;
                    var bt = parseFloat(cs.borderTopWidth) || 0;
                    var bc = (cs.borderTopColor || "").replace(/\s+/g, "").toLowerCase();
                    if (bt > 0 && bc && bc !== "transparent" && bc !== "rgba(0,0,0,0)") return true;
                    return false;
                }

                function isLikelyPlayerBar(el, rect, vw) {
                    var meta = ((el.className && typeof el.className === "string" ? el.className : "") + " " +
                        (el.id || "") + " " + (el.getAttribute("data-testid") || "")).toLowerCase();
                    if (/player|now[-_]?play|playback|audio[-_]?bar|mini[-_]?play/.test(meta)) {
                        return true;
                    }
                    var btns = el.querySelectorAll("button, [role='button']");
                    for (var i = 0; i < btns.length; i++) {
                        var b = btns[i];
                        var lbl = ((b.getAttribute("aria-label") || "") + " " + (b.getAttribute("title") || "") + " " + (b.textContent || "")).toLowerCase();
                        if (/play|pause|next|prev|skip|forward|back|mute|volume|queue|lyric|repeat|shuffle/.test(lbl)) {
                            return true;
                        }
                    }
                    if (rect.width >= vw * 0.46 && btns.length >= 2 && el.querySelector("img")) {
                        return true;
                    }
                    return false;
                }

                function ensurePlayerBarInnerShrink(root) {
                    if (!root) return;
                    var rows = [root];
                    var nested = root.querySelectorAll("div");
                    for (var i = 0; i < nested.length && i < 24; i++) {
                        rows.push(nested[i]);
                    }
                    for (var r = 0; r < rows.length; r++) {
                        var row = rows[r];
                        var rcs = getComputedStyle(row);
                        if (rcs.display !== "flex" && rcs.display !== "inline-flex") continue;
                        if (rcs.flexDirection && rcs.flexDirection.indexOf("column") === 0) continue;
                        for (var c = 0; c < row.children.length; c++) {
                            var ch = row.children[c];
                            var tag = (ch.tagName || "").toUpperCase();
                            if (tag === "BUTTON" || tag === "IMG" || tag === "SVG" || ch.getAttribute("role") === "button") continue;
                            if (ch.querySelector && ch.querySelector("button, [role='button']")) continue;
                            if ((ch.textContent || "").trim().length > 0) {
                                ch.setAttribute("data-sh-player-flex-text", "1");
                            }
                        }
                    }
                }

                function isValidPlayerRect(el, vw, vh) {
                    if (!el || el === document.body || el === document.documentElement) return false;
                    if (el.id === "sh-drawer-backdrop") return false;
                    if (el.hidden || el.hasAttribute("hidden")) return false;
                    if (el.closest && el.closest("#lyrics-overlay, .lyrics-controls, [role='dialog'], [aria-modal='true']")) return false;
                    if (el.getAttribute("role") === "dialog" || el.getAttribute("aria-modal") === "true") return false;
                    var cs = getComputedStyle(el);
                    if (cs.display === "none" || cs.visibility === "hidden" || parseFloat(cs.opacity || "1") <= 0.05) return false;
                    if (cs.position !== "fixed" && cs.position !== "sticky") return false;
                    var rect = el.getBoundingClientRect();
                    if (rect.height < 40 || rect.height > 135) return false;
                    if (rect.bottom < vh - 120 || rect.bottom > vh + 28) return false;
                    if (rect.top < vh * 0.58) return false;
                    if (rect.width < vw * 0.40) return false;
                    return true;
                }

                function centerFloatingPlayerBar(sidebar, vw, vh) {
                    try {
                        // Clean up stale player-bar attributes (e.g. if bar expanded to full-screen or closed)
                        var prevNodes = document.querySelectorAll("[data-sh-player-bar='1'], [data-sh-player-wrap='1'], [data-sh-player-card='1']");
                        for (var p = 0; p < prevNodes.length; p++) {
                            var pn = prevNodes[p];
                            if (pn.getAttribute("data-sh-player-card") === "1") {
                                var pcr = pn.getBoundingClientRect();
                                var pcs = getComputedStyle(pn);
                                if (pcs.display === "none" || pcs.visibility === "hidden" || pcr.height < 36 || pcr.height > 140 || pcr.top < vh * 0.52) {
                                    pn.removeAttribute("data-sh-player-card");
                                }
                                continue;
                            }
                            if (!isValidPlayerRect(pn, vw, vh)) {
                                pn.removeAttribute("data-sh-player-bar");
                                pn.removeAttribute("data-sh-player-wrap");
                            }
                        }

                        var candidateSet = [];
                        var seen = new Set();
                        function addCandidate(el) {
                            if (!el || seen.has(el) || candidateSet.length >= 160) return;
                            seen.add(el);
                            candidateSet.push(el);
                        }

                        var matchedSel = document.querySelectorAll(
                            "[class*='player' i], [class*='nowplay' i], [class*='now-play' i], [class*='playback' i], " +
                            "[class*='audio-bar' i], [class*='audiobar' i], [class*='miniplayer' i], [class*='mini-player' i], " +
                            "[id*='player' i], [data-testid*='player' i], footer, [role='region']"
                        );
                        for (var s = 0; s < matchedSel.length; s++) addCandidate(matchedSel[s]);

                        var roots = [document.body, document.getElementById("app"), document.getElementById("root"), document.getElementById("__next")];
                        for (var ri = 0; ri < roots.length; ri++) {
                            var rt = roots[ri];
                            if (!rt || !rt.children) continue;
                            for (var rc = 0; rc < rt.children.length; rc++) {
                                var kid = rt.children[rc];
                                addCandidate(kid);
                                if (kid && kid.children) {
                                    for (var gc = 0; gc < kid.children.length && gc < 12; gc++) {
                                        addCandidate(kid.children[gc]);
                                    }
                                }
                            }
                        }

                        var barCandidates = [];
                        for (var ci = 0; ci < candidateSet.length; ci++) {
                            var el = candidateSet[ci];
                            if (sidebar && (el === sidebar || sidebar.contains(el) || el.contains(sidebar))) continue;
                            if (!isValidPlayerRect(el, vw, vh)) continue;
                            var rect = el.getBoundingClientRect();
                            if (isLikelyPlayerBar(el, rect, vw)) {
                                barCandidates.push(el);
                            }
                        }

                        // Promote to outermost matching fixed/sticky bar container
                        for (var bi = 0; bi < barCandidates.length; bi++) {
                            var bar = barCandidates[bi];
                            var hasOuterMatch = false;
                            var cur = bar.parentElement;
                            while (cur && cur !== document.body && cur !== document.documentElement) {
                                if (barCandidates.indexOf(cur) >= 0) {
                                    hasOuterMatch = true;
                                    break;
                                }
                                cur = cur.parentElement;
                            }
                            if (hasOuterMatch) continue;

                            var bcs = getComputedStyle(bar);
                            var cardChild = null;
                            if (!hasVisibleChrome(bcs) && bar.children) {
                                for (var k = 0; k < bar.children.length; k++) {
                                    var ch = bar.children[k];
                                    var chCs = getComputedStyle(ch);
                                    if (chCs.display === "none" || chCs.visibility === "hidden") continue;
                                    var chRect = ch.getBoundingClientRect();
                                    if (chRect.height >= 40 && chRect.height <= 135 && chRect.width >= vw * 0.40 && hasVisibleChrome(chCs)) {
                                        cardChild = ch;
                                        break;
                                    }
                                }
                            }

                            if (cardChild) {
                                bar.removeAttribute("data-sh-player-bar");
                                bar.setAttribute("data-sh-player-wrap", "1");
                                cardChild.setAttribute("data-sh-player-card", "1");
                                ensurePlayerBarInnerShrink(cardChild);
                            } else {
                                bar.removeAttribute("data-sh-player-wrap");
                                bar.setAttribute("data-sh-player-bar", "1");
                                ensurePlayerBarInnerShrink(bar);
                            }

                            // Neutralize any compact fixed/sticky/padded parent wrapper shifting the player bar sideways
                            var anc = bar.parentElement;
                            var depth = 0;
                            while (anc && anc !== document.body && anc !== document.documentElement && depth < 3) {
                                if (sidebar && (anc === sidebar || anc.contains(sidebar))) break;
                                if (anc.getAttribute("data-sh-main") === "1" || anc.getAttribute("data-sh-shell") === "1") break;
                                var aRect = anc.getBoundingClientRect();
                                if (aRect.height > 135) break;
                                var acs = getComputedStyle(anc);
                                var aPadL = parseFloat(acs.paddingLeft) || 0;
                                var aMarL = parseFloat(acs.marginLeft) || 0;
                                var aLeft = acs.position !== "static" ? (parseFloat(acs.left) || 0) : 0;
                                if (aPadL >= 48 || aMarL >= 48 || aLeft >= 48 || acs.position === "fixed" || acs.position === "sticky") {
                                    anc.setAttribute("data-sh-player-wrap", "1");
                                }
                                anc = anc.parentElement;
                                depth++;
                            }
                        }
                    } catch (e) {}
                }

                function hasNativeMobileNav() {
                    try {
                        if (window.FANTASTIC_HOST) return true;
                        if (document.getElementById("nav-toggle") && document.getElementById("nav-content")) return true;
                        if (document.querySelector("nav.navigation .menuicon, nav.navigation button[aria-controls='nav-content']")) return true;
                        if (document.getElementById("lyrics-overlay") && document.getElementById("downloads")) return true;
                        var navs = document.querySelectorAll("nav, header");
                        for (var i = 0; i < navs.length; i++) {
                            var toggles = navs[i].querySelectorAll("button[aria-controls][aria-expanded]");
                            for (var t = 0; t < toggles.length; t++) {
                                var btn = toggles[t];
                                var sig = ((btn.getAttribute("aria-controls") || "") + " " +
                                    (btn.getAttribute("aria-label") || "") + " " +
                                    (btn.id || "") + " " +
                                    (typeof btn.className === "string" ? btn.className : "")).toLowerCase();
                                if (/\b(nav|menu|drawer|sidebar)\b|nav-content|menuicon/.test(sig)) {
                                    return true;
                                }
                            }
                        }
                    } catch (e) {}
                    return false;
                }

                function isOverlayOrFloatingSibling(el) {
                    if (!el) return true;
                    if (el.hidden || el.hasAttribute("hidden")) return true;
                    var id = (el.id || "").toLowerCase();
                    if (id === "player" || id === "lyrics-overlay" || id === "downloads" || id === "picker" || id === "quality-panel") return true;
                    var role = (el.getAttribute && (el.getAttribute("role") || "")).toLowerCase();
                    if (role === "dialog" || role === "menu" || role === "listbox" || role === "tooltip" || role === "status") return true;
                    if (el.getAttribute && el.getAttribute("aria-modal") === "true") return true;
                    var cls = (typeof el.className === "string" ? el.className : "").toLowerCase();
                    if (/\b(picker|picker-scrim|toast|menu|menu-scrim|dl-dock|lyrics-overlay|modal|dialog|overlay|drawer|player)\b/.test(cls)) return true;
                    var cs = getComputedStyle(el);
                    if (cs.position === "fixed" || cs.position === "absolute" || cs.display === "none") return true;
                    return false;
                }

                function clearMobileLayoutFix() {
                    var html = document.documentElement;
                    if (!html) return;
                    html.classList.remove("sh-mobile-drawer-enabled");
                    html.classList.remove("sh-drawer-open");
                    html.classList.remove("sh-drawer-ready");
                    html.classList.remove("sh-drawer-dragging");
                    var tagged = document.querySelectorAll(
                        "[data-sh-player-bar], [data-sh-player-wrap], [data-sh-player-card], [data-sh-player-flex-text], " +
                        "[data-sh-shell], [data-sh-main], [data-sh-sidebar], [data-sh-no-pl], [data-sh-no-ml], " +
                        "[data-sh-no-left], [data-sh-full-w], [data-sh-collapse-grid], [data-sh-collapse-slot], " +
                        "[data-sh-hide-spacer], [data-sh-bg-fallback], [data-sh-wrap], [data-sh-scroll-x]"
                    );
                    var attrs = [
                        "data-sh-player-bar", "data-sh-player-wrap", "data-sh-player-card", "data-sh-player-flex-text",
                        "data-sh-shell", "data-sh-main", "data-sh-sidebar", "data-sh-no-pl", "data-sh-no-ml",
                        "data-sh-no-left", "data-sh-full-w", "data-sh-collapse-grid", "data-sh-collapse-slot",
                        "data-sh-hide-spacer", "data-sh-bg-fallback", "data-sh-wrap", "data-sh-scroll-x"
                    ];
                    for (var i = 0; i < tagged.length; i++) {
                        if (tagged[i].getAttribute("data-sh-sidebar") === "1" && tagged[i].getAttribute("data-sh-bg-injected") === "1") {
                            tagged[i].style.removeProperty("background-color");
                            tagged[i].removeAttribute("data-sh-bg-injected");
                        }
                        for (var a = 0; a < attrs.length; a++) {
                            tagged[i].removeAttribute(attrs[a]);
                        }
                    }
                    var bd = document.getElementById("sh-drawer-backdrop");
                    if (bd && bd.parentElement) bd.parentElement.removeChild(bd);
                    detectedSidebarEl = null;
                    postSidebarState(false, false);
                }

                function applyMobileLayoutFix() {
                    try {
                        if (isDrawerAnimating) return;
                        ensureMobileViewportMeta();
                        ensureMobileCss();
                        var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                        var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                        if (vw <= 0 || vh <= 0) return;

                        if (vw >= MOBILE_BREAKPOINT || hasNativeMobileNav()) {
                            lastLayoutWidth = vw;
                            lastLayoutUrl = window.location.href || "";
                            clearMobileLayoutFix();
                            return;
                        }

                        var html = document.documentElement;
                        var wasEnabled = html.classList.contains("sh-mobile-drawer-enabled");
                        var currentUrl = window.location.href || "";
                        var widthChanged = Math.abs(vw - lastLayoutWidth) >= 2;
                        var urlChanged = currentUrl !== lastLayoutUrl;

                        // Never stall keystrokes or search suggestion updates with heavy layout passes
                        if (wasEnabled && !widthChanged && !urlChanged && isTextInputActive()) {
                            return;
                        }

                        if (urlChanged) {
                            detectedSidebarEl = null;
                        }

                        ensureMobileCss();
                        var sidebar = findSidebarElement();
                        if (!sidebar) {
                            clearMobileLayoutFix();
                            return;
                        }

                        detectedSidebarEl = sidebar;
                        var sbStyle = getComputedStyle(sidebar);
                        var bg = (sbStyle.backgroundColor || "").replace(/\s+/g, "");
                        if (!bg || bg === "transparent" || bg === "rgba(0,0,0,0)") {
                            var bodyBg = document.body ? (getComputedStyle(document.body).backgroundColor || "").replace(/\s+/g, "") : "";
                            if (bodyBg && bodyBg !== "transparent" && bodyBg !== "rgba(0,0,0,0)") {
                                sidebar.style.setProperty("background-color", getComputedStyle(document.body).backgroundColor, "important");
                                sidebar.setAttribute("data-sh-bg-injected", "1");
                            } else {
                                sidebar.setAttribute("data-sh-bg-fallback", "1");
                            }
                        }
                        sidebar.setAttribute("data-sh-sidebar", "1");
                        attachSidebarAutoClose(sidebar);

                        var shell = sidebar.parentElement;
                        if (shell && shell !== document.documentElement) {
                            var isBodyShell = shell === document.body;
                            if (!isBodyShell) {
                                shell.setAttribute("data-sh-shell", "1");
                            }
                            var kids = shell.children;
                            for (var i = 0; i < kids.length; i++) {
                                var kid = kids[i];
                                if (kid === sidebar || kid.id === "sh-drawer-backdrop") continue;
                                var tag = (kid.tagName || "").toUpperCase();
                                if (tag === "SCRIPT" || tag === "STYLE") continue;
                                if (isBodyShell && isOverlayOrFloatingSibling(kid)) continue;
                                kid.setAttribute("data-sh-main", "1");
                            }
                        }

                        ensureBackdrop();
                        html.classList.add("sh-mobile-drawer-enabled");

                        var needsFullLayoutPass = !wasEnabled || widthChanged || urlChanged;
                        if (needsFullLayoutPass) {
                            // Force reflow only when newly detaching the sidebar to prevent layout thrash
                            if (!wasEnabled && document.body) {
                                void document.body.offsetHeight;
                            }
                            collapseLeftGap(sidebar, vw, vh);

                            // Fix horizontal overflows inside main now that full width is restored
                            var mainNodes = document.querySelectorAll("[data-sh-main='1'], main, [role='main']");
                            for (var m = 0; m < mainNodes.length; m++) {
                                if (!sidebar.contains(mainNodes[m])) {
                                    fixMainOverflows(mainNodes[m]);
                                }
                            }
                        }

                        // Enable transitions only after initial collapsed state is painted (prevents flash-slide on load)
                        if (!wasEnabled) {
                            requestAnimationFrame(function() {
                                requestAnimationFrame(function() {
                                    html.classList.add("sh-drawer-ready");
                                });
                            });
                        }

                        // Center floating bottom mini-player bar when structural layout changes or bar isn't tagged yet
                        var hasPlayerBar = !!document.querySelector("[data-sh-player-bar='1'], [data-sh-player-card='1']");
                        if (needsFullLayoutPass || !hasPlayerBar || anyMediaPlaying()) {
                            centerFloatingPlayerBar(sidebar, vw, vh);
                        }

                        lastLayoutWidth = vw;
                        lastLayoutUrl = currentUrl;
                        lastLayoutFixTime = Date.now();

                        var isOpen = html.classList.contains("sh-drawer-open");
                        if (!wasEnabled) isOpen = false;
                        postSidebarState(true, isOpen);
                    } catch (e) {}
                }

                // ---- Site playlist & tracklist scraper ----
                var lastSitePlaylistsSig = "";
                var lastSitePlaylistTracksSig = "";
                var lastScrapedPlaylistsByUrl = {};
                var lastPlaylistScrapeTime = 0;

                var IGNORED_PLAYLIST_LABELS = {
                    "playlists": true,
                    "all playlists": true,
                    "new playlist": true,
                    "create playlist": true,
                    "create": true,
                    "add playlist": true,
                    "add": true,
                    "+": true,
                    "home": true,
                    "new": true,
                    "top charts": true,
                    "charts": true,
                    "radio": true,
                    "settings": true,
                    "recently added": true,
                    "artists": true,
                    "albums": true,
                    "songs": true,
                    "music videos": true,
                    "search": true,
                    "listen now": true,
                    "browse": true,
                    "library": true,
                    "account": true,
                    "sign in": true,
                    "log in": true,
                    "more": true,
                    "edit": true,
                    "delete": true
                };

                function resolveHttpsUrl(rawHref) {
                    if (!rawHref) return "";
                    try {
                        var u = new URL(rawHref, window.location.origin);
                        if (u.protocol === "https:") return u.href;
                    } catch (e) {}
                    return "";
                }

                function isFavoritePlaylistName(name) {
                    var l = String(name || "").trim().toLowerCase();
                    return l === "favorite songs" || l === "favourite songs" || l === "favorites" || l === "favourites";
                }

                function extractPlaylistLabel(el) {
                    if (!el) return "";
                    var parts = [];
                    var walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, null, false);
                    var n;
                    while ((n = walker.nextNode())) {
                        var p = n.parentElement;
                        if (p && el.tagName !== "BUTTON") {
                            var btnAncestor = p.closest ? p.closest("button") : null;
                            if (btnAncestor && btnAncestor !== el && el.contains(btnAncestor)) continue;
                        }
                        var t = String(n.nodeValue || "").replace(/\s+/g, " ").trim();
                        if (t) parts.push(t);
                    }
                    var label = parts.join(" ").replace(/\s+/g, " ").trim();
                    if (!label) {
                        label = String(el.getAttribute("aria-label") || el.getAttribute("title") || "").trim();
                    }
                    return label.slice(0, 80);
                }

                function extractPlaylistArtwork(el) {
                    if (!el) return "";
                    var img = el.querySelector ? el.querySelector("img") : null;
                    if (!img) return "";
                    var src = img.currentSrc || img.src || img.getAttribute("src") || "";
                    if (src.indexOf("https://") === 0 || src.indexOf("data:image/") === 0) {
                        if (img.naturalWidth > 0 && img.naturalWidth < 12) return "";
                        return src;
                    }
                    return "";
                }

                function isPlaylistHeadingText(text) {
                    var l = String(text || "").replace(/\s+/g, " ").trim().toLowerCase();
                    return l === "playlists" || l === "my playlists" || l === "your playlists";
                }

                function scrapeSitePlaylists(force) {
                    try {
                        var sidebar = (detectedSidebarEl && document.body && document.body.contains(detectedSidebarEl))
                            ? detectedSidebarEl
                            : findSidebarElement();
                        if (!sidebar) return [];

                        var collected = [];
                        var byName = {};

                        function addCandidate(name, url, artworkUrl) {
                            var cleanName = String(name || "").replace(/\s+/g, " ").trim();
                            if (!cleanName || cleanName.length < 1 || cleanName.length > 80) return;
                            var key = cleanName.toLowerCase();
                            if (IGNORED_PLAYLIST_LABELS[key]) return;
                            if (isTimestampText(cleanName)) return;
                            if (/^\d+$/.test(cleanName)) return;

                            var safeUrl = resolveHttpsUrl(url);
                            var safeArt = (artworkUrl && (artworkUrl.indexOf("https://") === 0 || artworkUrl.indexOf("data:image/") === 0))
                                ? artworkUrl
                                : "";
                            var isFav = isFavoritePlaylistName(cleanName);

                            if (byName[key]) {
                                var existing = byName[key];
                                if (!existing.url && safeUrl) existing.url = safeUrl;
                                if (!existing.artworkUrl && safeArt) existing.artworkUrl = safeArt;
                                return;
                            }
                            var item = {
                                name: cleanName,
                                url: safeUrl,
                                artworkUrl: safeArt,
                                isFavorites: isFav
                            };
                            byName[key] = item;
                            collected.push(item);
                            if (safeUrl) lastScrapedPlaylistsByUrl[safeUrl] = cleanName;
                        }

                        // Strategy 1: Find the "Playlists" section header inside the sidebar and read its sibling/child rows
                        var headerCandidates = sidebar.querySelectorAll("h1, h2, h3, h4, h5, p, span, div, label");
                        var sectionRoot = null;
                        for (var h = 0; h < headerCandidates.length; h++) {
                            var hEl = headerCandidates[h];
                            var hText = String(hEl.textContent || "").replace(/\s+/g, " ").trim();
                            // Strip trailing "+" if button is inside header
                            var hTextNoPlus = hText.replace(/\+$/, "").trim();
                            if (isPlaylistHeadingText(hText) || isPlaylistHeadingText(hTextNoPlus)) {
                                // Walk up to the container holding the section items
                                var parent = hEl.parentElement;
                                var steps = 0;
                                while (parent && parent !== sidebar && steps < 3) {
                                    var linkOrImgCount = parent.querySelectorAll("a, button, li, [role='button'], [role='link']").length;
                                    var textLen = String(parent.textContent || "").trim().length;
                                    if (linkOrImgCount >= 2 && textLen > 20) {
                                        sectionRoot = parent;
                                        break;
                                    }
                                    parent = parent.parentElement;
                                    steps++;
                                }
                                if (!sectionRoot && hEl.parentElement) {
                                    sectionRoot = hEl.parentElement.parentElement || hEl.parentElement;
                                }
                                if (sectionRoot) break;
                            }
                        }

                        if (sectionRoot) {
                            var rows = sectionRoot.querySelectorAll("a, li, button, [role='button'], [role='link']");
                            for (var r = 0; r < rows.length; r++) {
                                var row = rows[r];
                                // Ignore tiny icon-only buttons like "+" or "..."
                                var rowLabel = extractPlaylistLabel(row);
                                if (!rowLabel) continue;
                                // Skip if this wrapper contains multiple nested playlist links
                                if (row.tagName !== "A" && row.querySelectorAll("a").length > 1) continue;
                                if (row.querySelectorAll("img").length > 1) continue;
                                var link = row.tagName === "A" ? row : (row.querySelector ? row.querySelector("a[href]") : null);
                                var href = link ? link.getAttribute("href") : "";
                                var art = extractPlaylistArtwork(row);
                                addCandidate(rowLabel, href, art);
                            }

                            // Fallback for clickable <div> items inside the Playlists section
                            if (collected.length <= 1) {
                                var divs = sectionRoot.querySelectorAll("div");
                                for (var d = 0; d < divs.length; d++) {
                                    var dv = divs[d];
                                    if (dv.querySelectorAll("div").length > 2) continue;
                                    if (dv.querySelectorAll("img").length > 1) continue;
                                    var rect = dv.getBoundingClientRect();
                                    if (rect.height > 76) continue;
                                    var dLabel = extractPlaylistLabel(dv);
                                    if (!dLabel) continue;
                                    var dLink = dv.querySelector("a[href]");
                                    var dHref = dLink ? dLink.getAttribute("href") : "";
                                    var dArt = extractPlaylistArtwork(dv);
                                    addCandidate(dLabel, dHref, dArt);
                                }
                            }
                        }

                        // Strategy 2: Any explicit playlist link inside the sidebar
                        var playlistLinks = sidebar.querySelectorAll("a[href*='/playlist'], a[href*='playlist']");
                        for (var p = 0; p < playlistLinks.length; p++) {
                            var plLink = playlistLinks[p];
                            var pLabel = extractPlaylistLabel(plLink);
                            var pHref = plLink.getAttribute("href") || "";
                            var pArt = extractPlaylistArtwork(plLink);
                            addCandidate(pLabel, pHref, pArt);
                        }

                        var sig = "";
                        for (var i = 0; i < collected.length; i++) {
                            sig += collected[i].name + "|" + collected[i].url + "|" + (collected[i].artworkUrl ? "1" : "0") + ";";
                        }

                        if ((force || (sig && sig !== lastSitePlaylistsSig)) && collected.length > 0) {
                            lastSitePlaylistsSig = sig;
                            if (window.AndroidMediaBridge && window.AndroidMediaBridge.onSitePlaylists) {
                                window.AndroidMediaBridge.onSitePlaylists(JSON.stringify(collected));
                            }
                        }
                        return collected;
                    } catch (e) {
                        return [];
                    }
                }

                function scrapeCurrentPlaylistTracks(force) {
                    try {
                        var pageUrl = window.location.href || "";
                        var matchedName = lastScrapedPlaylistsByUrl[pageUrl] || "";
                        var isPlaylistRoute = /\/playlist(s)?(\/|\?)/i.test(pageUrl) && !/\/playlists\/?$/i.test(pageUrl);
                        if (!isPlaylistRoute && !matchedName) return;

                        var sidebar = (detectedSidebarEl && document.body && document.body.contains(detectedSidebarEl))
                            ? detectedSidebarEl
                            : null;
                        var mainEl = document.querySelector("[data-sh-main='1'], main, [role='main']") || document.body;
                        if (!mainEl) return;

                        var playlistName = matchedName;
                        if (!playlistName) {
                            var h1 = mainEl.querySelector("h1");
                            if (h1 && (!sidebar || !sidebar.contains(h1))) {
                                playlistName = String(h1.textContent || "").replace(/\s+/g, " ").trim().slice(0, 80);
                            }
                        }
                        if (!playlistName) return;
                        var plLower = playlistName.toLowerCase();
                        if (IGNORED_PLAYLIST_LABELS[plLower]) return;

                        var candidates = mainEl.querySelectorAll(
                            "[data-testid*='track' i], [data-testid*='song' i], tr, [role='row'], [class*='track-row' i], [class*='trackRow' i], [class*='song-row' i], [class*='songRow' i]"
                        );
                        var tracks = [];
                        var seen = {};

                        function inspectTrackRow(row) {
                            if (tracks.length >= 150) return;
                            if (!row || (sidebar && sidebar.contains(row))) return;
                            if (row.closest && row.closest("[data-sh-player-card='1'], [data-sh-player-bar='1']")) return;
                            var rect = row.getBoundingClientRect();
                            if (rect.height < 28 || rect.height > 120 || rect.width < 160) return;
                            var lines = extractCleanTextLines(row);
                            if (lines.length === 0) return;
                            var title = lines[0];
                            if (!title || title.length < 1 || title.toLowerCase() === plLower) return;
                            var tLower = title.toLowerCase();
                            if (tLower === "title" || tLower === "song" || tLower === "artist" || tLower === "album" || tLower === "time") return;
                            var artist = lines.length > 1 ? lines[1] : "";
                            var dedupKey = tLower + "::" + artist.toLowerCase();
                            if (seen[dedupKey]) return;
                            seen[dedupKey] = true;
                            var link = row.tagName === "A" ? row : (row.querySelector ? row.querySelector("a[href]") : null);
                            var trackUrl = link ? resolveHttpsUrl(link.getAttribute("href")) : "";
                            tracks.push({
                                title: title,
                                artist: artist,
                                album: "",
                                url: trackUrl || resolveHttpsUrl(pageUrl)
                            });
                        }

                        for (var c = 0; c < candidates.length; c++) {
                            inspectTrackRow(candidates[c]);
                        }

                        // Fallback: row-like items with artwork thumbnail inside the playlist main area
                        if (tracks.length === 0) {
                            var imgs = mainEl.querySelectorAll("img");
                            for (var im = 0; im < imgs.length && tracks.length < 150; im++) {
                                var img = imgs[im];
                                if (sidebar && sidebar.contains(img)) continue;
                                var ir = img.getBoundingClientRect();
                                if (ir.width < 28 || ir.width > 72 || ir.height < 28 || ir.height > 72) continue;
                                var rowEl = img.parentElement;
                                var d = 0;
                                while (rowEl && rowEl !== mainEl && d < 4) {
                                    var rr = rowEl.getBoundingClientRect();
                                    if (rr.width >= 200 && rr.height >= 36 && rr.height <= 96) {
                                        inspectTrackRow(rowEl);
                                        break;
                                    }
                                    rowEl = rowEl.parentElement;
                                    d++;
                                }
                            }
                        }

                        if (tracks.length === 0) return;

                        var sig = pageUrl + "::" + playlistName + "::" + tracks.length + "::" + tracks[0].title + "::" + tracks[tracks.length - 1].title;
                        if (force || sig !== lastSitePlaylistTracksSig) {
                            lastSitePlaylistTracksSig = sig;
                            if (window.AndroidMediaBridge && window.AndroidMediaBridge.onSitePlaylistTracks) {
                                window.AndroidMediaBridge.onSitePlaylistTracks(playlistName, pageUrl, JSON.stringify(tracks));
                            }
                        }
                    } catch (e) {}
                }

                function scheduleMobileLayoutFix(delayMs) {
                    if (isTextInputActive() && document.documentElement && document.documentElement.classList.contains("sh-mobile-drawer-enabled")) {
                        return;
                    }
                    if (mobileFixTimer) clearTimeout(mobileFixTimer);
                    var wait = delayMs || 280;
                    var elapsed = Date.now() - lastLayoutFixTime;
                    if (elapsed < 650 && wait < 420) {
                        wait = 650 - elapsed;
                    }
                    mobileFixTimer = setTimeout(applyMobileLayoutFix, wait);
                }

                function scheduleMediaScan(delayMs) {
                    if (mediaScanTimer) return;
                    mediaScanTimer = setTimeout(function() {
                        mediaScanTimer = null;
                        scanMedia();
                    }, delayMs || 250);
                }

                function scheduleMetadataRead(delayMs) {
                    if (metaReadTimer) return;
                    metaReadTimer = setTimeout(function() {
                        metaReadTimer = null;
                        readMetadata();
                    }, delayMs || 260);
                }

                hookMediaSession();
                scanMedia();
                readMetadata();
                applyMobileLayoutFix();
                scrapeSitePlaylists(false);
                scrapeCurrentPlaylistTracks(false);
                setTimeout(function() { applyMobileLayoutFix(); scrapeSitePlaylists(false); scrapeCurrentPlaylistTracks(false); }, 250);
                setTimeout(function() { applyMobileLayoutFix(); scrapeSitePlaylists(false); scrapeCurrentPlaylistTracks(false); }, 750);
                setTimeout(function() { applyMobileLayoutFix(); scrapeSitePlaylists(false); scrapeCurrentPlaylistTracks(false); }, 1600);
                setTimeout(function() { scrapeSitePlaylists(false); scrapeCurrentPlaylistTracks(false); }, 3200);

                window.addEventListener("resize", function() {
                    var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                    // Ignore height-only resizes caused by the soft keyboard opening/closing during search
                    if (lastLayoutWidth > 0 && Math.abs(vw - lastLayoutWidth) < 2) {
                        return;
                    }
                    scheduleMobileLayoutFix(180);
                });
                document.addEventListener("focusout", function() {
                    // Catch up layout and metadata gently after the user leaves the search bar
                    setTimeout(function() {
                        if (!isTextInputActive()) {
                            scheduleMetadataRead(120);
                            scheduleMobileLayoutFix(260);
                        }
                    }, 180);
                }, true);
                window.addEventListener("popstate", function() {
                    scheduleMobileLayoutFix(220);
                    setTimeout(function() { scrapeSitePlaylists(false); scrapeCurrentPlaylistTracks(false); }, 600);
                });
                window.addEventListener("hashchange", function() {
                    scheduleMobileLayoutFix(220);
                    setTimeout(function() { scrapeSitePlaylists(false); scrapeCurrentPlaylistTracks(false); }, 600);
                });

                try {
                    var observer = new MutationObserver(function(mutations) {
                        var hasElementChange = false;
                        for (var mi = 0; mi < mutations.length; mi++) {
                            var m = mutations[mi];
                            if (m.addedNodes && m.addedNodes.length > 0) {
                                for (var ai = 0; ai < m.addedNodes.length; ai++) {
                                    var node = m.addedNodes[ai];
                                    if (node && node.nodeType === 1 &&
                                        node.id !== "sh-drawer-backdrop" &&
                                        node.id !== "streamhub-mobile-layout-css"
                                    ) {
                                        hasElementChange = true;
                                        break;
                                    }
                                }
                            }
                            if (!hasElementChange && m.removedNodes && m.removedNodes.length > 0) {
                                for (var ri = 0; ri < m.removedNodes.length; ri++) {
                                    var rNode = m.removedNodes[ri];
                                    if (rNode && rNode.nodeType === 1 && rNode.id !== "sh-drawer-backdrop") {
                                        hasElementChange = true;
                                        break;
                                    }
                                }
                            }
                            if (hasElementChange) break;
                        }
                        if (!hasElementChange) return;

                        scheduleMediaScan(260);
                        // Skip heavy DOM scans while the user is typing in the search bar
                        if (isTextInputActive()) {
                            return;
                        }
                        scheduleMetadataRead(260);
                        scheduleMobileLayoutFix(480);
                        var now = Date.now();
                        if (now - lastPlaylistScrapeTime > 1800) {
                            lastPlaylistScrapeTime = now;
                            setTimeout(function() {
                                if (!isTextInputActive()) {
                                    scrapeSitePlaylists(false);
                                    scrapeCurrentPlaylistTracks(false);
                                }
                            }, 450);
                        }
                    });
                    observer.observe(document.documentElement || document.body, { childList: true, subtree: true });
                } catch (e) {}

                setInterval(function() {
                    var typing = isTextInputActive();
                    var playing = anyMediaPlaying();
                    if (!typing || playing) {
                        readMetadata();
                    }
                    safePostState(playing);
                    var now = Date.now();
                    if (!typing && (now - lastIntervalScrapeTime > 5000)) {
                        lastIntervalScrapeTime = now;
                        scrapeSitePlaylists(false);
                        scrapeCurrentPlaylistTracks(false);
                    }
                    if (
                        !typing &&
                        !isDrawerAnimating &&
                        document.documentElement &&
                        document.documentElement.classList.contains("sh-mobile-drawer-enabled") &&
                        playing &&
                        !document.querySelector("[data-sh-player-bar='1'], [data-sh-player-card='1']")
                    ) {
                        var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                        var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                        if (vw > 0 && vh > 0) centerFloatingPlayerBar(detectedSidebarEl, vw, vh);
                    }
                }, 1500);
            })();
        """.trimIndent()

        private val MOVIES_OBSERVER_JS = """
            (function() {
                if (window.__streamhubMoviesInstalled) return;
                window.__streamhubMoviesInstalled = true;

                function notifyStart() {
                    if (window.AndroidVideoBridge) {
                        try { window.AndroidVideoBridge.onVideoStarted(); } catch (e) {}
                    }
                }

                function notifyPause() {
                    if (window.AndroidVideoBridge) {
                        try { window.AndroidVideoBridge.onVideoPaused(); } catch (e) {}
                    }
                }

                function attachVideo(el) {
                    if (!el || el.__shMovieAttached) return;
                    el.__shMovieAttached = true;
                    el.addEventListener("play", notifyStart);
                    el.addEventListener("playing", notifyStart);
                    el.addEventListener("pause", notifyPause);
                    el.addEventListener("ended", notifyPause);
                }

                function scan() {
                    var vids = document.querySelectorAll("video");
                    for (var i = 0; i < vids.length; i++) attachVideo(vids[i]);
                }

                scan();
                try {
                    var obs = new MutationObserver(scan);
                    obs.observe(document.documentElement || document.body, { childList: true, subtree: true });
                } catch (e) {}

                document.addEventListener("play", function(ev) {
                    if (ev.target && ev.target.tagName && ev.target.tagName.toLowerCase() === "video") {
                        notifyStart();
                    }
                }, true);
            })();
        """.trimIndent()
        private val WEB_DSP_JS = """
            (function() {
                if (window.__streamhubDsp) return;
                var GRAPHIC_FREQS = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
                var ctx = null;
                var sourceMap = new WeakMap();
                var attachedCount = 0;
                var preampNode = null;
                var graphicNodes = [];
                var dynamicHead = null;
                var dynamicTail = null;
                var paramNodes = [];
                var autoEqNodes = [];
                var bassTunerSub = null;
                var bassTunerMid = null;
                var bassBoostNode = null;
                var compNode = null;
                var limNode = null;
                var splitNode = null;
                var mergeNode = null;
                var midSum = null;
                var sideDiffL = null;
                var sideDiffR = null;
                var sideGain = null;
                var balL = null;
                var balR = null;
                var dryGain = null;
                var wetGain = null;
                var convolver = null;
                var analyser = null;
                var lastIrKey = "";
                var currentSettings = null;
                var visualizerActive = false;
                var corsBlocked = false;
                var freqBuf = null;
                var timeBuf = null;
                var hookedMedia = null;

                function dbToLin(db) {
                    return Math.pow(10, (db || 0) / 20);
                }

                function mapFilterType(code) {
                    var c = String(code || "PK").toUpperCase();
                    if (c === "LS" || c === "LSC") return "lowshelf";
                    if (c === "HS" || c === "HSC") return "highshelf";
                    if (c === "LP" || c === "LPQ") return "lowpass";
                    if (c === "HP" || c === "HPQ") return "highpass";
                    if (c === "NO") return "notch";
                    if (c === "BP") return "bandpass";
                    return "peaking";
                }

                function ensureContext() {
                    if (ctx) {
                        if (ctx.state === "suspended") {
                            try { ctx.resume(); } catch (e) {}
                        }
                        return ctx;
                    }
                    var AC = window.AudioContext || window.webkitAudioContext;
                    if (!AC) return null;
                    try {
                        ctx = new AC();
                    } catch (e) {
                        return null;
                    }
                    preampNode = ctx.createGain();
                    graphicNodes = [];
                    var prev = preampNode;
                    for (var i = 0; i < GRAPHIC_FREQS.length; i++) {
                        var biq = ctx.createBiquadFilter();
                        biq.type = "peaking";
                        biq.frequency.value = GRAPHIC_FREQS[i];
                        biq.Q.value = 1.41;
                        biq.gain.value = 0;
                        prev.connect(biq);
                        prev = biq;
                        graphicNodes.push(biq);
                    }
                    dynamicHead = ctx.createGain();
                    dynamicTail = ctx.createGain();
                    prev.connect(dynamicHead);
                    dynamicHead.connect(dynamicTail);

                    bassTunerSub = ctx.createBiquadFilter();
                    bassTunerSub.type = "lowshelf";
                    bassTunerSub.gain.value = 0;
                    bassTunerMid = ctx.createBiquadFilter();
                    bassTunerMid.type = "peaking";
                    bassTunerMid.gain.value = 0;
                    bassBoostNode = ctx.createBiquadFilter();
                    bassBoostNode.type = "lowshelf";
                    bassBoostNode.gain.value = 0;

                    compNode = ctx.createDynamicsCompressor();
                    compNode.threshold.value = 0;
                    compNode.ratio.value = 1;

                    limNode = ctx.createDynamicsCompressor();
                    limNode.threshold.value = -1.5;
                    limNode.knee.value = 0;
                    limNode.ratio.value = 20;
                    limNode.attack.value = 0.001;
                    limNode.release.value = 0.08;

                    // Mid-side stereo matrix + balance
                    splitNode = ctx.createChannelSplitter(2);
                    mergeNode = ctx.createChannelMerger(2);
                    midSum = ctx.createGain();
                    midSum.gain.value = 0.5;
                    sideDiffL = ctx.createGain();
                    sideDiffL.gain.value = 0.5;
                    sideDiffR = ctx.createGain();
                    sideDiffR.gain.value = -0.5;
                    sideGain = ctx.createGain();
                    sideGain.gain.value = 1.0;
                    var invSide = ctx.createGain();
                    invSide.gain.value = -1.0;
                    balL = ctx.createGain();
                    balL.gain.value = 1.0;
                    balR = ctx.createGain();
                    balR.gain.value = 1.0;

                    splitNode.connect(midSum, 0);
                    splitNode.connect(midSum, 1);
                    splitNode.connect(sideDiffL, 0);
                    splitNode.connect(sideDiffR, 1);
                    sideDiffL.connect(sideGain);
                    sideDiffR.connect(sideGain);
                    sideGain.connect(invSide);

                    midSum.connect(balL);
                    sideGain.connect(balL);
                    midSum.connect(balR);
                    invSide.connect(balR);
                    balL.connect(mergeNode, 0, 0);
                    balR.connect(mergeNode, 0, 1);

                    // Reverb parallel bus
                    dryGain = ctx.createGain();
                    dryGain.gain.value = 1.0;
                    wetGain = ctx.createGain();
                    wetGain.gain.value = 0.0;
                    convolver = ctx.createConvolver();

                    analyser = ctx.createAnalyser();
                    analyser.fftSize = 512;
                    analyser.smoothingTimeConstant = 0.65;
                    freqBuf = new Uint8Array(analyser.frequencyBinCount);
                    timeBuf = new Float32Array(analyser.fftSize);

                    dynamicTail.connect(bassTunerSub);
                    bassTunerSub.connect(bassTunerMid);
                    bassTunerMid.connect(bassBoostNode);
                    bassBoostNode.connect(compNode);
                    compNode.connect(splitNode);
                    mergeNode.connect(dryGain);
                    mergeNode.connect(convolver);
                    convolver.connect(wetGain);
                    dryGain.connect(limNode);
                    wetGain.connect(limNode);
                    limNode.connect(analyser);
                    analyser.connect(ctx.destination);
                    return ctx;
                }

                function rebuildDynamicChain(s) {
                    if (!ctx || !dynamicHead || !dynamicTail) return;
                    try { dynamicHead.disconnect(); } catch (e) {}
                    for (var i = 0; i < paramNodes.length; i++) {
                        try { paramNodes[i].disconnect(); } catch (e) {}
                    }
                    for (var j = 0; j < autoEqNodes.length; j++) {
                        try { autoEqNodes[j].disconnect(); } catch (e) {}
                    }
                    paramNodes = [];
                    autoEqNodes = [];
                    var prev = dynamicHead;
                    if (s && s.enabled) {
                        var pList = s.parametricFilters || [];
                        for (var p = 0; p < pList.length; p++) {
                            var f = pList[p];
                            if (!f || !f.enabled) continue;
                            var node = ctx.createBiquadFilter();
                            node.type = mapFilterType(f.type);
                            node.frequency.value = Math.max(20, Math.min(20000, f.freq || 1000));
                            node.Q.value = Math.max(0.1, Math.min(18, f.q || 1.41));
                            node.gain.value = Math.max(-18, Math.min(18, f.gain || 0));
                            prev.connect(node);
                            prev = node;
                            paramNodes.push(node);
                        }
                        if (s.autoEqEnabled && s.autoEqFilters && s.autoEqFilters.length) {
                            for (var a = 0; a < s.autoEqFilters.length; a++) {
                                var af = s.autoEqFilters[a];
                                if (!af || !af.enabled) continue;
                                var an = ctx.createBiquadFilter();
                                an.type = mapFilterType(af.type);
                                an.frequency.value = Math.max(20, Math.min(20000, af.freq || 1000));
                                an.Q.value = Math.max(0.1, Math.min(18, af.q || 1.41));
                                an.gain.value = Math.max(-18, Math.min(18, af.gain || 0));
                                prev.connect(an);
                                prev = an;
                                autoEqNodes.push(an);
                            }
                        }
                    }
                    prev.connect(dynamicTail);
                }

                function buildImpulseResponse(rv) {
                    if (!ctx || !convolver) return;
                    var key = [rv.roomSize, rv.decay, rv.damping].join(":");
                    if (key === lastIrKey) return;
                    lastIrKey = key;
                    var sr = ctx.sampleRate || 44100;
                    var seconds = Math.max(0.25, Math.min(4.0, 0.35 + rv.roomSize * 1.4 + rv.decay * 1.8));
                    var len = Math.floor(sr * seconds);
                    var ir = ctx.createBuffer(2, len, sr);
                    var damp = Math.max(0.5, 1.5 + rv.damping * 3.5);
                    for (var ch = 0; ch < 2; ch++) {
                        var data = ir.getChannelData(ch);
                        for (var i = 0; i < len; i++) {
                            var env = Math.pow(1 - i / len, damp);
                            data[i] = (Math.random() * 2 - 1) * env * 0.6;
                        }
                    }
                    convolver.buffer = ir;
                }

                function attachMediaElements() {
                    var c = ensureContext();
                    if (!c) return;
                    var list = document.querySelectorAll("audio, video");
                    for (var i = 0; i < list.length; i++) {
                        var el = list[i];
                        if (sourceMap.has(el)) continue;
                        var srcAttr = el.currentSrc || el.src || "";
                        // Do NOT attach before a source URL exists, or Chromium will silence later cross-origin playback
                        if (!srcAttr) continue;
                        try {
                            if (srcAttr.indexOf("http") === 0) {
                                try {
                                    var u = new URL(srcAttr, window.location.href);
                                    if (u.origin !== window.location.origin && !el.crossOrigin) {
                                        corsBlocked = true;
                                        continue;
                                    }
                                } catch (e) {}
                            }
                            var srcNode = c.createMediaElementSource(el);
                            srcNode.connect(preampNode);
                            sourceMap.set(el, srcNode);
                            attachedCount++;
                            hookedMedia = el;
                            corsBlocked = false;
                        } catch (e) {
                            corsBlocked = true;
                        }
                    }
                }

                function applyParams() {
                    if (!currentSettings) return;
                    var c = ensureContext();
                    if (!c) return;
                    var s = currentSettings;
                    var t = c.currentTime;
                    if (!s.enabled) {
                        preampNode.gain.setTargetAtTime(1.0, t, 0.02);
                        for (var i = 0; i < graphicNodes.length; i++) {
                            graphicNodes[i].gain.setTargetAtTime(0, t, 0.02);
                        }
                        bassTunerSub.gain.setTargetAtTime(0, t, 0.02);
                        bassTunerMid.gain.setTargetAtTime(0, t, 0.02);
                        bassBoostNode.gain.setTargetAtTime(0, t, 0.02);
                        compNode.threshold.setTargetAtTime(0, t, 0.02);
                        compNode.ratio.setTargetAtTime(1, t, 0.02);
                        sideGain.gain.setTargetAtTime(1.0, t, 0.02);
                        balL.gain.setTargetAtTime(1.0, t, 0.02);
                        balR.gain.setTargetAtTime(1.0, t, 0.02);
                        dryGain.gain.setTargetAtTime(1.0, t, 0.02);
                        wetGain.gain.setTargetAtTime(0.0, t, 0.02);
                        limNode.threshold.setTargetAtTime(0, t, 0.02);
                        limNode.ratio.setTargetAtTime(1, t, 0.02);
                        rebuildDynamicChain(s);
                        return;
                    }
                    var totalPre = (s.preampDb || 0) + (s.autoEqEnabled && s.autoEqFilters && s.autoEqFilters.length ? (s.autoEqPreampDb || 0) : 0);
                    preampNode.gain.setTargetAtTime(dbToLin(totalPre), t, 0.02);
                    var gBands = s.graphicBandsDb || [];
                    for (var g = 0; g < graphicNodes.length; g++) {
                        graphicNodes[g].gain.setTargetAtTime(gBands[g] || 0, t, 0.02);
                    }
                    rebuildDynamicChain(s);

                    var bt = s.bassTuner || {};
                    if (bt.enabled) {
                        var subG = Math.max(-9, Math.min(9, (bt.subBassDb || 0) + (bt.intensity || 0) * 4));
                        var midG = Math.max(-9, Math.min(9, (bt.midBassDb || 0) + (bt.intensity || 0) * 2.5));
                        bassTunerSub.frequency.setTargetAtTime(Math.max(30, Math.min(140, (bt.freq || 80) * 0.72)), t, 0.02);
                        bassTunerSub.gain.setTargetAtTime(subG, t, 0.02);
                        bassTunerMid.frequency.setTargetAtTime(bt.freq || 80, t, 0.02);
                        bassTunerMid.Q.setTargetAtTime(bt.q || 0.9, t, 0.02);
                        bassTunerMid.gain.setTargetAtTime(midG, t, 0.02);
                    } else {
                        bassTunerSub.gain.setTargetAtTime(0, t, 0.02);
                        bassTunerMid.gain.setTargetAtTime(0, t, 0.02);
                    }

                    var bb = s.bassBoost || {};
                    if (bb.enabled) {
                        bassBoostNode.frequency.setTargetAtTime(bb.freq || 75, t, 0.02);
                        bassBoostNode.gain.setTargetAtTime((bb.gainDb || 0) * (bb.intensity || 0), t, 0.02);
                    } else {
                        bassBoostNode.gain.setTargetAtTime(0, t, 0.02);
                    }

                    var cp = s.compressor || {};
                    if (cp.enabled) {
                        compNode.threshold.setTargetAtTime(cp.thresholdDb != null ? cp.thresholdDb : -18, t, 0.02);
                        compNode.ratio.setTargetAtTime(Math.max(1, Math.min(20, cp.ratio || 3)), t, 0.02);
                        compNode.attack.setTargetAtTime(Math.max(0.001, (cp.attackMs || 15) / 1000), t, 0.02);
                        compNode.release.setTargetAtTime(Math.max(0.02, (cp.releaseMs || 150) / 1000), t, 0.02);
                        compNode.knee.setTargetAtTime(Math.max(0, Math.min(40, cp.kneeDb || 6)), t, 0.02);
                    } else {
                        compNode.threshold.setTargetAtTime(0, t, 0.02);
                        compNode.ratio.setTargetAtTime(1, t, 0.02);
                    }

                    var st = s.stereo || {};
                    var widthVal = st.mode === "MONO" ? 0 : (st.width != null ? st.width : 1);
                    sideGain.gain.setTargetAtTime(widthVal, t, 0.02);
                    var bal = st.balance || 0;
                    balL.gain.setTargetAtTime(Math.min(1, 1 - bal), t, 0.02);
                    balR.gain.setTargetAtTime(Math.min(1, 1 + bal), t, 0.02);

                    var rv = s.reverb || {};
                    if (rv.enabled) {
                        buildImpulseResponse(rv);
                        dryGain.gain.setTargetAtTime(rv.dry != null ? rv.dry : 0.85, t, 0.03);
                        wetGain.gain.setTargetAtTime(rv.wet != null ? rv.wet : 0.22, t, 0.03);
                    } else {
                        dryGain.gain.setTargetAtTime(1.0, t, 0.03);
                        wetGain.gain.setTargetAtTime(0.0, t, 0.03);
                    }

                    var lm = s.limiter || {};
                    if (lm.enabled) {
                        limNode.threshold.setTargetAtTime(lm.thresholdDb != null ? lm.thresholdDb : -1.5, t, 0.02);
                        limNode.ratio.setTargetAtTime(20, t, 0.02);
                        limNode.release.setTargetAtTime(Math.max(0.01, (lm.releaseMs || 80) / 1000), t, 0.02);
                    } else {
                        limNode.threshold.setTargetAtTime(0, t, 0.02);
                        limNode.ratio.setTargetAtTime(1, t, 0.02);
                    }
                }

                window.__streamhubDsp = {
                    applySettings: function(jsonStr) {
                        try {
                            currentSettings = typeof jsonStr === "string" ? JSON.parse(jsonStr) : jsonStr;
                            attachMediaElements();
                            applyParams();
                        } catch (e) {}
                    },
                    setVisualizerActive: function(active) {
                        visualizerActive = !!active;
                        if (visualizerActive) attachMediaElements();
                    },
                    getTelemetry: function() {
                        if (!analyser || !ctx || corsBlocked || attachedCount === 0) {
                            return {
                                spectrum: [],
                                waveform: [],
                                bassEnergy: 0,
                                gainReductionDb: 0,
                                peakDb: -60,
                                sampleRateHz: ctx ? ctx.sampleRate : 44100,
                                channelCount: 2,
                                isLive: false,
                                webCorsBlocked: corsBlocked,
                                webAttached: false
                            };
                        }
                        var playing = hookedMedia && !hookedMedia.paused && !hookedMedia.ended;
                        if (!playing) {
                            return {
                                spectrum: [],
                                waveform: [],
                                bassEnergy: 0,
                                gainReductionDb: 0,
                                peakDb: -60,
                                sampleRateHz: ctx.sampleRate || 44100,
                                channelCount: 2,
                                isLive: false,
                                webCorsBlocked: false,
                                webAttached: true
                            };
                        }
                        analyser.getByteFrequencyData(freqBuf);
                        analyser.getFloatTimeDomainData(timeBuf);
                        var bins = 48;
                        var spec = [];
                        var bassSum = 0;
                        var bassCount = 0;
                        var maxBin = freqBuf.length;
                        for (var b = 0; b < bins; b++) {
                            var i0 = Math.floor(Math.pow(b / bins, 1.8) * (maxBin - 1));
                            var i1 = Math.max(i0, Math.floor(Math.pow((b + 1) / bins, 1.8) * (maxBin - 1)));
                            var peak = 0;
                            for (var k = i0; k <= i1 && k < maxBin; k++) {
                                if (freqBuf[k] > peak) peak = freqBuf[k];
                            }
                            var norm = peak / 255;
                            spec.push(norm);
                            if (b < 9) { bassSum += norm; bassCount++; }
                        }
                        var wave = [];
                        var peakAbs = 0;
                        var step = Math.max(1, Math.floor(timeBuf.length / 96));
                        for (var w = 0; w < 96; w++) {
                            var s = timeBuf[Math.min(timeBuf.length - 1, w * step)] || 0;
                            if (Math.abs(s) > peakAbs) peakAbs = Math.abs(s);
                            wave.push(s);
                        }
                        var peakDb = peakAbs > 0.00001 ? 20 * Math.log10(peakAbs) : -60;
                        return {
                            spectrum: spec,
                            waveform: wave,
                            bassEnergy: bassCount > 0 ? bassSum / bassCount : 0,
                            gainReductionDb: compNode && compNode.reduction ? compNode.reduction : 0,
                            peakDb: Math.max(-60, Math.min(0, peakDb)),
                            sampleRateHz: ctx.sampleRate || 44100,
                            channelCount: 2,
                            isLive: true,
                            webCorsBlocked: false,
                            webAttached: true
                        };
                    }
                };
                document.addEventListener("play", function() {
                    if (currentSettings) {
                        attachMediaElements();
                        applyParams();
                    }
                }, true);
            })();
        """.trimIndent()
    }
}
