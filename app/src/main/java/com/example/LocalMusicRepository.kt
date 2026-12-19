package com.example

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

/**
 * Local-only persistent store for downloaded/imported offline audio tracks and playlists.
 * Uses Android's Storage Access Framework (zero broad storage permissions) and the app's
 * own external Music directory for in-app downloads.
 */
class LocalMusicRepository(private val context: Context) {

    private val libraryFile = File(context.filesDir, "streamhub_library.json")
    private val artworkDir = File(context.filesDir, "album_art").apply { mkdirs() }

    private val _tracks = MutableStateFlow<List<LocalTrack>>(emptyList())
    val tracks: StateFlow<List<LocalTrack>> = _tracks.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    init {
        loadFromDisk()
    }

    /**
     * Scans the app's Downloads/Music directory for newly downloaded audio files
     * and merges them into the offline library without duplicates.
     */
    suspend fun scanDownloadedMusic(): Int = withContext(Dispatchers.IO) {
        val musicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: return@withContext 0
        if (!musicDir.exists()) return@withContext 0

        val currentList = _tracks.value.toMutableList()
        val knownUris = currentList.map { it.uriString }.toMutableSet()
        var addedCount = 0

        val files = musicDir.listFiles()
            ?.filter { it.isFile && isAudioFileName(it.name) && it.length() > 0L }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

        for (file in files) {
            val uriString = Uri.fromFile(file).toString()
            if (uriString in knownUris) continue
            val track = extractTrackFromUri(
                uri = Uri.fromFile(file),
                fallbackTitle = file.nameWithoutExtension,
                isDownloaded = true,
            )
            currentList.add(0, track)
            knownUris.add(uriString)
            addedCount++
        }

        // Prune downloaded file entries whose underlying files were deleted
        val pruned = currentList.filter { track ->
            if (track.isDownloaded && track.uriString.startsWith("file://")) {
                val path = Uri.parse(track.uriString).path
                path != null && File(path).exists()
            } else {
                true
            }
        }

        if (addedCount > 0 || pruned.size != _tracks.value.size) {
            _tracks.value = pruned
            saveToDisk()
        }
        addedCount
    }

    /**
     * Imports one or more audio URIs chosen through SAF (OpenMultipleDocuments),
     * taking persistable read permission so playback works across restarts and offline.
     */
    suspend fun importAudioUris(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext 0
        val currentList = _tracks.value.toMutableList()
        val knownUris = currentList.map { it.uriString }.toMutableSet()
        var addedCount = 0

        for (uri in uris) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                // Provider may not offer persistable flags; still attempt import
            }
            val uriString = uri.toString()
            if (uriString in knownUris) continue

            val displayName = queryDisplayName(uri)
                ?.substringBeforeLast('.')
                ?.ifBlank { null }
                ?: "Audio Track"

