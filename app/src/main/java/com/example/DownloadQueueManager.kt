package com.example

import android.app.DownloadManager
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Tracks live download progress for both DownloadManager HTTPS downloads and chunked
 * blob:/data: downloads, exposing a reactive queue with cancel, retry, and clear actions.
 */
class DownloadQueueManager(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val _items = MutableStateFlow<List<DownloadQueueItem>>(emptyList())
    val items: StateFlow<List<DownloadQueueItem>> = _items.asStateFlow()

    private var pollJob: Job? = null

    fun registerDownloadManagerItem(
        downloadId: Long,
        fileName: String,
        sourceUrl: String,
        mimeType: String?,
        isAudio: Boolean,
    ) {
        val item = DownloadQueueItem(
            id = "dm_$downloadId",
            fileName = fileName,
            sourceUrl = sourceUrl,
            mimeType = mimeType,
            downloadManagerId = downloadId,
            isBlob = false,
            isAudio = isAudio,
            status = DownloadStatus.QUEUED,
        )
        _items.update { listOf(item) + it.filterNot { existing -> existing.id == item.id } }
        startPollingIfNeeded()
    }

    fun registerInternalItem(
        id: String,
        fileName: String,
        sourceUrl: String,
        mimeType: String?,
        totalBytes: Long,
        isAudio: Boolean = true,
    ) {
        val item = DownloadQueueItem(
            id = id,
            fileName = fileName.ifBlank { "song.mp3" },
            sourceUrl = sourceUrl,
            mimeType = mimeType,
            downloadManagerId = null,
            isBlob = false,
            isAudio = isAudio,
            totalBytes = totalBytes.coerceAtLeast(0L),
            status = DownloadStatus.DOWNLOADING,
        )
        _items.update { listOf(item) + it.filterNot { existing -> existing.id == id } }
    }

    fun updateItemMeta(
        id: String,
        fileName: String? = null,
        mimeType: String? = null,
        totalBytes: Long = 0L,
    ) {
        updateItem(id) { item ->
            item.copy(
                fileName = fileName?.takeIf { it.isNotBlank() } ?: item.fileName,
                mimeType = mimeType?.takeIf { it.isNotBlank() } ?: item.mimeType,
                totalBytes = if (totalBytes > 0L) totalBytes else item.totalBytes,
            )
        }
    }

    fun registerBlobItem(id: String, fileName: String, mimeType: String?, totalBytes: Long) {
        val item = DownloadQueueItem(
            id = id,
            fileName = fileName.ifBlank { "song.mp3" },
            mimeType = mimeType,
            isBlob = true,
            isAudio = true,
            totalBytes = totalBytes.coerceAtLeast(0L),
            status = DownloadStatus.DOWNLOADING,
        )
        _items.update { listOf(item) + it.filterNot { existing -> existing.id == id } }
    }

    fun updateBlobProgress(id: String, addedBytes: Long) {
        updateItemProgress(id, addedBytes)
    }

    fun updateItemProgress(id: String, addedBytes: Long) {
        _items.update { list ->
            list.map { item ->
                if (item.id == id && item.status == DownloadStatus.DOWNLOADING) {
                    val downloaded = item.bytesDownloaded + addedBytes.coerceAtLeast(0L)
                    val total = maxOf(item.totalBytes, downloaded)
                    val percent = if (total > 0L) {
                        ((downloaded * 100L) / total).toInt().coerceIn(0, 99)
                    } else {
                        0
                    }
                    item.copy(
                        bytesDownloaded = downloaded,
                        totalBytes = total,
                        progressPercent = percent,
                    )
                } else {
                    item
                }
            }
        }
    }

    fun markSaving(id: String) {
        updateItem(id) { it.copy(status = DownloadStatus.SAVING, progressPercent = 99) }
    }

    fun markCompleted(id: String, displayName: String? = null) {
        updateItem(id) {
            it.copy(
                fileName = displayName?.takeIf { n -> n.isNotBlank() } ?: it.fileName,
                status = DownloadStatus.COMPLETED,
                progressPercent = 100,
                bytesDownloaded = if (it.totalBytes > 0L) it.totalBytes else it.bytesDownloaded,
                errorMessage = null,
            )
        }
    }

    fun markFailed(id: String, error: String? = null) {
        updateItem(id) {
            it.copy(
                status = DownloadStatus.FAILED,
                errorMessage = error,
            )
        }
    }

    fun markDownloadManagerCompleted(downloadId: Long, success: Boolean, error: String? = null) {
        val key = "dm_$downloadId"
        if (success) {
            markCompleted(key)
        } else {
            markFailed(key, error)
        }
    }

    fun cancelItem(itemId: String): DownloadQueueItem? {
        val target = _items.value.firstOrNull { it.id == itemId } ?: return null
        val dmId = target.downloadManagerId
        if (dmId != null) {
            try {
                val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                dm?.remove(dmId)
            } catch (_: Exception) {
                // Ignore remove errors
            }
        }
        updateItem(itemId) { it.copy(status = DownloadStatus.CANCELLED) }
        return target
    }

    fun removeItem(itemId: String) {
        _items.update { list -> list.filterNot { it.id == itemId } }
    }

    fun clearFinished() {
        _items.update { list -> list.filter { it.isActive } }
    }

    private fun updateItem(id: String, transform: (DownloadQueueItem) -> DownloadQueueItem) {
        _items.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun startPollingIfNeeded() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch(Dispatchers.IO) {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return@launch
            while (isActive) {
                val activeDmItems = _items.value.filter { it.downloadManagerId != null && it.isActive }
                if (activeDmItems.isEmpty()) break

                val ids = activeDmItems.mapNotNull { it.downloadManagerId }.toLongArray()
                val cursor = try {
                    dm.query(DownloadManager.Query().setFilterById(*ids))
                } catch (_: Exception) {
                    null
                }

                cursor?.use { c ->
                    val idIdx = c.getColumnIndex(DownloadManager.COLUMN_ID)
                    val statusIdx = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    val bytesIdx = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    val totalIdx = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)

                    while (c.moveToNext()) {
                        val dmId = if (idIdx >= 0) c.getLong(idIdx) else continue
                        val status = if (statusIdx >= 0) c.getInt(statusIdx) else -1
                        val downloaded = if (bytesIdx >= 0) c.getLong(bytesIdx).coerceAtLeast(0L) else 0L
                        val total = if (totalIdx >= 0) c.getLong(totalIdx).coerceAtLeast(0L) else 0L
                        val percent = if (total > 0L) {
                            ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }

                        val key = "dm_$dmId"
                        when (status) {
                            DownloadManager.STATUS_PENDING -> updateItem(key) {
                                it.copy(status = DownloadStatus.QUEUED)
                            }
                            DownloadManager.STATUS_RUNNING -> updateItem(key) {
                                it.copy(
                                    status = DownloadStatus.DOWNLOADING,
                                    bytesDownloaded = downloaded,
                                    totalBytes = total,
                                    progressPercent = percent,
                                )
                            }
                            DownloadManager.STATUS_SUCCESSFUL -> updateItem(key) {
                                it.copy(
                                    status = DownloadStatus.COMPLETED,
                                    bytesDownloaded = if (total > 0L) total else downloaded,
                                    totalBytes = total,
                                    progressPercent = 100,
                                )
                            }
                            DownloadManager.STATUS_FAILED -> updateItem(key) {
                                it.copy(status = DownloadStatus.FAILED)
                            }
                        }
                    }
                }
                delay(600L)
            }
        }
    }

    fun release() {
        pollJob?.cancel()
        pollJob = null
    }
}
