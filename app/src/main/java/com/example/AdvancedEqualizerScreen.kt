package com.example

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private enum class EqScreenTab(val label: String) {
    GRAPHIC("Graphic EQ"),
    STUDIO("Studio DSP"),
    HEADPHONES("Headphones"),
}

@Composable
fun AdvancedEqualizerScreen(
    settings: AdvancedEqSettings,
    presets: List<EqPreset>,
    headphoneProfiles: List<HeadphoneProfile>,
    telemetry: DspTelemetry,
    isWebMusicActive: Boolean,
    systemDspActive: Boolean = false,
    systemDspEngineName: String = "",
    onDismiss: () -> Unit,
    onUpdateSettings: (AdvancedEqSettings) -> Unit,
    onApplyPreset: (EqPreset) -> Unit,
    onSaveCustomPreset: (String) -> Unit,
    onRenameCustomPreset: (id: String, newName: String) -> Unit,
    onDeleteCustomPreset: (id: String) -> Unit,
    onRestoreDefaultPresets: () -> Unit,
    onImportPresetsClick: () -> Unit,
    onExportPresetsClick: () -> Unit,
    onSelectHeadphone: (HeadphoneProfile) -> Unit,
    onClearHeadphone: () -> Unit,
    onToggleFavoriteHeadphone: (String) -> Unit,
    onDeleteHeadphone: (String) -> Unit,
    onCreateCustomHeadphone: (manufacturer: String, model: String) -> Unit,
    onImportAutoEqClick: () -> Unit,
    onExportHeadphonesClick: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val colorScheme = MaterialTheme.colorScheme
    var selectedTab by remember { mutableIntStateOf(0) }
    var showMenu by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var showRenamePresetDialog by remember { mutableStateOf(false) }

    val activePreset = remember(presets, settings.selectedPresetId) {
        presets.find { it.id == settings.selectedPresetId }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background),
        containerColor = colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Surface(
                color = colorScheme.surfaceContainerLow,
                tonalElevation = 2.dp,
            ) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("eq_back_button"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Close Equalizer",
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Pro Equalizer",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val engineSubtitle = when {
                                isWebMusicActive && settings.enabled && systemDspActive && systemDspEngineName.isNotBlank() -> systemDspEngineName
                                isWebMusicActive && telemetry.webAttached && !telemetry.webCorsBlocked -> "Web Audio DSP Engine"
                                isWebMusicActive -> "Web Audio / System DSP Engine"
                                else -> "32-bit Float / PCM16 DSP Engine"
                            }
                            Text(
                                text = engineSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Switch(
                            checked = settings.enabled,
                            onCheckedChange = { onUpdateSettings(settings.copy(enabled = it)) },
                            modifier = Modifier.testTag("eq_master_switch"),
                        )
                        Box {
                            IconButton(
                                onClick = { showMenu = true },
                                modifier = Modifier.testTag("eq_overflow_menu"),
                            ) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "Equalizer options")
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Save Preset") },
                                    onClick = {
                                        showMenu = false
                                        showSavePresetDialog = true
                                    },
                                )
                                if (activePreset?.isCustom == true) {
                                    DropdownMenuItem(
                                        text = { Text("Rename Preset") },
                                        onClick = {
                                            showMenu = false
                                            showRenamePresetDialog = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete Preset") },
                                        onClick = {
                                            showMenu = false
                                            onDeleteCustomPreset(activePreset.id)
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Import Presets (.json)") },
                                    onClick = {
                                        showMenu = false
                                        onImportPresetsClick()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Export Presets (.json)") },
                                    onClick = {
                                        showMenu = false
                                        onExportPresetsClick()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Restore Default Presets") },
                                    onClick = {
                                        showMenu = false
                                        onRestoreDefaultPresets()
                                    },
                                )
                            }
                        }
                    }

                    PrimaryTabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = colorScheme.surfaceContainerLow,
                    ) {
                        EqScreenTab.entries.forEachIndexed { index, tab ->
                            Tab(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                text = {
                                    Text(
                                        text = tab.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                icon = {
                                    Icon(
                                        imageVector = when (tab) {
                                            EqScreenTab.GRAPHIC -> Icons.Outlined.GraphicEq
                                            EqScreenTab.STUDIO -> Icons.Outlined.Tune
                                            EqScreenTab.HEADPHONES -> Icons.Outlined.Headphones
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                modifier = Modifier.testTag("eq_tab_${tab.name.lowercase()}"),
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (isWebMusicActive && telemetry.webCorsBlocked) {
                val usingSystemDsp = settings.enabled && systemDspActive
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (usingSystemDsp) colorScheme.secondaryContainer.copy(alpha = 0.72f) else colorScheme.errorContainer.copy(alpha = 0.65f),
                    border = BorderStroke(
                        1.dp,
                        if (usingSystemDsp) colorScheme.secondary.copy(alpha = 0.45f) else colorScheme.error.copy(alpha = 0.45f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Info,
                            contentDescription = null,
                            tint = if (usingSystemDsp) colorScheme.onSecondaryContainer else colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = if (usingSystemDsp) {
                                val label = systemDspEngineName.ifBlank { "System DSP" }
                                "Cross-origin web stream detected — $label is actively processing Preamp, 10-Band EQ, Bass, Compressor & Limiter."
                            } else {
                                "This web audio stream restricts cross-origin capture (CORS). Turn on Pro Equalizer to route through System DSP, or play in Offline for full PCM DSP."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (usingSystemDsp) colorScheme.onSecondaryContainer else colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            // Live Visualizer + style selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RealtimeAudioVisualizer(
                    telemetry = telemetry,
                    style = settings.visualizerStyle,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        VisualizerStyle.entries.forEach { style ->
                            FilterChip(
                                selected = settings.visualizerStyle == style,
                                onClick = { onUpdateSettings(settings.copy(visualizerStyle = style)) },
                                label = { Text(style.label) },
                            )
                        }
                    }
                    if (telemetry.isLive) {
                        Text(
                            text = "${telemetry.sampleRateHz / 1000} kHz",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            when (EqScreenTab.entries[selectedTab]) {
                EqScreenTab.GRAPHIC -> {
                    GraphicEqTabContent(
                        settings = settings,
                        presets = presets,
                        onUpdateSettings = onUpdateSettings,
                        onApplyPreset = onApplyPreset,
                        onSavePresetClick = { showSavePresetDialog = true },
                    )
                }
                EqScreenTab.STUDIO -> {
                    StudioDspTabContent(
                        settings = settings,
                        telemetry = telemetry,
                        onUpdateSettings = onUpdateSettings,
                    )
                }
                EqScreenTab.HEADPHONES -> {
                    HeadphonesAutoEqTab(
                        settings = settings,
                        profiles = headphoneProfiles,
                        onToggleAutoEq = { onUpdateSettings(settings.copy(autoEqEnabled = it)) },
                        onSelectProfile = onSelectHeadphone,
                        onClearProfile = onClearHeadphone,
                        onToggleFavorite = onToggleFavoriteHeadphone,
                        onDeleteProfile = onDeleteHeadphone,
                        onCreateCustomProfile = onCreateCustomHeadphone,
                        onImportAutoEqClick = onImportAutoEqClick,
                        onExportProfilesClick = onExportHeadphonesClick,
                    )
                }
            }

            // Honest engine status footer
            Text(
                text = "Gain staging active · Anti-clipping limiter ${if (settings.limiter.enabled) "ON" else "OFF"} · Settings persist locally on device.",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
            )
        }
    }

    if (showSavePresetDialog) {
        var presetName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text("Save Custom Preset") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Preset name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (presetName.isNotBlank()) {
                            onSaveCustomPreset(presetName.trim())
                            showSavePresetDialog = false
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showRenamePresetDialog && activePreset?.isCustom == true) {
        var renamed by remember(activePreset.id) { mutableStateOf(activePreset.name) }
        AlertDialog(
            onDismissRequest = { showRenamePresetDialog = false },
            title = { Text("Rename Preset") },
            text = {
                OutlinedTextField(
                    value = renamed,
                    onValueChange = { renamed = it },
                    label = { Text("New name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renamed.isNotBlank()) {
                            onRenameCustomPreset(activePreset.id, renamed.trim())
                            showRenamePresetDialog = false
                        }
                    },
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { showRenamePresetDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun GraphicEqTabContent(
    settings: AdvancedEqSettings,
    presets: List<EqPreset>,
    onUpdateSettings: (AdvancedEqSettings) -> Unit,
    onApplyPreset: (EqPreset) -> Unit,
    onSavePresetClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val bands = settings.normalizedBands()

    // Frequency response graph
    FrequencyResponseGraph(settings = settings, showAutoEqOverlay = true)

    // Presets horizontal scroller
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Sound Presets (${presets.size})",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            TextButton(onClick = onSavePresetClick) {
                Text("Save As")
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            presets.forEach { preset ->
                FilterChip(
                    selected = settings.selectedPresetId == preset.id,
                    onClick = { onApplyPreset(preset) },
                    label = { Text(preset.name) },
                )
            }
        }
    }

    // Preamp & quick actions card
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            LabeledDspSlider(
                label = "Preamp (Gain Staging)",
                valueText = String.format(Locale.US, "%+.1f dB", settings.preampDb),
                value = settings.preampDb,
                valueRange = -12f..12f,
                onValueChange = { onUpdateSettings(settings.copy(preampDb = it, selectedPresetId = "preset_custom", selectedPresetName = "Custom")) },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onUpdateSettings(
                            settings.copy(
                                graphicBandsDb = List(10) { 0f },
                                preampDb = 0f,
                                selectedPresetId = "preset_flat",
                                selectedPresetName = "Flat",
                            )
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("eq_flat_btn"),
                ) {
                    Text("Flat")
                }
                OutlinedButton(
                    onClick = {
                        onUpdateSettings(
                            settings.copy(
                                graphicBandsDb = List(10) { 0f },
                                preampDb = 0f,
                                parametricFilters = emptyList(),
                                bassTuner = BassTunerSettings(),
                                bassBoost = BassBoostSettings(),
                                compressor = CompressorSettings(),
                                limiter = LimiterSettings(),
                                stereo = StereoSettings(),
                                reverb = ReverbSettings(),
                                selectedPresetId = "preset_flat",
                                selectedPresetName = "Flat",
                            )
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("eq_reset_all_btn"),
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reset All")
                }
            }
        }
    }

    // 10-band Graphic EQ Vertical Sliders
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Column(modifier = Modifier.padding(vertical = 14.dp, horizontal = 8.dp)) {
            Text(
                text = "10-Band Graphic Equalizer",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Text(
                text = "Tap any frequency label to reset that band to 0.0 dB",
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                bands.forEachIndexed { idx, gain ->
                    val animatedGain by animateFloatAsState(
                        targetValue = gain,
                        animationSpec = spring(stiffness = 650f, dampingRatio = 0.85f),
                        label = "eq_band_$idx",
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.width(50.dp),
                    ) {
                        Text(
                            text = String.format(Locale.US, "%+.1f", gain),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = if (kotlin.math.abs(gain) > 0.1f) colorScheme.primary else colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        Slider(
                            value = animatedGain,
                            onValueChange = { newVal ->
                                val next = bands.toMutableList()
                                next[idx] = newVal
                                onUpdateSettings(
                                    settings.copy(
                                        graphicBandsDb = next,
                                        selectedPresetId = "preset_custom",
                                        selectedPresetName = "Custom",
                                    )
                                )
                            },
                            valueRange = -12f..12f,
                            modifier = Modifier
                                .graphicsLayer {
                                    rotationZ = 270f
                                    transformOrigin = TransformOrigin(0f, 0f)
                                }
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(
                                        Constraints(
                                            minWidth = constraints.minHeight,
                                            maxWidth = constraints.maxHeight,
                                            minHeight = constraints.minWidth,
                                            maxHeight = constraints.maxWidth,
                                        )
                                    )
                                    layout(placeable.height, placeable.width) {
                                        placeable.place(-placeable.width, 0)
                                    }
                                }
                                .width(170.dp)
                                .height(48.dp)
                                .testTag("eq_band_slider_${GRAPHIC_EQ_LABELS[idx]}"),
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colorScheme.surfaceContainer,
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .clickable {
                                    val next = bands.toMutableList()
                                    next[idx] = 0f
                                    onUpdateSettings(
                                        settings.copy(
                                            graphicBandsDb = next,
                                            selectedPresetId = "preset_custom",
                                            selectedPresetName = "Custom",
                                        )
                                    )
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = GRAPHIC_EQ_LABELS[idx],
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.width(34.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioDspTabContent(
    settings: AdvancedEqSettings,
    telemetry: DspTelemetry,
    onUpdateSettings: (AdvancedEqSettings) -> Unit,
) {
    ParametricEqPanel(
        settings = settings,
        onUpdateFilters = { filters ->
            onUpdateSettings(
                settings.copy(
                    parametricFilters = filters,
                    selectedPresetId = "preset_custom",
                    selectedPresetName = "Custom",
                )
            )
        },
    )
    StudioDspModules(
        settings = settings,
        telemetry = telemetry,
        onUpdateSettings = onUpdateSettings,
    )
}