            val track = extractTrackFromUri(
                uri = uri,
                fallbackTitle = displayName,
                isDownloaded = false,
            )
            currentList.add(0, track)
            knownUris.add(uriString)
            addedCount++
        }

        if (addedCount > 0) {
            _tracks.value = currentList
            saveToDisk()
        }
        addedCount
    }

    /**
     * Removes a track from the offline library and all playlists.
     * Deletes the underlying file only if it lives in the app's private Music downloads dir.
     */
    suspend fun removeTrack(trackId: String) = withContext(Dispatchers.IO) {
        val target = _tracks.value.firstOrNull { it.id == trackId } ?: return@withContext
        if (target.isDownloaded && target.uriString.startsWith("file://")) {
            val path = Uri.parse(target.uriString).path
            if (path != null) {
                val file = File(path)
                if (file.exists()) file.delete()
            }
        }
        if (target.artworkPath.isNotBlank()) {
            val artFile = File(target.artworkPath)
            if (artFile.exists() && artFile.parentFile?.absolutePath == artworkDir.absolutePath) {
                artFile.delete()
            }
        }

        _tracks.value = _tracks.value.filterNot { it.id == trackId }
        _playlists.value = _playlists.value.map { pl ->
            pl.copy(trackIds = pl.trackIds.filterNot { it == trackId })
        }
        saveToDisk()
    }

    /**
     * Bookmarks a currently playing track from the web Music tab into Favorites (or a chosen playlist)
     * so users can keep their favorite web songs organized alongside offline music.
     */
    suspend fun saveWebTrackBookmark(
        title: String,
        artist: String,
        album: String,
        url: String,
        playlistId: String = FAVORITES_ID,
    ): LocalTrack? = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return@withContext null

        val cleanArtist = artist.trim().ifBlank { "StreamHub Music" }
        val existing = _tracks.value.firstOrNull {
            it.isWebBookmark &&
                it.title.equals(cleanTitle, ignoreCase = true) &&
                it.artist.equals(cleanArtist, ignoreCase = true)
        }

        val track = existing ?: LocalTrack(
            id = "web_${UUID.randomUUID()}",
            title = cleanTitle,
            artist = cleanArtist,
            album = album.trim(),
            uriString = url.ifBlank { AppTab.MUSIC.url },
            isDownloaded = false,
            isWebBookmark = true,
        ).also { created ->
            _tracks.value = listOf(created) + _tracks.value
        }

        _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
            if (pl.id == playlistId && track.id !in pl.trackIds) {
                pl.copy(trackIds = listOf(track.id) + pl.trackIds)
            } else {
                pl
            }
        }
        saveToDisk()
        track
    }

    suspend fun toggleFavorite(trackId: String): Boolean = withContext(Dispatchers.IO) {
        var nowFavorite = false
        _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
            if (pl.isFavorites) {
                if (trackId in pl.trackIds) {
                    nowFavorite = false
                    pl.copy(trackIds = pl.trackIds.filterNot { it == trackId })
                } else {
                    nowFavorite = true
                    pl.copy(trackIds = listOf(trackId) + pl.trackIds)
                }
            } else {
                pl
            }
        }
        saveToDisk()
        nowFavorite
    }

    fun isFavorite(trackId: String): Boolean {
        return _playlists.value.firstOrNull { it.isFavorites }?.trackIds?.contains(trackId) == true
    }

    fun isWebTrackFavorited(title: String, artist: String): Boolean {
        if (title.isBlank()) return false
        val favIds = _playlists.value.firstOrNull { it.isFavorites }?.trackIds?.toSet() ?: return false
        return _tracks.value.any {
            it.isWebBookmark &&
                it.id in favIds &&
                it.title.equals(title.trim(), ignoreCase = true) &&
                it.artist.equals(artist.trim().ifBlank { "StreamHub Music" }, ignoreCase = true)
        }
    }

    suspend fun createPlaylist(name: String): Playlist? = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return@withContext null
        val playlist = Playlist(
            id = "pl_${UUID.randomUUID()}",
            name = trimmed,
            trackIds = emptyList(),
            isFavorites = false,
        )
        _playlists.value = ensureFavoritesExists(_playlists.value) + playlist
        saveToDisk()
        playlist
    }

    suspend fun renamePlaylist(playlistId: String, newName: String) = withContext(Dispatchers.IO) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return@withContext
        _playlists.value = _playlists.value.map { pl ->
            if (pl.id == playlistId && !pl.isFavorites) pl.copy(name = trimmed) else pl
        }
        saveToDisk()
    }

    suspend fun deletePlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        _playlists.value = _playlists.value.filterNot { it.id == playlistId && !it.isFavorites }
        saveToDisk()
    }

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String) = withContext(Dispatchers.IO) {
        _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
            if (pl.id == playlistId && trackId !in pl.trackIds) {
                pl.copy(trackIds = pl.trackIds + trackId)
            } else {
                pl
            }
        }
        saveToDisk()
    }

    suspend fun addTracksToPlaylist(playlistId: String, trackIds: Collection<String>) = withContext(Dispatchers.IO) {
        if (trackIds.isEmpty()) return@withContext
        _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
            if (pl.id == playlistId) {
                val merged = LinkedHashSet<String>(pl.trackIds).apply { addAll(trackIds) }
                pl.copy(trackIds = merged.toList())
            } else {
                pl
            }
        }
        saveToDisk()
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = withContext(Dispatchers.IO) {
        _playlists.value = _playlists.value.map { pl ->
            if (pl.id == playlistId) {
                pl.copy(trackIds = pl.trackIds.filterNot { it == trackId })
            } else {
                pl
            }
        }
        saveToDisk()
    }

    private fun extractTrackFromUri(
        uri: Uri,
        fallbackTitle: String,
        isDownloaded: Boolean,
    ): LocalTrack {
        val id = "trk_${UUID.randomUUID()}"
        var title = fallbackTitle.trim().ifBlank { "Untitled Track" }
        var artist = "Unknown Artist"
        var album = ""
        var durationMs = 0L
        var artPath = ""

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.trim()?.takeIf { it.isNotBlank() }?.let { artist = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.trim()?.takeIf { it.isNotBlank() }?.let { album = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { durationMs = it.coerceAtLeast(0L) }

            val artBytes = retriever.embeddedPicture
            if (artBytes != null && artBytes.isNotEmpty()) {
                artPath = saveArtworkBytes(id, artBytes)
            }
        } catch (_: Exception) {
            // Keep graceful filename-based fallback metadata
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Ignore release errors
            }
        }

        return LocalTrack(
            id = id,
            title = title,
            artist = artist,
            album = album,
            uriString = uri.toString(),
            artworkPath = artPath,
            durationMs = durationMs,
            isDownloaded = isDownloaded,
            isWebBookmark = false,
        )
    }

    private fun saveArtworkBytes(trackId: String, bytes: ByteArray): String {
        return try {
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
            val maxDim = 512
            val scaled = if (bitmap.width > maxDim || bitmap.height > maxDim) {
                val ratio = minOf(maxDim.toFloat() / bitmap.width, maxDim.toFloat() / bitmap.height)
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * ratio).toInt().coerceAtLeast(1),
                    (bitmap.height * ratio).toInt().coerceAtLeast(1),
                    true,
                ).also { if (it !== bitmap) bitmap.recycle() }
            } else {
                bitmap
            }
            val outFile = File(artworkDir, "$trackId.jpg")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, fos)
            }
            scaled.recycle()
            outFile.absolutePath
        } catch (_: Exception) {
            ""
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        var cursor: Cursor? = null
        return try {
            cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            cursor?.close()
        }
    }

    private fun ensureFavoritesExists(list: List<Playlist>): List<Playlist> {
        return if (list.any { it.isFavorites }) {
            list
        } else {
            listOf(
                Playlist(
                    id = FAVORITES_ID,
                    name = context.getString(R.string.playlist_favorites),
                    trackIds = emptyList(),
                    isFavorites = true,
                ),
            ) + list
        }
    }

    private fun loadFromDisk() {
        if (!libraryFile.exists()) {
            _playlists.value = ensureFavoritesExists(emptyList())
            return
        }
        try {
            val root = JSONObject(libraryFile.readText())
            val trackList = mutableListOf<LocalTrack>()
            val tracksArray = root.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until tracksArray.length()) {
                val obj = tracksArray.optJSONObject(i) ?: continue
                trackList.add(
                    LocalTrack(
                        id = obj.optString("id"),
                        title = obj.optString("title", "Untitled Track"),
                        artist = obj.optString("artist", "Unknown Artist"),
                        album = obj.optString("album", ""),
                        uriString = obj.optString("uriString", ""),
                        artworkPath = obj.optString("artworkPath", ""),
                        durationMs = obj.optLong("durationMs", 0L),
                        addedAtMs = obj.optLong("addedAtMs", 0L),
                        isDownloaded = obj.optBoolean("isDownloaded", false),
                        isWebBookmark = obj.optBoolean("isWebBookmark", false),
                    ),
                )
            }

            val playlistList = mutableListOf<Playlist>()
            val playlistsArray = root.optJSONArray("playlists") ?: JSONArray()
            for (i in 0 until playlistsArray.length()) {
                val obj = playlistsArray.optJSONObject(i) ?: continue
                val idsArray = obj.optJSONArray("trackIds") ?: JSONArray()
                val ids = mutableListOf<String>()
                for (j in 0 until idsArray.length()) {
                    idsArray.optString(j).takeIf { it.isNotBlank() }?.let { ids.add(it) }
                }
                playlistList.add(
                    Playlist(
                        id = obj.optString("id"),
                        name = obj.optString("name", "Playlist"),
                        trackIds = ids,
                        isFavorites = obj.optBoolean("isFavorites", false),
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                    ),
                )
            }

            _tracks.value = trackList
            _playlists.value = ensureFavoritesExists(playlistList)
        } catch (_: Exception) {
            _playlists.value = ensureFavoritesExists(emptyList())
        }
    }

    private fun saveToDisk() {
        try {
            val root = JSONObject()
            val tracksArray = JSONArray()
            for (t in _tracks.value) {
                tracksArray.put(
                    JSONObject().apply {
                        put("id", t.id)
                        put("title", t.title)
                        put("artist", t.artist)
                        put("album", t.album)
                        put("uriString", t.uriString)
                        put("artworkPath", t.artworkPath)
                        put("durationMs", t.durationMs)
                        put("addedAtMs", t.addedAtMs)
                        put("isDownloaded", t.isDownloaded)
                        put("isWebBookmark", t.isWebBookmark)
                    },
                )
            }
            root.put("tracks", tracksArray)

            val playlistsArray = JSONArray()
            for (p in _playlists.value) {
                playlistsArray.put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("name", p.name)
                        put("isFavorites", p.isFavorites)
                        put("createdAtMs", p.createdAtMs)
                        val idsArray = JSONArray()
                        p.trackIds.forEach { idsArray.put(it) }
                        put("trackIds", idsArray)
                    },
                )
            }
            root.put("playlists", playlistsArray)

            libraryFile.writeText(root.toString())
        } catch (_: Exception) {
            // Keep running safely if disk write temporarily fails
        }
    }

    companion object {
        const val FAVORITES_ID = "favorites_builtin"

        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "webm")

        fun isAudioFileName(fileName: String): Boolean {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in AUDIO_EXTENSIONS
        }

        fun isAudioDownload(fileName: String?, mimeType: String?): Boolean {
            if (!mimeType.isNullOrBlank() && mimeType.lowercase(Locale.ROOT).startsWith("audio/")) {
                return true
            }
            return !fileName.isNullOrBlank() && isAudioFileName(fileName)
        }
    }
}
