package com.example

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

/**
 * Local-only persistent store for downloaded/imported offline audio tracks and playlists.
 * Uses Android's Storage Access Framework (zero broad storage permissions), the app's
 * own external Music directory, and MediaStore (API 29+) so downloaded songs are saved
 * visibly to device storage (Music/StreamHub) AND play offline inside StreamHub.
 */
class LocalMusicRepository(private val context: Context) {

    private val libraryFile = File(context.filesDir, "streamhub_library.json")
    private val artworkDir = File(context.filesDir, "album_art").apply { mkdirs() }
    private val scanPrefs = context.getSharedPreferences(SCAN_PREFS_NAME, Context.MODE_PRIVATE)
    private val libraryLock = Any()

    private val _tracks = MutableStateFlow<List<LocalTrack>>(emptyList())
    val tracks: StateFlow<List<LocalTrack>> = _tracks.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    private val _linkedFolders = MutableStateFlow<List<LinkedMusicFolder>>(emptyList())
    val linkedFolders: StateFlow<List<LinkedMusicFolder>> = _linkedFolders.asStateFlow()

    init {
        loadFromDisk()
        refreshLinkedFolders()
    }

    /**
     * Copies a completed temp audio file (e.g. from blob:/data: JS download) into both
     * app-scoped Music storage (guaranteed offline playback) and public Music/StreamHub
     * via MediaStore on Android 10+ (zero permissions required).
     */
    suspend fun saveTempAudioToStorage(
        tempFile: File,
        requestedFileName: String,
        mimeType: String?,
        titleHint: String = "",
        artistHint: String = "",
        albumHint: String = "",
    ): LocalTrack? = withContext(Dispatchers.IO) {
        if (!tempFile.exists() || tempFile.length() <= 0L || looksLikeTextErrorPage(tempFile) ||
            looksLikeEncryptedMp4(tempFile) || !hasPlayableAudioTrack(tempFile)
        ) {
            Log.w(
                "LocalMusicRepository",
                "Rejected downloaded file name=$requestedFileName size=${tempFile.length()} " +
                    "textErr=${tempFile.exists() && looksLikeTextErrorPage(tempFile)} " +
                    "enc=${tempFile.exists() && looksLikeEncryptedMp4(tempFile)}",
            )
            tempFile.delete()
            return@withContext null
        }

        val musicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            ?: File(context.filesDir, "music")
        musicDir.mkdirs()

        val detectedExt = detectAudioExtensionFromMagicBytes(tempFile)
        val ext = detectedExt ?: guessAudioExtension(requestedFileName, mimeType)
        val baseName = if (detectedExt != null && requestedFileName.contains('.')) {
            "${requestedFileName.substringBeforeLast('.')}.$detectedExt"
        } else {
            requestedFileName
        }
        val safeName = sanitizeFileName(baseName, ext)
        var targetFile = File(musicDir, safeName)
        if (targetFile.exists()) {
            val stem = targetFile.nameWithoutExtension
            targetFile = File(musicDir, "${stem}_${System.currentTimeMillis() % 100000}.$ext")
        }

        try {
            tempFile.copyTo(targetFile, overwrite = true)
        } catch (_: Exception) {
            return@withContext null
        } finally {
            tempFile.delete()
        }

        // Also publish to user-visible Music/StreamHub folder on device storage
        mirrorFileToPublicStorage(targetFile, mimeType ?: mimeForExtension(ext))

        val uri = Uri.fromFile(targetFile)
        val extracted = extractTrackFromUri(
            uri = uri,
            fallbackTitle = titleHint.ifBlank { targetFile.nameWithoutExtension },
            isDownloaded = true,
        )
        val finalTrack = extracted.copy(
            title = if (extracted.title == targetFile.nameWithoutExtension && titleHint.isNotBlank()) {
                titleHint.trim()
            } else {
                extracted.title
            },
            artist = if (extracted.artist == "Unknown Artist" && artistHint.isNotBlank()) {
                artistHint.trim()
            } else {
                extracted.artist
            },
            album = extracted.album.ifBlank { albumHint.trim() },
        )

        synchronized(libraryLock) {
            val current = _tracks.value.filterNot { it.uriString == finalTrack.uriString }
            _tracks.value = listOf(finalTrack) + current
            saveToDiskLocked()
        }
        finalTrack
    }

    /**
     * Mirrors a downloaded audio file into public Music/StreamHub via MediaStore (API 29+,
     * zero storage permissions) or MediaScannerConnection on older devices.
     */
    fun mirrorFileToPublicStorage(file: File, mimeType: String?) {
        if (!file.exists() || file.length() <= 0L) return
        val resolvedMime = mimeType?.takeIf { it.startsWith("audio/") }
            ?: mimeForExtension(file.extension.lowercase(Locale.ROOT))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Audio.Media.MIME_TYPE, resolvedMime)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/StreamHub")
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val itemUri = resolver.insert(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    values,
                ) ?: return

                resolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(file).use { input ->
                        input.copyTo(out)
                    }
                }

                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
            } catch (_: Exception) {
                // App-scoped file remains safely playable offline inside StreamHub
            }
        } else {
            val scanPaths = mutableListOf(file.absolutePath)
            val hasWritePermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasWritePermission) {
                try {
                    val publicDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                        "StreamHub",
                    )
                    if (publicDir.exists() || publicDir.mkdirs()) {
                        var publicFile = File(publicDir, file.name)
                        if (publicFile.exists()) {
                            val ext = file.extension.ifBlank { "mp3" }
                            publicFile = File(
                                publicDir,
                                "${file.nameWithoutExtension}_${System.currentTimeMillis() % 100000}.$ext",
                            )
                        }
                        file.copyTo(publicFile, overwrite = false)
                        scanPaths.add(publicFile.absolutePath)
                    }
                } catch (_: Exception) {
                    // App-scoped file remains safely playable offline inside StreamHub
                }
            }
            try {
                MediaScannerConnection.scanFile(
                    context,
                    scanPaths.toTypedArray(),
                    Array(scanPaths.size) { resolvedMime },
                    null,
                )
            } catch (_: Exception) {
                // Ignore scanner errors on legacy devices
            }
        }
    }

    /**
     * Returns persisted SAF folder tree URIs that still have valid read permissions.
     */
    fun getLinkedScanFolderUris(): List<Uri> {
        val saved = scanPrefs.getStringSet(KEY_LINKED_SCAN_FOLDERS, emptySet()).orEmpty()
        if (saved.isEmpty()) {
            _linkedFolders.value = emptyList()
            return emptyList()
        }
        val granted = try {
            context.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
        val valid = saved.filter { it in granted }
        if (valid.size != saved.size) {
            scanPrefs.edit().putStringSet(KEY_LINKED_SCAN_FOLDERS, valid.toSet()).apply()
        }
        val uris = valid.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
        _linkedFolders.value = uris
            .map { uri -> LinkedMusicFolder(uriString = uri.toString(), displayName = formatFolderDisplayName(uri)) }
            .sortedBy { it.displayName.lowercase(Locale.ROOT) }
        return uris
    }

    private fun refreshLinkedFolders() {
        getLinkedScanFolderUris()
    }

    private fun formatFolderDisplayName(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        if (docId.contains(':')) {
            val volume = docId.substringBefore(':').trim()
            val relPath = docId.substringAfter(':').trim().trim('/')
            val prettyPath = if (relPath.isBlank()) {
                if (volume.equals("primary", ignoreCase = true)) "Internal Storage" else "SD Card ($volume)"
            } else {
                relPath.replace("/", " / ")
            }
            return if (volume.equals("primary", ignoreCase = true) || relPath.isBlank()) {
                prettyPath
            } else {
                "SD Card • $prettyPath"
            }
        }
        return treeUri.lastPathSegment
            ?.substringAfterLast(':')
            ?.replace('/', ' ')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Music Folder"
    }

    fun hasLinkedScanFolders(): Boolean = getLinkedScanFolderUris().isNotEmpty()

    /**
     * Persists read permission for a user-selected SAF folder (e.g., Download or Music)
     * and immediately scans it for audio files.
     */
    suspend fun addScanFolderUri(treeUri: Uri): Int = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Still attempt to scan using the temporary grant from the picker
        }
        val updated = scanPrefs.getStringSet(KEY_LINKED_SCAN_FOLDERS, emptySet())
            .orEmpty()
            .toMutableSet()
        updated.add(treeUri.toString())
        scanPrefs.edit().putStringSet(KEY_LINKED_SCAN_FOLDERS, updated).apply()
        refreshLinkedFolders()
        scanDownloadedMusic(extraTreeUris = listOf(treeUri))
    }

    /**
     * Removes a linked scan folder and releases its persisted read permission.
     * Already-imported tracks remain safely in the user's offline library list.
     */
    suspend fun removeScanFolderUri(uriString: String) = withContext(Dispatchers.IO) {
        val updated = scanPrefs.getStringSet(KEY_LINKED_SCAN_FOLDERS, emptySet())
            .orEmpty()
            .toMutableSet()
        if (updated.remove(uriString)) {
            scanPrefs.edit().putStringSet(KEY_LINKED_SCAN_FOLDERS, updated).apply()
        }
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriString),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        refreshLinkedFolders()
    }

    /**
     * Scans all zero-permission accessible audio sources:
     * 1. App-scoped Music / Downloads directories (plus internal fallback dir)
     * 2. Legacy readable public Music / Download directories (API 24–28 if permitted)
     * 3. MediaStore app-owned downloads (API 29+, zero permissions)
     * 4. All user-linked SAF folders (e.g., Download/, Music/) recursively
     *
     * Deduplicates by URI and normalized (fileName, fileSize) so the same song
     * never appears twice.
     */
    suspend fun scanDownloadedMusic(extraTreeUris: List<Uri> = emptyList()): Int = withContext(Dispatchers.IO) {
        val currentSnapshot = synchronized(libraryLock) { _tracks.value.toList() }
        val knownUris = currentSnapshot.map { it.uriString }.toMutableSet()
        val knownFileKeys = mutableSetOf<String>()

        for (track in currentSnapshot) {
            if (track.uriString.startsWith("file://")) {
                val path = Uri.parse(track.uriString).path
                val file = path?.let { File(it) }
                if (file != null && file.exists() && file.length() > 0L) {
                    knownFileKeys.add(fileDedupKey(file.name, file.length()))
                }
            }
        }

        val discovered = mutableListOf<LocalTrack>()

        // 1. App-scoped private download folders
        val fileDirs = mutableListOf<File>()
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let { fileDirs.add(it) }
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { fileDirs.add(it) }
        fileDirs.add(File(context.filesDir, "music"))

        // 2. Public Music / Downloads folders when directly readable (e.g. Android 7–9 with storage grant)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val hasLegacyRead = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasLegacyRead) {
                runCatching {
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                }.getOrNull()?.let { fileDirs.add(it) }
                runCatching {
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                }.getOrNull()?.let { fileDirs.add(it) }
            }
        }

        val candidateFiles = mutableListOf<File>()
        for (dir in fileDirs.distinctBy { it.absolutePath }) {
            collectAudioFilesRecursively(dir, maxDepth = 3, out = candidateFiles)
        }
        val uniqueFiles = candidateFiles
            .distinctBy { it.absolutePath }
            .sortedByDescending { it.lastModified() }

        for (file in uniqueFiles) {
            if (discovered.size >= MAX_SCAN_TRACKS_PER_PASS) break
            val uri = Uri.fromFile(file)
            val uriString = uri.toString()
            if (uriString in knownUris) continue
            val dedupKey = fileDedupKey(file.name, file.length())
            if (dedupKey in knownFileKeys) continue
            if (looksLikeTextErrorPage(file) || !hasPlayableAudioTrack(file)) continue

            val track = extractTrackFromUri(
                uri = uri,
                fallbackTitle = file.nameWithoutExtension,
                isDownloaded = true,
            )
            discovered.add(track)
            knownUris.add(uriString)
            knownFileKeys.add(dedupKey)
        }

        // 3. MediaStore audio entries visible with zero permissions (app-owned Music/StreamHub on API 29+)
        if (discovered.size < MAX_SCAN_TRACKS_PER_PASS) {
            scanMediaStoreAudio(knownUris, knownFileKeys, discovered)
        }

        // 4. User-linked SAF folders (e.g., primary:Download, primary:Music, SD card folders)
        val treeUris = (getLinkedScanFolderUris() + extraTreeUris).distinctBy { it.toString() }
        for (treeUri in treeUris) {
            if (discovered.size >= MAX_SCAN_TRACKS_PER_PASS) break
            scanSafTreeRecursively(treeUri, knownUris, knownFileKeys, discovered)
        }

        synchronized(libraryLock) {
            val currentList = _tracks.value.toMutableList()
            val liveUris = currentList.map { it.uriString }.toMutableSet()
            var addedCount = 0

            for (track in discovered) {
                if (track.uriString in liveUris) continue
                currentList.add(0, track)
                liveUris.add(track.uriString)
                addedCount++
            }

            // Prune deleted/invalid downloaded files AND previously scanned system ringtones / demo clips
            val pruned = currentList.filter { track ->
                val keep = when {
                    track.isWebBookmark -> true
                    isSystemRingOrDemoTrack(track) -> false
                    track.isDownloaded && track.uriString.startsWith("file://") -> {
                        val path = Uri.parse(track.uriString).path
                        val file = path?.let { File(it) }
                        file != null && file.exists() && file.length() > 0L &&
                            !looksLikeTextErrorPage(file) && hasPlayableAudioTrack(file)
                    }
                    else -> true
                }
                if (!keep && track.artworkPath.isNotBlank()) {
                    deleteOwnedArtwork(track.artworkPath)
                }
                keep
            }

            if (addedCount > 0 || pruned.size != _tracks.value.size) {
                _tracks.value = pruned
                saveToDiskLocked()
            }
            addedCount
        }
    }

    private fun deleteOwnedArtwork(artworkPath: String) {
        runCatching {
            val artFile = File(artworkPath)
            if (artFile.exists() && artFile.parentFile?.absolutePath == artworkDir.absolutePath) {
                artFile.delete()
            }
        }
    }

    private fun hasExcludedAudioPath(rawPath: String): Boolean {
        val decoded = runCatching { Uri.decode(rawPath) }.getOrDefault(rawPath)
            .lowercase(Locale.ROOT)
        return decoded.contains("/ringtones/") ||
            decoded.contains("/notifications/") ||
            decoded.contains("/alarms/") ||
            decoded.contains(":ringtones") ||
            decoded.contains(":notifications") ||
            decoded.contains(":alarms") ||
            decoded.contains("/system/media/")
    }

    private fun isSystemRingOrDemoTrack(track: LocalTrack): Boolean {
        if (hasExcludedAudioPath(track.uriString)) return true

        if (track.isDownloaded && track.uriString.startsWith("content://media/")) {
            if (track.durationMs in 1L until MIN_MUSIC_DURATION_MS) return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return try {
                    val uri = Uri.parse(track.uriString)
                    val projection = arrayOf(
                        MediaStore.Audio.Media.IS_MUSIC,
                        MediaStore.Audio.Media.IS_RINGTONE,
                        MediaStore.Audio.Media.IS_NOTIFICATION,
                        MediaStore.Audio.Media.IS_ALARM,
                        MediaStore.Audio.Media.DURATION,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                    )
                    context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                        if (!cursor.moveToFirst()) return false
                        val isMusic = cursor.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                            .let { if (it >= 0) cursor.getInt(it) else 0 }
                        val isRingtone = cursor.getColumnIndex(MediaStore.Audio.Media.IS_RINGTONE)
                            .let { if (it >= 0) cursor.getInt(it) else 0 }
                        val isNotification = cursor.getColumnIndex(MediaStore.Audio.Media.IS_NOTIFICATION)
                            .let { if (it >= 0) cursor.getInt(it) else 0 }
                        val isAlarm = cursor.getColumnIndex(MediaStore.Audio.Media.IS_ALARM)
                            .let { if (it >= 0) cursor.getInt(it) else 0 }
                        val duration = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                            .let { if (it >= 0) cursor.getLong(it) else 0L }
                        val relPath = cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                            .let { if (it >= 0) cursor.getString(it).orEmpty() else "" }

                        val isNonMusicType = isMusic == 0 || isRingtone != 0 || isNotification != 0 || isAlarm != 0
                        val isTooShort = duration in 1L until MIN_MUSIC_DURATION_MS
                        val isNotStreamHubFolder = !relPath.contains("StreamHub", ignoreCase = true)
                        isNonMusicType || isTooShort || isNotStreamHubFolder || hasExcludedAudioPath(relPath)
                    } ?: false
                } catch (_: Exception) {
                    false
                }
            }
        }
        return false
    }

    private fun collectAudioFilesRecursively(
        dir: File,
        maxDepth: Int,
        out: MutableList<File>,
    ) {
        if (maxDepth < 0 || out.size >= MAX_SCAN_TRACKS_PER_PASS) return
        val children = try {
            dir.listFiles()
        } catch (_: Exception) {
            null
        } ?: return

        for (child in children) {
            if (out.size >= MAX_SCAN_TRACKS_PER_PASS) break
            val name = child.name
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                if (name.lowercase(Locale.ROOT) in EXCLUDED_FOLDER_NAMES) continue
                collectAudioFilesRecursively(child, maxDepth - 1, out)
            } else if (child.isFile && isAudioFileName(name) && child.length() > 0L) {
                if (!hasExcludedAudioPath(child.absolutePath)) {
                    out.add(child)
                }
            }
        }
    }

    private fun scanMediaStoreAudio(
        knownUris: MutableSet<String>,
        knownFileKeys: MutableSet<String>,
        out: MutableList<LocalTrack>,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.RELATIVE_PATH,
        )
        // Only pull full-length music files saved in StreamHub folders (never system ringtones/notifications/alarms)
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} = 1" +
            " AND ${MediaStore.Audio.Media.IS_RINGTONE} = 0" +
            " AND ${MediaStore.Audio.Media.IS_NOTIFICATION} = 0" +
            " AND ${MediaStore.Audio.Media.IS_ALARM} = 0" +
            " AND ${MediaStore.Audio.Media.DURATION} >= ?" +
            " AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf(MIN_MUSIC_DURATION_MS.toString(), "%StreamHub%")
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        try {
            context.contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleIdx = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val mimeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val relPathIdx = cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)

                while (cursor.moveToNext() && out.size < MAX_SCAN_TRACKS_PER_PASS) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    val relPath = if (relPathIdx >= 0) cursor.getString(relPathIdx).orEmpty() else ""
                    if (size <= 0L || !isAudioDownload(displayName, mime)) continue
                    if (hasExcludedAudioPath(relPath)) continue

                    val itemUri = Uri.withAppendedPath(collection, id.toString())
                    val uriString = itemUri.toString()
                    if (uriString in knownUris) continue
                    val dedupKey = fileDedupKey(displayName, size)
                    if (dedupKey in knownFileKeys) continue

                    val rawTitle = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else ""
                    val rawArtist = if (artistIdx >= 0) cursor.getString(artistIdx).orEmpty() else ""
                    val rawAlbum = if (albumIdx >= 0) cursor.getString(albumIdx).orEmpty() else ""
                    val durationMs = if (durIdx >= 0) cursor.getLong(durIdx).coerceAtLeast(0L) else 0L
                    if (durationMs in 1L until MIN_MUSIC_DURATION_MS) continue
                    val fallbackTitle = displayName.substringBeforeLast('.').ifBlank { "Audio Track" }

                    out.add(
                        LocalTrack(
                            id = "trk_${UUID.randomUUID()}",
                            title = rawTitle.trim().ifBlank { fallbackTitle },
                            artist = rawArtist.trim().takeUnless {
                                it.isBlank() || it.equals("<unknown>", ignoreCase = true)
                            } ?: "Unknown Artist",
                            album = rawAlbum.trim().takeUnless {
                                it.equals("<unknown>", ignoreCase = true)
                            }.orEmpty(),
                            uriString = uriString,
                            artworkPath = "",
                            durationMs = durationMs,
                            isDownloaded = true,
                            isWebBookmark = false,
                        ),
                    )
                    knownUris.add(uriString)
                    knownFileKeys.add(dedupKey)
                }
            }
        } catch (e: Exception) {
            Log.w("LocalMusicRepository", "MediaStore scan failed: ${e.message}")
        }
    }

    private fun scanSafTreeRecursively(
        treeUri: Uri,
        knownUris: MutableSet<String>,
        knownFileKeys: MutableSet<String>,
        out: MutableList<LocalTrack>,
    ) {
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            return
        }
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(rootDocId to 0)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        while (queue.isNotEmpty() && out.size < MAX_SCAN_TRACKS_PER_PASS) {
            val (parentId, depth) = queue.removeFirst()
            val childrenUri = try {
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            } catch (_: Exception) {
                continue
            }

            try {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                    while (cursor.moveToNext() && out.size < MAX_SCAN_TRACKS_PER_PASS) {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) ?: continue else continue
                        val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        if (displayName.startsWith(".")) continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (depth < MAX_SAF_SCAN_DEPTH && displayName.lowercase(Locale.ROOT) !in EXCLUDED_FOLDER_NAMES) {
                                queue.add(docId to (depth + 1))
                            }
                            continue
                        }

                        if (!isAudioDownload(displayName, mime)) continue
                        if (hasExcludedAudioPath(docId)) continue
                        val hasSize = sizeIdx >= 0 && !cursor.isNull(sizeIdx)
                        if (hasSize && size <= 0L) continue

                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val uriString = docUri.toString()
                        if (uriString in knownUris) continue
                        val dedupKey = if (hasSize) fileDedupKey(displayName, size) else null
                        if (dedupKey != null && dedupKey in knownFileKeys) continue

                        val fallbackTitle = displayName.substringBeforeLast('.').ifBlank { "Audio Track" }
                        val track = extractTrackFromUri(
                            uri = docUri,
                            fallbackTitle = fallbackTitle,
                            isDownloaded = false,
                        )
                        // Skip short ringtones, notification chimes, and sound effects (< 15s)
                        if (track.durationMs in 1L until MIN_MUSIC_DURATION_MS) {
                            if (track.artworkPath.isNotBlank()) deleteOwnedArtwork(track.artworkPath)
                            continue
                        }
                        out.add(track)
                        knownUris.add(uriString)
                        if (dedupKey != null) knownFileKeys.add(dedupKey)
                    }
                }
            } catch (e: Exception) {
                Log.w("LocalMusicRepository", "SAF folder scan skipped ($parentId): ${e.message}")
            }
        }
    }

    private fun fileDedupKey(fileName: String, sizeBytes: Long): String {
        return "${fileName.trim().lowercase(Locale.ROOT)}::$sizeBytes"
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

        synchronized(libraryLock) {
            _tracks.value = _tracks.value.filterNot { it.id == trackId }
            _playlists.value = _playlists.value.map { pl ->
                pl.copy(trackIds = pl.trackIds.filterNot { it == trackId })
            }
            saveToDiskLocked()
        }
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
        synchronized(libraryLock) {
            val existing = findMatchingWebBookmarkLocked(cleanTitle, cleanArtist)
            val track = existing ?: LocalTrack(
                id = "web_${UUID.randomUUID()}",
                title = cleanTitle,
                artist = cleanArtist,
                album = album.trim(),
                uriString = url.ifBlank { WebUrlConfig.currentUrl(AppTab.MUSIC) },
                isDownloaded = false,
                isWebBookmark = true,
            ).also { created ->
                _tracks.value = listOf(created) + _tracks.value
            }

            _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
                val isTarget = pl.id == playlistId || (playlistId == FAVORITES_ID && pl.isFavorites)
                if (isTarget && track.id !in pl.trackIds) {
                    pl.copy(trackIds = listOf(track.id) + pl.trackIds)
                } else {
                    pl
                }
            }
            saveToDiskLocked()
            track
        }
    }

    suspend fun toggleWebTrackFavorite(
        title: String,
        artist: String,
        album: String,
        url: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return@withContext false
        val cleanArtist = artist.trim().ifBlank { "StreamHub Music" }
        synchronized(libraryLock) {
            val existing = findMatchingWebBookmarkLocked(cleanTitle, cleanArtist)
            val favPlaylist = ensureFavoritesExists(_playlists.value).firstOrNull { it.isFavorites }
            if (existing != null && favPlaylist != null && existing.id in favPlaylist.trackIds) {
                _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
                    if (pl.isFavorites) pl.copy(trackIds = pl.trackIds.filterNot { it == existing.id }) else pl
                }
                saveToDiskLocked()
                false
            } else {
                val track = existing ?: LocalTrack(
                    id = "web_${UUID.randomUUID()}",
                    title = cleanTitle,
                    artist = cleanArtist,
                    album = album.trim(),
                    uriString = url.ifBlank { WebUrlConfig.currentUrl(AppTab.MUSIC) },
                    isDownloaded = false,
                    isWebBookmark = true,
                ).also { created ->
                    _tracks.value = listOf(created) + _tracks.value
                }
                _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
                    if (pl.isFavorites && track.id !in pl.trackIds) {
                        pl.copy(trackIds = listOf(track.id) + pl.trackIds)
                    } else {
                        pl
                    }
                }
                saveToDiskLocked()
                true
            }
        }
    }

    suspend fun removeWebTrackFromFavorites(
        title: String,
        artist: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return@withContext false
        val cleanArtist = artist.trim().ifBlank { "StreamHub Music" }
        synchronized(libraryLock) {
            val existing = findMatchingWebBookmarkLocked(cleanTitle, cleanArtist) ?: return@synchronized false
            var removed = false
            _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
                if (pl.isFavorites && existing.id in pl.trackIds) {
                    removed = true
                    pl.copy(trackIds = pl.trackIds.filterNot { it == existing.id })
                } else {
                    pl
                }
            }
            if (removed) saveToDiskLocked()
            removed
        }
    }

    /**
     * Adds a web song into an existing playlist matching [playlistName] (or creates the playlist
     * automatically if it doesn't exist yet), mapping "Favorite Songs"/"Favorites" to the pinned
     * built-in Favorites playlist.
     */
    suspend fun addWebTrackToNamedPlaylist(
        playlistName: String,
        title: String,
        artist: String,
        album: String,
        url: String,
    ): Pair<Playlist, LocalTrack>? = withContext(Dispatchers.IO) {
        val cleanPlaylistName = playlistName.trim().take(80)
        val cleanTitle = title.trim()
        if (cleanPlaylistName.isBlank() || cleanTitle.isBlank()) return@withContext null

        val cleanArtist = artist.trim().ifBlank { "StreamHub Music" }
        val lowerName = cleanPlaylistName.lowercase(Locale.ROOT)
        val isFavAlias = lowerName == "favorites" ||
            lowerName == "favourites" ||
            lowerName == "favorite songs" ||
            lowerName == "favourite songs" ||
            lowerName == context.getString(R.string.playlist_favorites).lowercase(Locale.ROOT)

        synchronized(libraryLock) {
            val basePlaylists = ensureFavoritesExists(_playlists.value).toMutableList()
            val targetIdx = if (isFavAlias) {
                basePlaylists.indexOfFirst { it.isFavorites }
            } else {
                basePlaylists.indexOfFirst { !it.isFavorites && it.name.equals(cleanPlaylistName, ignoreCase = true) }
            }

            val existingTrack = findMatchingWebBookmarkLocked(cleanTitle, cleanArtist)
            val track = existingTrack ?: LocalTrack(
                id = "web_${UUID.randomUUID()}",
                title = cleanTitle,
                artist = cleanArtist,
                album = album.trim(),
                uriString = url.ifBlank { WebUrlConfig.currentUrl(AppTab.MUSIC) },
                isDownloaded = false,
                isWebBookmark = true,
            ).also { created ->
                _tracks.value = listOf(created) + _tracks.value
            }

            val updatedPlaylist = if (targetIdx >= 0) {
                val existingPl = basePlaylists[targetIdx]
                val nextIds = if (track.id in existingPl.trackIds) {
                    existingPl.trackIds
                } else {
                    listOf(track.id) + existingPl.trackIds
                }
                existingPl.copy(trackIds = nextIds).also { basePlaylists[targetIdx] = it }
            } else {
                Playlist(
                    id = "pl_${UUID.randomUUID()}",
                    name = cleanPlaylistName,
                    trackIds = listOf(track.id),
                    isFavorites = false,
                ).also { basePlaylists.add(it) }
            }

            _playlists.value = basePlaylists
            saveToDiskLocked()
            updatedPlaylist to track
        }
    }

    /**
     * Merges playlists discovered from the Music website sidebar into the native Playlists tab
     * without removing existing local playlists or previously saved songs. Also caches HTTPS
     * playlist thumbnails locally for offline display.
     */
    suspend fun syncSitePlaylists(remote: List<SitePlaylistInfo>): Int = withContext(Dispatchers.IO) {
        if (remote.isEmpty()) return@withContext 0
        var newOrUpdatedCount = 0
        val artFetchTargets = mutableListOf<Pair<String, String>>() // playlistId -> artworkUrl

        synchronized(libraryLock) {
            val basePlaylists = ensureFavoritesExists(_playlists.value).toMutableList()
            val favNameLower = context.getString(R.string.playlist_favorites).lowercase(Locale.ROOT)
            var dirty = false

            for (info in remote) {
                val cleanName = info.name.trim().take(80)
                if (cleanName.isBlank()) continue
                val cleanUrl = info.url.trim().takeIf { it.startsWith("https://", ignoreCase = true) }.orEmpty()
                val cleanArtUrl = info.artworkUrl.trim().takeIf {
                    it.startsWith("https://", ignoreCase = true) || it.startsWith("data:image/", ignoreCase = true)
                }.orEmpty()
                val lower = cleanName.lowercase(Locale.ROOT)
                val isFav = info.isFavorites ||
                    lower == "favorites" ||
                    lower == "favourites" ||
                    lower == "favorite songs" ||
                    lower == "favourite songs" ||
                    lower == favNameLower

                val targetIdx = if (isFav) {
                    basePlaylists.indexOfFirst { it.isFavorites }
                } else {
                    basePlaylists.indexOfFirst {
                        !it.isFavorites && (
                            (cleanUrl.isNotBlank() && it.sourceUrl == cleanUrl) ||
                                it.name.equals(cleanName, ignoreCase = true)
                            )
                    }
                }

                if (targetIdx >= 0) {
                    val existing = basePlaylists[targetIdx]
                    val nextSource = cleanUrl.ifBlank { existing.sourceUrl }
                    val nextArtUrl = cleanArtUrl.ifBlank { existing.artworkUrl }
                    val updated = existing.copy(
                        isSitePlaylist = if (existing.isFavorites) existing.isSitePlaylist else true,
                        sourceUrl = nextSource,
                        artworkUrl = nextArtUrl,
                    )
                    if (updated != existing) {
                        basePlaylists[targetIdx] = updated
                        dirty = true
                        newOrUpdatedCount++
                    }
                    if (!existing.isFavorites && nextArtUrl.isNotBlank() &&
                        (existing.artworkPath.isBlank() || !File(existing.artworkPath).exists() || nextArtUrl != existing.artworkUrl)
                    ) {
                        artFetchTargets.add(existing.id to nextArtUrl)
                    }
                } else if (!isFav) {
                    val newId = "site_${UUID.randomUUID()}"
                    basePlaylists.add(
                        Playlist(
                            id = newId,
                            name = cleanName,
                            trackIds = emptyList(),
                            isFavorites = false,
                            isSitePlaylist = true,
                            sourceUrl = cleanUrl,
                            artworkUrl = cleanArtUrl,
                        ),
                    )
                    if (cleanArtUrl.isNotBlank()) {
                        artFetchTargets.add(newId to cleanArtUrl)
                    }
                    dirty = true
                    newOrUpdatedCount++
                }
            }

            if (dirty) {
                _playlists.value = basePlaylists
                saveToDiskLocked()
            }
        }

        // Cache playlist thumbnails safely off the lock so artwork displays cleanly even offline
        for ((playlistId, artUrl) in artFetchTargets) {
            val savedPath = downloadOrDecodePlaylistArtwork(playlistId, artUrl) ?: continue
            synchronized(libraryLock) {
                val updated = _playlists.value.map { pl ->
                    if (pl.id == playlistId) pl.copy(artworkPath = savedPath) else pl
                }
                _playlists.value = updated
                saveToDiskLocked()
            }
        }

        newOrUpdatedCount
    }

    /**
     * Merges tracks scraped from an opened Music-site playlist page into the matching native playlist.
     */
    suspend fun syncSitePlaylistTracks(
        playlistName: String,
        sourceUrl: String,
        tracks: List<SiteTrackInfo>,
    ): Int = withContext(Dispatchers.IO) {
        val cleanName = playlistName.trim().take(80)
        val cleanUrl = sourceUrl.trim().takeIf { it.startsWith("https://", ignoreCase = true) }.orEmpty()
        if ((cleanName.isBlank() && cleanUrl.isBlank()) || tracks.isEmpty()) return@withContext 0

        synchronized(libraryLock) {
            val basePlaylists = ensureFavoritesExists(_playlists.value).toMutableList()
            val lower = cleanName.lowercase(Locale.ROOT)
            val favNameLower = context.getString(R.string.playlist_favorites).lowercase(Locale.ROOT)
            val isFavAlias = lower == "favorites" ||
                lower == "favourites" ||
                lower == "favorite songs" ||
                lower == "favourite songs" ||
                lower == favNameLower

            var targetIdx = if (isFavAlias) {
                basePlaylists.indexOfFirst { it.isFavorites }
            } else {
                basePlaylists.indexOfFirst {
                    !it.isFavorites && (
                        (cleanUrl.isNotBlank() && it.sourceUrl == cleanUrl) ||
                            (cleanName.isNotBlank() && it.name.equals(cleanName, ignoreCase = true))
                        )
                }
            }

            if (targetIdx < 0 && cleanName.isNotBlank()) {
                val created = Playlist(
                    id = "site_${UUID.randomUUID()}",
                    name = cleanName,
                    trackIds = emptyList(),
                    isFavorites = false,
                    isSitePlaylist = true,
                    sourceUrl = cleanUrl,
                )
                basePlaylists.add(created)
                targetIdx = basePlaylists.lastIndex
            }
            if (targetIdx < 0) return@synchronized 0

            val existing = basePlaylists[targetIdx]
            val tracksMutable = _tracks.value.toMutableList()
            val mergedIds = LinkedHashSet(existing.trackIds)
            var addedCount = 0

            for (item in tracks) {
                val tTitle = item.title.trim()
                if (tTitle.isBlank()) continue
                val tArtist = item.artist.trim().ifBlank { "StreamHub Music" }
                val tUrl = item.url.trim().takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: cleanUrl.ifBlank { WebUrlConfig.currentUrl(AppTab.MUSIC) }

                val existingTrack = tracksMutable.firstOrNull {
                    it.isWebBookmark &&
                        it.title.equals(tTitle, ignoreCase = true) &&
                        it.artist.equals(tArtist, ignoreCase = true)
                }
                val track = existingTrack ?: LocalTrack(
                    id = "web_${UUID.randomUUID()}",
                    title = tTitle,
                    artist = tArtist,
                    album = item.album.trim(),
                    uriString = tUrl,
                    isDownloaded = false,
                    isWebBookmark = true,
                ).also { tracksMutable.add(it) }

                if (mergedIds.add(track.id)) {
                    addedCount++
                }
            }

            val nextCount = maxOf(existing.remoteTrackCount, tracks.size)
            if (addedCount > 0 || nextCount != existing.remoteTrackCount || (cleanUrl.isNotBlank() && existing.sourceUrl.isBlank())) {
                _tracks.value = tracksMutable
                basePlaylists[targetIdx] = existing.copy(
                    trackIds = mergedIds.toList(),
                    isSitePlaylist = if (existing.isFavorites) existing.isSitePlaylist else true,
                    sourceUrl = existing.sourceUrl.ifBlank { cleanUrl },
                    remoteTrackCount = nextCount,
                )
                _playlists.value = basePlaylists
                saveToDiskLocked()
            }
            addedCount
        }
    }

    private fun downloadOrDecodePlaylistArtwork(playlistId: String, artUrl: String): String? {
        return try {
            val bytes: ByteArray = if (artUrl.startsWith("data:image/", ignoreCase = true)) {
                val comma = artUrl.indexOf(',')
                if (comma < 0) return null
                android.util.Base64.decode(artUrl.substring(comma + 1), android.util.Base64.DEFAULT)
            } else if (artUrl.startsWith("https://", ignoreCase = true)) {
                val conn = (java.net.URL(artUrl).openConnection() as? javax.net.ssl.HttpsURLConnection) ?: return null
                try {
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    conn.instanceFollowRedirects = true
                    if (conn.responseCode !in 200..299) return null
                    conn.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > 2 * 1024 * 1024) return null
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    }
                } finally {
                    conn.disconnect()
                }
            } else {
                return null
            }

            if (bytes.isEmpty()) return null
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val maxDim = 256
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
            val outFile = File(artworkDir, "pl_${playlistId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.jpg")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, fos)
            }
            scaled.recycle()
            outFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    suspend fun toggleFavorite(trackId: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(libraryLock) {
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
            saveToDiskLocked()
            nowFavorite
        }
    }

    fun isFavorite(trackId: String): Boolean {
        return _playlists.value.firstOrNull { it.isFavorites }?.trackIds?.contains(trackId) == true
    }

    fun isWebTrackFavorited(title: String, artist: String): Boolean {
        if (title.isBlank()) return false
        val favIds = _playlists.value.firstOrNull { it.isFavorites }?.trackIds?.toSet() ?: return false
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim().ifBlank { "StreamHub Music" }
        val isGenericArtist = cleanArtist.equals("StreamHub Music", ignoreCase = true) ||
            cleanArtist.equals("Unknown Artist", ignoreCase = true)
        return _tracks.value.any {
            it.isWebBookmark &&
                it.id in favIds &&
                it.title.equals(cleanTitle, ignoreCase = true) &&
                (isGenericArtist || it.artist.equals(cleanArtist, ignoreCase = true))
        }
    }

    private fun findMatchingWebBookmarkLocked(cleanTitle: String, cleanArtist: String): LocalTrack? {
        val exact = _tracks.value.firstOrNull {
            it.isWebBookmark &&
                it.title.equals(cleanTitle, ignoreCase = true) &&
                it.artist.equals(cleanArtist, ignoreCase = true)
        }
        if (exact != null) return exact
        val isGenericArtist = cleanArtist.equals("StreamHub Music", ignoreCase = true) ||
            cleanArtist.equals("Unknown Artist", ignoreCase = true)
        return if (isGenericArtist) {
            _tracks.value.firstOrNull {
                it.isWebBookmark && it.title.equals(cleanTitle, ignoreCase = true)
            }
        } else {
            null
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
        synchronized(libraryLock) {
            _playlists.value = ensureFavoritesExists(_playlists.value) + playlist
            saveToDiskLocked()
        }
        playlist
    }

    suspend fun renamePlaylist(playlistId: String, newName: String) = withContext(Dispatchers.IO) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return@withContext
        synchronized(libraryLock) {
            _playlists.value = _playlists.value.map { pl ->
                if (pl.id == playlistId && !pl.isFavorites) pl.copy(name = trimmed) else pl
            }
            saveToDiskLocked()
        }
    }

    suspend fun deletePlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        synchronized(libraryLock) {
            _playlists.value = _playlists.value.filterNot { it.id == playlistId && !it.isFavorites }
            saveToDiskLocked()
        }
    }

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String) = withContext(Dispatchers.IO) {
        synchronized(libraryLock) {
            _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
                val isTarget = pl.id == playlistId || (playlistId == FAVORITES_ID && pl.isFavorites)
                if (isTarget && trackId !in pl.trackIds) {
                    pl.copy(trackIds = pl.trackIds + trackId)
                } else {
                    pl
                }
            }
            saveToDiskLocked()
        }
    }

    suspend fun addTracksToPlaylist(playlistId: String, trackIds: Collection<String>) = withContext(Dispatchers.IO) {
        if (trackIds.isEmpty()) return@withContext
        synchronized(libraryLock) {
            _playlists.value = ensureFavoritesExists(_playlists.value).map { pl ->
                val isTarget = pl.id == playlistId || (playlistId == FAVORITES_ID && pl.isFavorites)
                if (isTarget) {
                    val merged = LinkedHashSet<String>(pl.trackIds).apply { addAll(trackIds) }
                    pl.copy(trackIds = merged.toList())
                } else {
                    pl
                }
            }
            saveToDiskLocked()
        }
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = withContext(Dispatchers.IO) {
        synchronized(libraryLock) {
            _playlists.value = _playlists.value.map { pl ->
                if (pl.id == playlistId) {
                    pl.copy(trackIds = pl.trackIds.filterNot { it == trackId })
                } else {
                    pl
                }
            }
            saveToDiskLocked()
        }
    }

    /**
     * Updates user-editable song tags (title, artist, album) in the local library.
     */
    suspend fun updateTrackMetadata(
        trackId: String,
        title: String,
        artist: String,
        album: String,
    ): LocalTrack? = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return@withContext null
        val cleanArtist = artist.trim().ifBlank { "Unknown Artist" }
        val cleanAlbum = album.trim()

        var updated: LocalTrack? = null
        _tracks.value = _tracks.value.map { t ->
            if (t.id == trackId) {
                t.copy(title = cleanTitle, artist = cleanArtist, album = cleanAlbum).also { updated = it }
            } else {
                t
            }
        }
        if (updated != null) {
            saveToDisk()
        }
        updated
    }

    /**
     * Exports all playlists (including Favorites) and referenced track info as a portable JSON backup.
     */
    suspend fun exportPlaylistsToUri(uri: Uri): Int = withContext(Dispatchers.IO) {
        val playlists = _playlists.value
        val trackById = _tracks.value.associateBy { it.id }

        val root = JSONObject().apply {
            put("app", "StreamHub")
            put("version", 1)
            put("exportedAtMs", System.currentTimeMillis())

            val plArray = JSONArray()
            for (pl in playlists) {
                val trackArray = JSONArray()
                for (tid in pl.trackIds) {
                    val t = trackById[tid] ?: continue
                    trackArray.put(
                        JSONObject().apply {
                            put("title", t.title)
                            put("artist", t.artist)
                            put("album", t.album)
                            put("uriString", t.uriString)
                            put("durationMs", t.durationMs)
                            put("isWebBookmark", t.isWebBookmark)
                        },
                    )
                }
                plArray.put(
                    JSONObject().apply {
                        put("name", pl.name)
                        put("isFavorites", pl.isFavorites)
                        put("tracks", trackArray)
                    },
                )
            }
            put("playlists", plArray)
        }

        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(root.toString(2).toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("Unable to open output stream")

        playlists.size
    }

    /**
     * Imports playlists from a StreamHub JSON backup file, matching existing local tracks by
     * URI or title+artist, and restoring web bookmarks without creating duplicates.
     */
    suspend fun importPlaylistsFromUri(uri: Uri): Int = withContext(Dispatchers.IO) {
        val raw = context.contentResolver.openInputStream(uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).readText()
        } ?: return@withContext -1

        val root = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return@withContext -1
        }
        val plArray = root.optJSONArray("playlists") ?: return@withContext -1

        val tracksMutable = _tracks.value.toMutableList()
        val playlistsMutable = ensureFavoritesExists(_playlists.value).toMutableList()
        var restoredCount = 0

        for (i in 0 until plArray.length()) {
            val plObj = plArray.optJSONObject(i) ?: continue
            val plName = plObj.optString("name").trim().ifBlank { continue }
            val isFav = plObj.optBoolean("isFavorites", false)
            val entries = plObj.optJSONArray("tracks") ?: JSONArray()

            val resolvedIds = mutableListOf<String>()
            for (j in 0 until entries.length()) {
                val tObj = entries.optJSONObject(j) ?: continue
                val title = tObj.optString("title").trim()
                val artist = tObj.optString("artist").trim().ifBlank { "Unknown Artist" }
                val album = tObj.optString("album").trim()
                val uriStr = tObj.optString("uriString").trim()
                val duration = tObj.optLong("durationMs", 0L)
                val isWeb = tObj.optBoolean("isWebBookmark", false)
                if (title.isBlank()) continue

                val match = tracksMutable.firstOrNull { existing ->
                    (uriStr.isNotBlank() && existing.uriString == uriStr) ||
                        (existing.title.equals(title, ignoreCase = true) &&
                            existing.artist.equals(artist, ignoreCase = true))
                }
                if (match != null) {
                    resolvedIds.add(match.id)
                } else if (isWeb) {
                    val created = LocalTrack(
                        id = "web_${UUID.randomUUID()}",
                        title = title,
                        artist = artist,
                        album = album,
                        uriString = uriStr.ifBlank { WebUrlConfig.currentUrl(AppTab.MUSIC) },
                        durationMs = duration,
                        isWebBookmark = true,
                    )
                    tracksMutable.add(0, created)
                    resolvedIds.add(created.id)
                }
            }

            if (isFav) {
                val idx = playlistsMutable.indexOfFirst { it.isFavorites }
                if (idx >= 0) {
                    val existing = playlistsMutable[idx]
                    val merged = LinkedHashSet(existing.trackIds).apply { addAll(resolvedIds) }
                    playlistsMutable[idx] = existing.copy(trackIds = merged.toList())
                    restoredCount++
                }
            } else {
                val existingIdx = playlistsMutable.indexOfFirst {
                    !it.isFavorites && it.name.equals(plName, ignoreCase = true)
                }
                if (existingIdx >= 0) {
                    val existing = playlistsMutable[existingIdx]
                    val merged = LinkedHashSet(existing.trackIds).apply { addAll(resolvedIds) }
                    playlistsMutable[existingIdx] = existing.copy(trackIds = merged.toList())
                } else {
                    playlistsMutable.add(
                        Playlist(
                            id = "pl_${UUID.randomUUID()}",
                            name = plName,
                            trackIds = resolvedIds.distinct(),
                            isFavorites = false,
                        ),
                    )
                }
                restoredCount++
            }
        }

        _tracks.value = tracksMutable
        _playlists.value = playlistsMutable
        saveToDisk()
        restoredCount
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
        val normalized = list.map { pl ->
            val safeId = if (pl.isFavorites && pl.id.isBlank()) FAVORITES_ID else pl.id
            pl.copy(id = safeId, trackIds = pl.trackIds.distinct())
        }
        return if (normalized.any { it.isFavorites }) {
            normalized
        } else {
            listOf(
                Playlist(
                    id = FAVORITES_ID,
                    name = context.getString(R.string.playlist_favorites),
                    trackIds = emptyList(),
                    isFavorites = true,
                ),
            ) + normalized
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
                val isFav = obj.optBoolean("isFavorites", false)
                val rawId = obj.optString("id").trim()
                playlistList.add(
                    Playlist(
                        id = if (rawId.isNotBlank()) rawId else if (isFav) FAVORITES_ID else "pl_${UUID.randomUUID()}",
                        name = obj.optString("name", "Playlist"),
                        trackIds = ids.distinct(),
                        isFavorites = isFav,
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                        isSitePlaylist = obj.optBoolean("isSitePlaylist", false),
                        sourceUrl = obj.optString("sourceUrl", ""),
                        artworkPath = obj.optString("artworkPath", ""),
                        artworkUrl = obj.optString("artworkUrl", ""),
                        remoteTrackCount = obj.optInt("remoteTrackCount", 0),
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
        synchronized(libraryLock) {
            saveToDiskLocked()
        }
    }

    private fun saveToDiskLocked() {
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
                        put("isSitePlaylist", p.isSitePlaylist)
                        put("sourceUrl", p.sourceUrl)
                        put("artworkPath", p.artworkPath)
                        put("artworkUrl", p.artworkUrl)
                        put("remoteTrackCount", p.remoteTrackCount)
                        val idsArray = JSONArray()
                        p.trackIds.distinct().forEach { idsArray.put(it) }
                        put("trackIds", idsArray)
                    },
                )
            }
            root.put("playlists", playlistsArray)

            val tmpFile = File(libraryFile.parentFile, "${libraryFile.name}.tmp")
            tmpFile.writeText(root.toString())
            if (!tmpFile.renameTo(libraryFile)) {
                libraryFile.writeText(root.toString())
                tmpFile.delete()
            }
        } catch (_: Exception) {
            // Keep running safely if disk write temporarily fails
        }
    }

    companion object {
        const val FAVORITES_ID = "favorites_builtin"
        private const val SCAN_PREFS_NAME = "streamhub_scan_prefs"
        private const val KEY_LINKED_SCAN_FOLDERS = "linked_scan_folders"
        private const val MAX_SAF_SCAN_DEPTH = 4
        private const val MAX_SCAN_TRACKS_PER_PASS = 500
        private const val MIN_MUSIC_DURATION_MS = 15_000L
        private val EXCLUDED_FOLDER_NAMES = setOf(
            "android",
            "ringtones",
            "notifications",
            "alarms",
            "ui",
            "system",
            "callrecordings",
            "call_rec",
            "voicerecorder",
            "soundrecorder",
        )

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

        fun guessAudioExtension(fileName: String?, mimeType: String?): String {
            val fromName = fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
            if (fromName in AUDIO_EXTENSIONS) return fromName

            return when (mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
                "audio/mpeg", "audio/mp3" -> "mp3"
                "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a"
                "audio/aac" -> "aac"
                "audio/flac", "audio/x-flac" -> "flac"
                "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
                "audio/ogg" -> "ogg"
                "audio/opus" -> "opus"
                "audio/webm" -> "webm"
                else -> "mp3"
            }
        }

        fun mimeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "webm" -> "audio/webm"
            else -> "audio/mpeg"
        }

        fun sanitizeFileName(raw: String, fallbackExt: String): String {
            val cleaned = raw
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
                .trim()
                .trim('.')
                .take(96)
            val base = cleaned.ifBlank { "track_${System.currentTimeMillis()}" }
            val ext = base.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return if (ext in AUDIO_EXTENSIONS) base else "$base.$fallbackExt"
        }

        fun looksLikeTextErrorPage(file: File): Boolean {
            return try {
                val buf = ByteArray(160)
                val read = FileInputStream(file).use { it.read(buf) }
                if (read <= 0) return true
                val head = String(buf, 0, read, Charsets.UTF_8).trimStart().lowercase(Locale.ROOT)
                head.startsWith("<!doctype html") ||
                    head.startsWith("<html") ||
                    head.startsWith("<?xml") ||
                    head.startsWith("<error") ||
                    head.startsWith("#extm3u") ||
                    head.startsWith("{\"error") ||
                    head.startsWith("{\"message") ||
                    (file.length() < 8192L && (head.startsWith("{") || head.startsWith("[")))
            } catch (_: Exception) {
                false
            }
        }

        fun hasPlayableAudioTrack(file: File): Boolean {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(file.absolutePath)
                var hasAudio = false
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/")) {
                        val sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else -1
                        val ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else -1
                        Log.d(
                            "LocalMusicRepository",
                            "Audio track file=${file.name} size=${file.length()} mime=$mime sr=$sr ch=$ch",
                        )
                        hasAudio = true
                        break
                    }
                }
                hasAudio
            } catch (e: Exception) {
                Log.w("LocalMusicRepository", "MediaExtractor failed for ${file.name}: ${e.message}")
                // Still allow FFmpeg-backed ExoPlayer to try decoding valid containers like ALAC/FLAC/EAC3
                val ext = detectAudioExtensionFromMagicBytes(file)
                ext != null && file.length() > 4096L
            } finally {
                try {
                    extractor.release()
                } catch (_: Exception) {
                    // Ignore
                }
            }
        }

        fun looksLikeEncryptedMp4(file: File): Boolean {
            return try {
                if (file.length() < 64L) return false
                val scanSize = minOf(file.length(), 131_072L).toInt()
                val buf = ByteArray(scanSize)
                val read = FileInputStream(file).use { it.read(buf) }
                if (read < 16) return false
                val isFtyp = buf[4] == 'f'.code.toByte() && buf[5] == 't'.code.toByte() &&
                    buf[6] == 'y'.code.toByte() && buf[7] == 'p'.code.toByte()
                if (!isFtyp) return false
                val ascii = String(buf, 0, read, Charsets.ISO_8859_1)
                ascii.contains("enca") && ascii.contains("sinf")
            } catch (_: Exception) {
                false
            }
        }

        fun detectAudioExtensionFromMagicBytes(file: File): String? {
            return try {
                val b = ByteArray(16)
                val read = FileInputStream(file).use { it.read(b) }
                if (read < 4) return null
                when {
                    b[0] == 'f'.code.toByte() && b[1] == 'L'.code.toByte() &&
                        b[2] == 'a'.code.toByte() && b[3] == 'C'.code.toByte() -> "flac"
                    b[0] == 'O'.code.toByte() && b[1] == 'g'.code.toByte() &&
                        b[2] == 'g'.code.toByte() && b[3] == 'S'.code.toByte() -> "ogg"
                    b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() &&
                        b[2] == 'F'.code.toByte() && b[3] == 'F'.code.toByte() -> "wav"
                    read >= 12 && b[4] == 'f'.code.toByte() && b[5] == 't'.code.toByte() &&
                        b[6] == 'y'.code.toByte() && b[7] == 'p'.code.toByte() -> "m4a"
                    b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() &&
                        b[2] == 0xDF.toByte() && b[3] == 0xA3.toByte() -> "webm"
                    (b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte()) ||
                        (b[0] == 0xFF.toByte() && (b[1].toInt() and 0xE0) == 0xE0) -> "mp3"
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
