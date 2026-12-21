package com.example

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SettingsBluetooth
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Material 3 bottom sheet exposing active Bluetooth/audio output routing,
 * quick AVRCP-style transport actions (-10s/+10s/Prev/Play/Next), and real
 * background/headset behavior toggles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BluetoothControlsSheet(
    outputInfo: AudioOutputInfo,
    settings: PlaybackBehaviorSettings,
    isPlaying: Boolean,
    hasActiveTrack: Boolean,
    trackTitle: String,
    trackArtist: String,
    isDucked: Boolean,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onRewind10: () -> Unit,
    onForward10: () -> Unit,
    onUpdateSettings: (PlaybackBehaviorSettings) -> Unit,
    onOpenBluetoothSettings: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.bt_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            // Active audio output card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (outputInfo.isBluetooth) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bt_output_card"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (outputInfo.isBluetooth) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when (outputInfo.kind) {
                                AudioOutputKind.BLUETOOTH -> Icons.Filled.BluetoothAudio
                                AudioOutputKind.WIRED -> Icons.Filled.Headphones
                                AudioOutputKind.USB -> Icons.Filled.Usb
                                AudioOutputKind.SPEAKER -> Icons.Filled.Speaker
                            },
                            contentDescription = null,
                            tint = if (outputInfo.isBluetooth) {
                                Color.White
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        val fallbackLabel = when (outputInfo.kind) {
                            AudioOutputKind.BLUETOOTH -> stringResource(R.string.bt_output_bluetooth)
                            AudioOutputKind.WIRED -> stringResource(R.string.bt_output_wired)
                            AudioOutputKind.USB -> stringResource(R.string.bt_output_usb)
                            AudioOutputKind.SPEAKER -> stringResource(R.string.bt_output_speaker)
                        }
                        Text(
                            text = outputInfo.deviceName.ifBlank { fallbackLabel },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = buildString {
                                append(
                                    when (outputInfo.kind) {
                                        AudioOutputKind.BLUETOOTH -> stringResource(R.string.bt_status_bluetooth)
                                        AudioOutputKind.WIRED -> stringResource(R.string.bt_status_wired)
                                        AudioOutputKind.USB -> stringResource(R.string.bt_status_usb)
                                        AudioOutputKind.SPEAKER -> stringResource(R.string.bt_status_speaker)
                                    },
                                )
                                if (isDucked) {
                                    append(" • ")
                                    append(stringResource(R.string.bt_status_ducked))
                                }
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Quick transport strip (mirrors Bluetooth/car steering-wheel commands)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (hasActiveTrack && trackTitle.isNotBlank()) {
                        Text(
                            text = trackTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (trackArtist.isNotBlank()) {
                            Text(
                                text = trackArtist,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onRewind10,
                            modifier = Modifier.testTag("bt_rewind_10_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Replay10,
                                contentDescription = stringResource(R.string.action_rewind_10),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        IconButton(
                            onClick = onPrevious,
                            modifier = Modifier.testTag("bt_previous_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SkipPrevious,
                                contentDescription = stringResource(R.string.action_previous),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        FilledIconButton(
                            onClick = onTogglePlayPause,
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .size(52.dp)
                                .testTag("bt_play_pause_button"),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = stringResource(
                                    if (isPlaying) R.string.action_pause else R.string.action_play,
                                ),
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        IconButton(
                            onClick = onNext,
                            modifier = Modifier.testTag("bt_next_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SkipNext,
                                contentDescription = stringResource(R.string.action_next),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        IconButton(
                            onClick = onForward10,
                            modifier = Modifier.testTag("bt_forward_10_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Forward10,
                                contentDescription = stringResource(R.string.action_forward_10),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            // Behavior toggles
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    BehaviorToggleRow(
                        title = stringResource(R.string.bt_toggle_pause_disconnect_title),
                        subtitle = stringResource(R.string.bt_toggle_pause_disconnect_desc),
                        checked = settings.pauseOnDisconnect,
                        testTag = "bt_switch_pause_disconnect",
                        onCheckedChange = {
                            onUpdateSettings(settings.copy(pauseOnDisconnect = it))
                        },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    BehaviorToggleRow(
                        title = stringResource(R.string.bt_toggle_auto_resume_title),
                        subtitle = stringResource(R.string.bt_toggle_auto_resume_desc),
                        checked = settings.autoResumeOnReconnect,
                        testTag = "bt_switch_auto_resume",
                        onCheckedChange = {
                            onUpdateSettings(settings.copy(autoResumeOnReconnect = it))
                        },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    BehaviorToggleRow(
                        title = stringResource(R.string.bt_toggle_smooth_duck_title),
                        subtitle = stringResource(R.string.bt_toggle_smooth_duck_desc),
                        checked = settings.smoothDucking,
                        testTag = "bt_switch_smooth_duck",
                        onCheckedChange = {
                            onUpdateSettings(settings.copy(smoothDucking = it))
                        },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    BehaviorToggleRow(
                        title = stringResource(R.string.bt_toggle_multitap_title),
                        subtitle = stringResource(R.string.bt_toggle_multitap_desc),
                        checked = settings.multiTapControls,
                        testTag = "bt_switch_multitap",
                        onCheckedChange = {
                            onUpdateSettings(settings.copy(multiTapControls = it))
                        },
                    )
                }
            }

            FilledTonalButton(
                onClick = onOpenBluetoothSettings,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("bt_open_settings_button"),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.SettingsBluetooth,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.bt_open_settings),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BehaviorToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}
