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

        fun requestDownloadCurrentSong(webView: WebView?) {
            evaluate(webView, "window.__streamhub && window.__streamhub.downloadCurrentSong();")
        }

        fun handleBrowserDownloadUrl(webView: WebView?, url: String, suggestedName: String?) {
            val escapedUrl = org.json.JSONObject.quote(url)
            val escapedName = org.json.JSONObject.quote(suggestedName.orEmpty())
            evaluate(
                webView,
                "window.__streamhub && window.__streamhub.handleExternalDownload($escapedUrl, $escapedName);",
            )
        }

        fun injectMusicBridgeScript(webView: WebView?) {
            evaluate(webView, MUSIC_OBSERVER_JS)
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

                function readMetadata() {
                    try {
                        if (navigator.mediaSession && navigator.mediaSession.metadata) {
                            var m = navigator.mediaSession.metadata;
                            var art = extractArtwork(m.artwork);
                            if (m.title || m.artist || art) {
                                safePostMeta({
                                    title: m.title || document.title || "",
                                    artist: m.artist || "",
                                    album: m.album || "",
                                    artwork: art
                                });
                                return;
                            }
                        }
                    } catch (e) {}

                    var title = pickDomText([
                        '[data-testid="track-title"]',
                        '[class*="now-playing"] [class*="title"]',
                        '[class*="player"] [class*="title"]',
                        '[class*="track-title"]',
                        '[class*="song-title"]',
                        '[class*="trackTitle"]',
                        '[class*="songTitle"]'
                    ]) || (document.title ? document.title.replace(/\s*[-|•].*$/, "").trim() : "");

                    var artist = pickDomText([
                        '[data-testid="track-artist"]',
                        '[class*="now-playing"] [class*="artist"]',
                        '[class*="player"] [class*="artist"]',
                        '[class*="track-artist"]',
                        '[class*="song-artist"]',
                        '[class*="trackArtist"]',
                        '[class*="artist-name"]'
                    ]);

                    var artwork = pickDomImage([
                        '[class*="now-playing"] img',
                        '[class*="player"] img',
                        '[class*="cover"] img',
                        '[class*="artwork"] img',
                        'img[class*="cover"]',
                        'img[class*="album"]'
                    ]);

                    if (title || artist || artwork) {
                        safePostMeta({ title: title, artist: artist, album: "", artwork: artwork });
                    }
                }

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
                    });
                    el.addEventListener("playing", function() {
                        readMetadata();
                        safePostState(true);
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
                    syncNow: function() {
                        scanMedia();
                        readMetadata();
                        safePostState(anyMediaPlaying());
                    }
                };

                hookMediaSession();
                scanMedia();
                readMetadata();

                try {
                    var observer = new MutationObserver(function() {
                        scanMedia();
                        readMetadata();
                    });
                    observer.observe(document.documentElement || document.body, { childList: true, subtree: true });
                } catch (e) {}

                setInterval(function() {
                    readMetadata();
                    safePostState(anyMediaPlaying());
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
    }
}
