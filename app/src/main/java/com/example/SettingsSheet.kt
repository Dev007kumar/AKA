package com.example

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    musicUrl: String,
    moviesUrl: String,
    isMusicCustom: Boolean,
    isMoviesCustom: Boolean,
    advancedEqEnabled: Boolean,
    outputInfo: AudioOutputInfo,
    onDismiss: () -> Unit,
    onSaveUrl: (AppTab, String) -> UrlSaveResult,
    onResetUrl: (AppTab) -> String,
    onOpenAdvancedEq: () -> Unit,
    onOpenBluetoothControls: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var musicInput by remember(musicUrl) { mutableStateOf(musicUrl) }
    var moviesInput by remember(moviesUrl) { mutableStateOf(moviesUrl) }
    var musicErrorRes by remember { mutableStateOf<Int?>(null) }
    var moviesErrorRes by remember { mutableStateOf<Int?>(null) }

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
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = stringResource(R.string.settings_section_web_links),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )

            WebSourceUrlCard(
                tab = AppTab.MUSIC,
                icon = Icons.Filled.MusicNote,
                title = stringResource(R.string.settings_music_url_label),
                currentUrl = musicUrl,
                defaultUrl = AppTab.MUSIC.url,
                inputValue = musicInput,
                isCustom = isMusicCustom,
                errorRes = musicErrorRes,
                inputTestTag = "settings_music_url_input",
                saveTestTag = "settings_music_url_save",
                resetTestTag = "settings_music_url_reset",
                onInputChanged = {
                    musicInput = it
                    musicErrorRes = null
                },
                onSave = {
                    when (val result = onSaveUrl(AppTab.MUSIC, musicInput)) {
                        is UrlSaveResult.Success -> {
                            musicInput = result.url
                            musicErrorRes = null
                        }
                        is UrlSaveResult.Error -> {
                            musicErrorRes = validationErrorMessage(result.reason)
                        }
                    }
                },
                onReset = {
                    val resetUrl = onResetUrl(AppTab.MUSIC)
                    musicInput = resetUrl
                    musicErrorRes = null
                },
            )

            WebSourceUrlCard(
                tab = AppTab.MOVIES,
                icon = Icons.Filled.Movie,
                title = stringResource(R.string.settings_movies_url_label),
                currentUrl = moviesUrl,
                defaultUrl = AppTab.MOVIES.url,
                inputValue = moviesInput,
                isCustom = isMoviesCustom,
                errorRes = moviesErrorRes,
                inputTestTag = "settings_movies_url_input",
                saveTestTag = "settings_movies_url_save",
                resetTestTag = "settings_movies_url_reset",
                onInputChanged = {
                    moviesInput = it
                    moviesErrorRes = null
                },
                onSave = {
                    when (val result = onSaveUrl(AppTab.MOVIES, moviesInput)) {
                        is UrlSaveResult.Success -> {
                            moviesInput = result.url
                            moviesErrorRes = null
                        }
                        is UrlSaveResult.Error -> {
                            moviesErrorRes = validationErrorMessage(result.reason)
                        }
                    }
                },
                onReset = {
                    val resetUrl = onResetUrl(AppTab.MOVIES)
                    moviesInput = resetUrl
                    moviesErrorRes = null
                },
            )

            Text(
                text = stringResource(R.string.settings_section_audio),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    SettingsQuickLinkRow(
                        icon = Icons.Filled.GraphicEq,
                        title = stringResource(R.string.action_pro_equalizer),
                        subtitle = if (advancedEqEnabled) {
                            stringResource(R.string.settings_eq_status_on)
                        } else {
                            stringResource(R.string.settings_eq_status_off)
                        },
                        testTag = "settings_open_eq",
                        onClick = {
                            onDismiss()
                            onOpenAdvancedEq()
                        },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                    SettingsQuickLinkRow(
                        icon = if (outputInfo.isBluetooth) Icons.Filled.BluetoothAudio else Icons.Filled.Headphones,
                        title = stringResource(R.string.action_bluetooth_controls),
                        subtitle = outputInfo.deviceName.ifBlank {
                            stringResource(R.string.bt_status_speaker)
                        },
                        testTag = "settings_open_bluetooth",
                        onClick = {
                            onDismiss()
                            onOpenBluetoothControls()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WebSourceUrlCard(
    tab: AppTab,
    icon: ImageVector,
    title: String,
    currentUrl: String,
    defaultUrl: String,
    inputValue: String,
    isCustom: Boolean,
    errorRes: Int?,
    inputTestTag: String,
    saveTestTag: String,
    resetTestTag: String,
    onInputChanged: (String) -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
) {
    val hasChanges = inputValue.trim() != currentUrl.trim()
    val showReset = isCustom || inputValue.trim() != defaultUrl

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (tab == AppTab.MUSIC) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (tab == AppTab.MUSIC) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.settings_default_url_hint, defaultUrl),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isCustom) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ) {
                    Text(
                        text = stringResource(
                            if (isCustom) R.string.settings_badge_custom else R.string.settings_badge_default,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (isCustom) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            OutlinedTextField(
                value = inputValue,
                onValueChange = onInputChanged,
                placeholder = { Text(stringResource(R.string.settings_url_placeholder)) },
                singleLine = true,
                isError = errorRes != null,
                supportingText = if (errorRes != null) {
                    { Text(text = stringResource(errorRes)) }
                } else {
                    null
                },
                trailingIcon = {
                    if (inputValue.isNotEmpty()) {
                        IconButton(
                            onClick = { onInputChanged("") },
                            modifier = Modifier.testTag("${inputTestTag}_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.settings_clear_url),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onSave() }),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(inputTestTag),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showReset) {
                    OutlinedButton(
                        onClick = onReset,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag(resetTestTag),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.settings_action_reset),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Button(
                    onClick = onSave,
                    enabled = hasChanges && inputValue.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag(saveTestTag),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.settings_action_save_apply),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsQuickLinkRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

private fun validationErrorMessage(reason: UrlValidationError): Int = when (reason) {
    UrlValidationError.EMPTY -> R.string.settings_url_error_empty
    UrlValidationError.HTTPS_REQUIRED -> R.string.settings_url_error_https
    UrlValidationError.INVALID_URL -> R.string.settings_url_error_invalid
}
