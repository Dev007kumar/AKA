package com.example

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView

/**
 * JavaScript bridge connecting the Music and Movies WebViews to native Android playback controls.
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
         * Injects a lightweight observer for navigator.mediaSession + HTML5 media elements + DOM fallbacks
         * and exposes window.__streamhub transport methods for native buttons/headsets/notification controls.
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

                function safePostMeta(meta) {
                    if (!window.AndroidMediaBridge) return;
                    var title = (meta.title || "").toString().trim();
                    var artist = (meta.artist || "").toString().trim();
                    var album = (meta.album || "").toString().trim();
                    var artwork = (meta.artwork || "").toString().trim();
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
                    syncNow: function() {
                        scanMedia();
                        readMetadata();
                        safePostState(anyMediaPlaying());
                    }
                };

                hookMediaSession();
                scanMedia();
                readMetadata();

                // Observe dynamic audio/video elements added by SPAs
                try {
                    var observer = new MutationObserver(function() {
                        scanMedia();
                        readMetadata();
                    });
                    observer.observe(document.documentElement || document.body, { childList: true, subtree: true });
                } catch (e) {}

                // Light periodic sync for metadata changes that don't mutate media elements
                setInterval(function() {
                    readMetadata();
                    safePostState(anyMediaPlaying());
                }, 1500);
            })();
        """.trimIndent()

        /**
         * Injects a lightweight observer in the Movies tab to notify native code when video starts
         * so Music playback is paused automatically without auto-resuming.
         */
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
