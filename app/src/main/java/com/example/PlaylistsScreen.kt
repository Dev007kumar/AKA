package com.example

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * Playlists & Favorites tab allowing users to manage custom playlists,
 * bulk-add offline songs, bookmark web favorites, and launch playlist queues.
 */
@Composable
fun PlaylistsScreen(
    playlists: List<Playlist>,
    allTracks: List<LocalTrack>,
    currentPlayingTrackId: String?,
    isOfflinePlaying: Boolean,
    selectedPlaylistId: String?,
    onSelectPlaylist: (String?) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onRenamePlaylist: (String, String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onAddTracksToPlaylist: (String, List<String>) -> Unit,
    onRemoveTrackFromPlaylist: (String, String) -> Unit,
    onToggleFavorite: (LocalTrack) -> Unit,
    onPlayQueue: (List<LocalTrack>, Int) -> Unit,
    onShufflePlay: (List<LocalTrack>) -> Unit,
    onOpenWebTrackInMusic: (LocalTrack) -> Unit,
    onSyncSitePlaylists: () -> Unit,
    onOpenPlaylistInMusic: (Playlist) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
) {
    val trackById = remember(allTracks) { allTracks.associateBy { it.id } }
    val favoriteIds = remember(playlists) {
        playlists.firstOrNull { it.isFavorites }?.trackIds?.toSet().orEmpty()
    }

    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Playlist?>(null) }
    var deleteTarget by remember { mutableStateOf<Playlist?>(null) }
    var addTracksTarget by remember { mutableStateOf<Playlist?>(null) }

    val activePlaylist = selectedPlaylistId?.let { id -> playlists.firstOrNull { it.id == id } }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        val isSplitPane = maxWidth >= 720.dp
        val horizontalPadding = when {
            maxWidth >= 600.dp -> 24.dp
            maxWidth < 360.dp -> 12.dp
            else -> 16.dp
        }
        val panePlaylist = activePlaylist ?: if (isSplitPane) playlists.firstOrNull() else null

        val listContent: @Composable (Modifier, String?) -> Unit = { listModifier, highlightedId ->
            LazyColumn(
                modifier = listModifier,
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = 12.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "create_playlist_cta") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { showCreateDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("playlists_create_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.action_new_playlist),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onExportBackup,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("playlists_export_button"),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Icons.Filled.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_export_playlists),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            OutlinedButton(
                                onClick = onImportBackup,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("playlists_import_button"),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_import_playlists),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = onSyncSitePlaylists,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("playlists_sync_button"),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.action_sync_playlists),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                items(playlists, key = { it.id }) { playlist ->
                    val resolved = playlist.trackIds.mapNotNull { trackById[it] }
                    val playable = resolved.filter { it.isPlayableOffline }
                    PlaylistCard(
                        playlist = playlist,
                        trackCount = resolved.size,
                        playableCount = playable.size,
                        isSelected = highlightedId == playlist.id,
                        onClick = { onSelectPlaylist(playlist.id) },
                        onPlay = {
                            if (playable.isNotEmpty()) onPlayQueue(playable, 0)
                        },
                        onOpenInMusic = { onOpenPlaylistInMusic(playlist) },
                        onRename = { renameTarget = playlist },
                        onDelete = { deleteTarget = playlist },
                    )
                }
            }
        }

        if (isSplitPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                listContent(
                    Modifier
                        .weight(0.40f)
                        .fillMaxHeight(),
                    panePlaylist?.id,
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Box(
                    modifier = Modifier
                        .weight(0.60f)
                        .fillMaxHeight(),
                ) {
                    if (panePlaylist != null) {
                        val resolvedTracks = remember(panePlaylist, trackById) {
                            panePlaylist.trackIds.mapNotNull { trackById[it] }
                        }
                        val playableTracks = remember(resolvedTracks) { resolvedTracks.filter { it.isPlayableOffline } }
                        PlaylistDetailView(
                            playlist = panePlaylist,
                            tracks = resolvedTracks,
                            playableCount = playableTracks.size,
                            favoriteIds = favoriteIds,
                            currentPlayingTrackId = currentPlayingTrackId,
                            isOfflinePlaying = isOfflinePlaying,
                            showBackButton = false,
                            horizontalPadding = horizontalPadding,
                            onBack = { onSelectPlaylist(null) },
                            onPlayAll = {
                                if (playableTracks.isNotEmpty()) onPlayQueue(playableTracks, 0)
                            },
                            onShuffle = {
                                if (playableTracks.isNotEmpty()) onShufflePlay(playableTracks)
                            },
                            onOpenInMusic = { onOpenPlaylistInMusic(panePlaylist) },
                            onAddSongs = { addTracksTarget = panePlaylist },
                            onTrackClick = { track ->
                                if (track.isWebBookmark) {
                                    onOpenWebTrackInMusic(track)
                                } else {
                                    val idx = playableTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                                    onPlayQueue(playableTracks, idx)
                                }
                            },
                            onToggleFavorite = onToggleFavorite,
                            onRemoveFromPlaylist = { track ->
                                onRemoveTrackFromPlaylist(panePlaylist.id, track.id)
                            },
                        )
                    }
                }
            }
        } else if (activePlaylist != null) {
            BackHandler { onSelectPlaylist(null) }
            val resolvedTracks = remember(activePlaylist, trackById) {
                activePlaylist.trackIds.mapNotNull { trackById[it] }
            }
            val playableTracks = remember(resolvedTracks) { resolvedTracks.filter { it.isPlayableOffline } }
            PlaylistDetailView(
                playlist = activePlaylist,
                tracks = resolvedTracks,
                playableCount = playableTracks.size,
                favoriteIds = favoriteIds,
                currentPlayingTrackId = currentPlayingTrackId,
                isOfflinePlaying = isOfflinePlaying,
                showBackButton = true,
                horizontalPadding = horizontalPadding,
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                onBack = { onSelectPlaylist(null) },
                onPlayAll = {
                    if (playableTracks.isNotEmpty()) onPlayQueue(playableTracks, 0)
                },
                onShuffle = {
                    if (playableTracks.isNotEmpty()) onShufflePlay(playableTracks)
                },
                onOpenInMusic = { onOpenPlaylistInMusic(activePlaylist) },
                onAddSongs = { addTracksTarget = activePlaylist },
                onTrackClick = { track ->
                    if (track.isWebBookmark) {
                        onOpenWebTrackInMusic(track)
                    } else {
                        val idx = playableTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                        onPlayQueue(playableTracks, idx)
                    }
                },
                onToggleFavorite = onToggleFavorite,
                onRemoveFromPlaylist = { track ->
                    onRemoveTrackFromPlaylist(activePlaylist.id, track.id)
                },
            )
        } else {
            listContent(
                Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                null,
            )
        }
    }

    if (showCreateDialog) {
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_create_title),
            confirmLabel = stringResource(R.string.action_create),
            initialName = "",
            onConfirm = { name ->
                onCreatePlaylist(name)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false },
        )
    }

    renameTarget?.let { target ->
        PlaylistNameDialog(
            title = stringResource(R.string.playlist_rename_title),
            confirmLabel = stringResource(R.string.action_save),
            initialName = target.name,
            onConfirm = { newName ->
                onRenamePlaylist(target.id, newName)
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text(stringResource(R.string.playlist_delete_title)) },
            text = { Text(stringResource(R.string.playlist_delete_message, target.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeletePlaylist(target.id)
                        if (selectedPlaylistId == target.id) onSelectPlaylist(null)
                        deleteTarget = null
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    addTracksTarget?.let { target ->
        AddTracksPickerDialog(
            allOfflineTracks = allTracks.filter { it.isPlayableOffline },
            alreadyIncludedIds = target.trackIds.toSet(),
            onConfirm = { selectedIds ->
                onAddTracksToPlaylist(target.id, selectedIds)
                addTracksTarget = null
            },
            onDismiss = { addTracksTarget = null },
        )
    }
}

@Composable
private fun PlaylistCard(
    playlist: Playlist,
    trackCount: Int,
    playableCount: Int,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    onOpenInMusic: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val cardBrush = if (playlist.isFavorites) {
        Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                MaterialTheme.colorScheme.surfaceContainer,
            ),
        )
    } else {
        null
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (isSelected && !playlist.isFavorites) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        tonalElevation = if (isSelected) 4.dp else 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag(if (playlist.isFavorites) "playlist_card_favorites" else "playlist_card_custom"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (cardBrush != null) Modifier.background(cardBrush) else Modifier)
                .padding(start = 14.dp, end = 6.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val hasArtwork = !playlist.isFavorites &&
                playlist.artworkPath.isNotBlank() &&
                remember(playlist.artworkPath) { File(playlist.artworkPath).exists() }
            if (hasArtwork) {
                TrackArtwork(
                    artworkPath = playlist.artworkPath,
                    contentDescription = playlist.name,
                    cornerRadius = 14.dp,
                    modifier = Modifier.size(52.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            when {
                                playlist.isFavorites -> MaterialTheme.colorScheme.primary
                                playlist.isSitePlaylist -> MaterialTheme.colorScheme.tertiaryContainer
                                else -> MaterialTheme.colorScheme.secondaryContainer
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when {
                            playlist.isFavorites -> Icons.Filled.Favorite
                            playlist.isSitePlaylist -> Icons.Filled.Public
                            else -> Icons.Outlined.QueueMusic
                        },
                        contentDescription = null,
                        tint = when {
                            playlist.isFavorites -> Color.White
                            playlist.isSitePlaylist -> MaterialTheme.colorScheme.onTertiaryContainer
                            else -> MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                val effectiveCount = maxOf(trackCount, playlist.remoteTrackCount)
                Text(
                    text = when {
                        playlist.isSitePlaylist && !playlist.isFavorites -> when {
                            effectiveCount == 0 -> stringResource(R.string.playlist_from_music)
                            effectiveCount == 1 -> stringResource(R.string.playlist_from_music_single)
                            else -> stringResource(R.string.playlist_from_music_count, effectiveCount)
                        }
                        playlist.isFavorites && trackCount == 0 -> stringResource(R.string.playlist_favorites_desc)
                        trackCount == 1 -> stringResource(R.string.offline_single_track)
                        else -> stringResource(R.string.offline_track_count, trackCount)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (playableCount > 0) {
                FilledIconButton(
                    onClick = onPlay,
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.testTag("playlist_quick_play"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.action_play),
                    )
                }
            }
            val canOpenInMusic = playlist.sourceUrl.isNotBlank()
            if (!playlist.isFavorites || canOpenInMusic) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.testTag("playlist_more_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.action_more_options),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        if (canOpenInMusic) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_open_in_music)) },
                                leadingIcon = { Icon(Icons.Filled.Public, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenInMusic()
                                },
                            )
                        }
                        if (!playlist.isFavorites) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_rename)) },
                                leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onRename()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_delete)) },
                                leadingIcon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistDetailView(
    playlist: Playlist,
    tracks: List<LocalTrack>,
    playableCount: Int,
    favoriteIds: Set<String>,
    currentPlayingTrackId: String?,
    isOfflinePlaying: Boolean,
    showBackButton: Boolean = true,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
    modifier: Modifier = Modifier.fillMaxSize(),
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onOpenInMusic: () -> Unit,
    onAddSongs: () -> Unit,
    onTrackClick: (LocalTrack) -> Unit,
    onToggleFavorite: (LocalTrack) -> Unit,
    onRemoveFromPlaylist: (LocalTrack) -> Unit,
) {
    LazyColumn(
        modifier = modifier.background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "detail_header") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showBackButton) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("playlist_detail_back"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    val hasDetailArtwork = !playlist.isFavorites &&
                        playlist.artworkPath.isNotBlank() &&
                        remember(playlist.artworkPath) { File(playlist.artworkPath).exists() }
                    if (hasDetailArtwork) {
                        TrackArtwork(
                            artworkPath = playlist.artworkPath,
                            contentDescription = playlist.name,
                            cornerRadius = 12.dp,
                            modifier = Modifier.size(48.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = playlist.name,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val effectiveDetailCount = maxOf(tracks.size, playlist.remoteTrackCount)
                        Text(
                            text = when {
                                playlist.isSitePlaylist && !playlist.isFavorites -> when {
                                    effectiveDetailCount == 0 -> stringResource(R.string.playlist_from_music)
                                    effectiveDetailCount == 1 -> stringResource(R.string.playlist_from_music_single)
                                    else -> stringResource(R.string.playlist_from_music_count, effectiveDetailCount)
                                }
                                tracks.size == 1 -> stringResource(R.string.offline_single_track)
                                else -> stringResource(R.string.offline_track_count, tracks.size)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (playableCount > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onPlayAll,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("playlist_play_all"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_play_all),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FilledTonalButton(
                            onClick = onShuffle,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("playlist_shuffle"),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_shuffle),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (playlist.sourceUrl.isNotBlank()) {
                    FilledTonalButton(
                        onClick = onOpenInMusic,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("playlist_open_in_music_button"),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Filled.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.action_open_in_music),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                OutlinedButton(
                    onClick = onAddSongs,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("playlist_add_songs"),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.action_add_tracks),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (tracks.isEmpty()) {
            item(key = "empty_playlist") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Filled.LibraryMusic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.playlist_empty_tracks_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(
                            if (playlist.isSitePlaylist) R.string.playlist_site_empty_subtitle
                            else R.string.playlist_empty_tracks_subtitle,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            itemsIndexed(tracks, key = { _, track -> track.id }) { _, track ->
                val isCurrent = track.id == currentPlayingTrackId
                val isFav = track.id in favoriteIds
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isCurrent) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onTrackClick(track) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (track.isWebBookmark) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.secondaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Public,
                                    contentDescription = stringResource(R.string.offline_badge_web),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        } else {
                            TrackArtwork(
                                artworkPath = track.artworkPath,
                                contentDescription = track.title,
                                cornerRadius = 10.dp,
                                modifier = Modifier.size(48.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append(track.artist)
                                    if (track.isWebBookmark) {
                                        append(" • ")
                                        append("Web")
                                    } else if (track.durationMs > 0L) {
                                        append(" • ")
                                        append(formatDuration(track.durationMs))
                                    }
                                    if (isCurrent && isOfflinePlaying) {
                                        append(" • Playing")
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onToggleFavorite(track) }) {
                            Icon(
                                imageVector = if (isFav) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = stringResource(R.string.action_favorite),
                                tint = if (isFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { onRemoveFromPlaylist(track) }) {
                            Icon(
                                imageVector = Icons.Filled.RemoveCircleOutline,
                                contentDescription = stringResource(R.string.action_remove),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PlaylistNameDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text(stringResource(R.string.playlist_name_hint)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("playlist_name_input"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim()) },
                enabled = name.trim().isNotEmpty(),
                modifier = Modifier.testTag("playlist_name_confirm"),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun AddTracksPickerDialog(
    allOfflineTracks: List<LocalTrack>,
    alreadyIncludedIds: Set<String>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val selectedIds = remember { mutableStateListOf<String>() }
    val candidates = remember(allOfflineTracks, alreadyIncludedIds) {
        allOfflineTracks.filterNot { it.id in alreadyIncludedIds }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(stringResource(R.string.playlist_add_tracks_title)) },
        text = {
            if (candidates.isEmpty()) {
                Text(
                    text = stringResource(R.string.playlist_no_offline_to_add),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(candidates, key = { it.id }) { track ->
                        val checked = track.id in selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (checked) selectedIds.remove(track.id) else selectedIds.add(track.id)
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = {
                                    if (checked) selectedIds.remove(track.id) else selectedIds.add(track.id)
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = track.artist,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (candidates.isNotEmpty()) {
                TextButton(
                    onClick = { onConfirm(selectedIds.toList()) },
                    enabled = selectedIds.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
