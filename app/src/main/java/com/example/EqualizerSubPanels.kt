package com.example

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import java.util.UUID

@Composable
internal fun DspModuleCard(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    testTag: String,
    content: @Composable () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (enabled) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainer,
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) colorScheme.primary.copy(alpha = 0.35f) else colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag(testTag),
                )
            }
            AnimatedVisibility(visible = enabled) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
internal fun LabeledDspSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurface,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.primary,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Module 2: Parametric Equalizer with live graph drag editing, add/delete/toggle, and 7 filter types.
 */
@Composable
fun ParametricEqPanel(
    settings: AdvancedEqSettings,
    onUpdateFilters: (List<ParametricFilter>) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var selectedFilterId by remember(settings.parametricFilters.size) {
        mutableStateOf(settings.parametricFilters.firstOrNull()?.id)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FrequencyResponseGraph(
            settings = settings,
            showAutoEqOverlay = true,
            showParametricHandles = true,
            selectedFilterId = selectedFilterId,
            onSelectFilter = { selectedFilterId = it },
            onDragParametricFilter = { id, newFreq, newGain ->
                val updated = settings.parametricFilters.map { f ->
                    if (f.id == id) {
                        f.copy(
                            frequencyHz = newFreq,
                            gainDb = if (f.type.supportsGain()) newGain else f.gainDb,
                        )
                    } else f
                }
                onUpdateFilters(updated)
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Drag nodes on graph to tune frequency & gain",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(
                onClick = {
                    val newFilter = ParametricFilter(
                        id = UUID.randomUUID().toString(),
                        type = ParametricFilterType.PEAKING,
                        frequencyHz = when (settings.parametricFilters.size % 4) {
                            0 -> 120f
                            1 -> 600f
                            2 -> 2500f
                            else -> 8000f
                        },
                        gainDb = 2.0f,
                        q = 1.41f,
                        enabled = true,
                    )
                    selectedFilterId = newFilter.id
                    onUpdateFilters(settings.parametricFilters + newFilter)
                },
                modifier = Modifier.testTag("add_parametric_filter_btn"),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add Filter")
            }
        }

        if (settings.parametricFilters.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "No parametric filters added yet. Tap Add Filter to create Peaking, Shelf, Pass, Notch, or Band Pass filters.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            settings.parametricFilters.forEachIndexed { index, filter ->
                val isSelected = filter.id == selectedFilterId
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedFilterId = filter.id },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainer,
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (isSelected) colorScheme.secondary else colorScheme.outlineVariant.copy(alpha = 0.35f),
                    ),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Filter ${index + 1} · ${filter.type.label}",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = filter.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateFilters(
                                        settings.parametricFilters.map {
                                            if (it.id == filter.id) it.copy(enabled = checked) else it
                                        }
                                    )
                                },
                            )
                            IconButton(
                                onClick = {
                                    onUpdateFilters(settings.parametricFilters.filterNot { it.id == filter.id })
                                },
                            ) {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = "Delete filter ${index + 1}",
                                    tint = colorScheme.error,
                                )
                            }
                        }

                        // Filter type chips
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ParametricFilterType.entries.forEach { t ->
                                FilterChip(
                                    selected = filter.type == t,
                                    onClick = {
                                        onUpdateFilters(
                                            settings.parametricFilters.map {
                                                if (it.id == filter.id) it.copy(type = t) else it
                                            }
                                        )
                                    },
                                    label = { Text(t.label) },
                                )
                            }
                        }

                        Spacer(Modifier.height(6.dp))
                        val normFreq = BiquadMath.freqToNormalizedX(filter.frequencyHz)
                        LabeledDspSlider(
                            label = "Frequency",
                            valueText = BiquadMath.formatFreq(filter.frequencyHz),
                            value = normFreq,
                            valueRange = 0f..1f,
                            onValueChange = { x ->
                                val freq = BiquadMath.normalizedXToFreq(x)
                                onUpdateFilters(
                                    settings.parametricFilters.map {
                                        if (it.id == filter.id) it.copy(frequencyHz = freq) else it
                                    }
                                )
                            },
                        )

                        if (filter.type.supportsGain()) {
                            LabeledDspSlider(
                                label = "Gain",
                                valueText = String.format(Locale.US, "%+.1f dB", filter.gainDb),
                                value = filter.gainDb,
                                valueRange = -12f..12f,
                                onValueChange = { g ->
                                    onUpdateFilters(
                                        settings.parametricFilters.map {
                                            if (it.id == filter.id) it.copy(gainDb = g) else it
                                        }
                                    )
                                },
                            )
                        }

                        LabeledDspSlider(
                            label = "Q-Factor",
                            valueText = String.format(Locale.US, "%.2f", filter.q),
                            value = filter.q,
                            valueRange = 0.1f..10f,
                            onValueChange = { q ->
                                onUpdateFilters(
                                    settings.parametricFilters.map {
                                        if (it.id == filter.id) it.copy(q = q) else it
                                    }
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Modules 4–9: Bass Tuner, Bass Boost, Compressor, Limiter, Stereo Processing, Reverb.
 */
@Composable
fun StudioDspModules(
    settings: AdvancedEqSettings,
    telemetry: DspTelemetry,
    onUpdateSettings: (AdvancedEqSettings) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Module 4: Bass Tuner
        DspModuleCard(
            title = "Bass Tuner",
            subtitle = "Low-shelf + peaking sub-bass & mid-bass shaping",
            enabled = settings.bassTuner.enabled,
            onToggle = { onUpdateSettings(settings.copy(bassTuner = settings.bassTuner.copy(enabled = it))) },
            testTag = "toggle_bass_tuner",
        ) {
            val bt = settings.bassTuner
            LabeledDspSlider(
                label = "Bass Intensity",
                valueText = "${(bt.intensity * 100).toInt()}%",
                value = bt.intensity,
                valueRange = 0f..1f,
                onValueChange = { onUpdateSettings(settings.copy(bassTuner = bt.copy(intensity = it))) },
            )
            LabeledDspSlider(
                label = "Bass Frequency",
                valueText = "${bt.frequencyHz.toInt()} Hz",
                value = bt.frequencyHz,
                valueRange = 40f..180f,
                onValueChange = { onUpdateSettings(settings.copy(bassTuner = bt.copy(frequencyHz = it))) },
            )
            LabeledDspSlider(
                label = "Bass Width (Q)",
                valueText = String.format(Locale.US, "%.2f", bt.widthQ),
                value = bt.widthQ,
                valueRange = 0.4f..3.0f,
                onValueChange = { onUpdateSettings(settings.copy(bassTuner = bt.copy(widthQ = it))) },
            )
            LabeledDspSlider(
                label = "Sub-Bass Enhancement",
                valueText = String.format(Locale.US, "%+.1f dB", bt.subBassDb),
                value = bt.subBassDb,
                valueRange = -6f..9f,
                onValueChange = { onUpdateSettings(settings.copy(bassTuner = bt.copy(subBassDb = it))) },
            )
            LabeledDspSlider(
                label = "Mid-Bass Enhancement",
                valueText = String.format(Locale.US, "%+.1f dB", bt.midBassDb),
                value = bt.midBassDb,
                valueRange = -6f..9f,
                onValueChange = { onUpdateSettings(settings.copy(bassTuner = bt.copy(midBassDb = it))) },
            )
        }

        // Module 5: Bass Boost
        DspModuleCard(
            title = "Bass Boost",
            subtitle = "Independent low-shelf boost outside graphic EQ",
            enabled = settings.bassBoost.enabled,
            onToggle = { onUpdateSettings(settings.copy(bassBoost = settings.bassBoost.copy(enabled = it))) },
            testTag = "toggle_bass_boost",
        ) {
            val bb = settings.bassBoost
            LabeledDspSlider(
                label = "Intensity",
                valueText = "${(bb.intensity * 100).toInt()}%",
                value = bb.intensity,
                valueRange = 0f..1f,
                onValueChange = { onUpdateSettings(settings.copy(bassBoost = bb.copy(intensity = it))) },
            )
            LabeledDspSlider(
                label = "Gain",
                valueText = String.format(Locale.US, "+%.1f dB", bb.gainDb),
                value = bb.gainDb,
                valueRange = 0f..12f,
                onValueChange = { onUpdateSettings(settings.copy(bassBoost = bb.copy(gainDb = it))) },
            )
            LabeledDspSlider(
                label = "Frequency",
                valueText = "${bb.frequencyHz.toInt()} Hz",
                value = bb.frequencyHz,
                valueRange = 40f..160f,
                onValueChange = { onUpdateSettings(settings.copy(bassBoost = bb.copy(frequencyHz = it))) },
            )
        }

        // Module 6: Compressor
        DspModuleCard(
            title = "Compressor",
            subtitle = "Dynamic range control with live gain reduction",
            enabled = settings.compressor.enabled,
            onToggle = { onUpdateSettings(settings.copy(compressor = settings.compressor.copy(enabled = it))) },
            testTag = "toggle_compressor",
        ) {
            val c = settings.compressor
            GainReductionMeter(gainReductionDb = telemetry.gainReductionDb)
            Spacer(Modifier.height(10.dp))
            LabeledDspSlider(
                label = "Threshold",
                valueText = String.format(Locale.US, "%.1f dB", c.thresholdDb),
                value = c.thresholdDb,
                valueRange = -40f..0f,
                onValueChange = { onUpdateSettings(settings.copy(compressor = c.copy(thresholdDb = it))) },
            )
            LabeledDspSlider(
                label = "Ratio",
                valueText = String.format(Locale.US, "%.1f : 1", c.ratio),
                value = c.ratio,
                valueRange = 1f..20f,
                onValueChange = { onUpdateSettings(settings.copy(compressor = c.copy(ratio = it))) },
            )
            LabeledDspSlider(
                label = "Attack",
                valueText = "${c.attackMs.toInt()} ms",
                value = c.attackMs,
                valueRange = 1f..200f,
                onValueChange = { onUpdateSettings(settings.copy(compressor = c.copy(attackMs = it))) },
            )
            LabeledDspSlider(
                label = "Release",
                valueText = "${c.releaseMs.toInt()} ms",
                value = c.releaseMs,
                valueRange = 20f..1000f,
                onValueChange = { onUpdateSettings(settings.copy(compressor = c.copy(releaseMs = it))) },
            )
            LabeledDspSlider(
                label = "Soft Knee",
                valueText = String.format(Locale.US, "%.1f dB", c.kneeDb),
                value = c.kneeDb,
                valueRange = 0f..24f,
                onValueChange = { onUpdateSettings(settings.copy(compressor = c.copy(kneeDb = it))) },
            )
            LabeledDspSlider(
                label = "Makeup Gain",
                valueText = String.format(Locale.US, "+%.1f dB", c.makeupGainDb),
                value = c.makeupGainDb,
                valueRange = 0f..18f,
                onValueChange = { onUpdateSettings(settings.copy(compressor = c.copy(makeupGainDb = it))) },
            )
        }

        // Module 7: Limiter
        DspModuleCard(
            title = "Limiter",
            subtitle = "Anti-clipping ceiling & peak safety guard",
            enabled = settings.limiter.enabled,
            onToggle = { onUpdateSettings(settings.copy(limiter = settings.limiter.copy(enabled = it))) },
            testTag = "toggle_limiter",
        ) {
            val l = settings.limiter
            LabeledDspSlider(
                label = "Threshold",
                valueText = String.format(Locale.US, "%.1f dB", l.thresholdDb),
                value = l.thresholdDb,
                valueRange = -12f..0f,
                onValueChange = { onUpdateSettings(settings.copy(limiter = l.copy(thresholdDb = it))) },
            )
            LabeledDspSlider(
                label = "Ceiling",
                valueText = String.format(Locale.US, "%.1f dB", l.ceilingDb),
                value = l.ceilingDb,
                valueRange = -6f..0f,
                onValueChange = { onUpdateSettings(settings.copy(limiter = l.copy(ceilingDb = it))) },
            )
            LabeledDspSlider(
                label = "Release",
                valueText = "${l.releaseMs.toInt()} ms",
                value = l.releaseMs,
                valueRange = 10f..500f,
                onValueChange = { onUpdateSettings(settings.copy(limiter = l.copy(releaseMs = it))) },
            )
        }

        // Module 8: Stereo Processing
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
            border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.4f)),
        ) {
            val st = settings.stereo
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Stereo Processing",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface,
                )
                Text(
                    text = "Mid-side width, L/R balance & mono compatibility",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = st.mode == StereoMode.STEREO,
                        onClick = { onUpdateSettings(settings.copy(stereo = st.copy(mode = StereoMode.STEREO))) },
                        label = { Text("Stereo") },
                    )
                    FilterChip(
                        selected = st.mode == StereoMode.MONO,
                        onClick = { onUpdateSettings(settings.copy(stereo = st.copy(mode = StereoMode.MONO))) },
                        label = { Text("Mono") },
                    )
                    FilterChip(
                        selected = st.midSideEnabled,
                        onClick = {
                            onUpdateSettings(settings.copy(stereo = st.copy(midSideEnabled = !st.midSideEnabled)))
                        },
                        label = { Text("Mid-Side") },
                    )
                }
                Spacer(Modifier.height(8.dp))
                LabeledDspSlider(
                    label = "Stereo Width",
                    valueText = "${(st.width * 100).toInt()}%",
                    value = st.width,
                    valueRange = 0f..2f,
                    onValueChange = { onUpdateSettings(settings.copy(stereo = st.copy(width = it))) },
                )
                LabeledDspSlider(
                    label = "L / R Balance",
                    valueText = when {
                        st.balance < -0.02f -> String.format(Locale.US, "L %.0f%%", -st.balance * 100)
                        st.balance > 0.02f -> String.format(Locale.US, "R %.0f%%", st.balance * 100)
                        else -> "Center"
                    },
                    value = st.balance,
                    valueRange = -1f..1f,
                    onValueChange = { onUpdateSettings(settings.copy(stereo = st.copy(balance = it))) },
                )
            }
        }

        // Module 9: Reverb
        DspModuleCard(
            title = "Reverb",
            subtitle = "Stereo algorithmic chamber (Freeverb / Convolver)",
            enabled = settings.reverb.enabled,
            onToggle = { onUpdateSettings(settings.copy(reverb = settings.reverb.copy(enabled = it))) },
            testTag = "toggle_reverb",
        ) {
            val rv = settings.reverb
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReverbPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = rv.preset == preset,
                        onClick = {
                            onUpdateSettings(
                                settings.copy(
                                    reverb = if (preset == ReverbPreset.CUSTOM) {
                                        rv.copy(preset = preset)
                                    } else {
                                        rv.copy(
                                            preset = preset,
                                            roomSize = preset.roomSize,
                                            wet = preset.wet,
                                            dry = preset.dry,
                                            decay = preset.decay,
                                            damping = preset.damping,
                                        )
                                    }
                                )
                            )
                        },
                        label = { Text(preset.label) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            LabeledDspSlider(
                label = "Room Size",
                valueText = "${(rv.roomSize * 100).toInt()}%",
                value = rv.roomSize,
                valueRange = 0f..1f,
                onValueChange = {
                    onUpdateSettings(settings.copy(reverb = rv.copy(roomSize = it, preset = ReverbPreset.CUSTOM)))
                },
            )
            LabeledDspSlider(
                label = "Wet Level",
                valueText = "${(rv.wet * 100).toInt()}%",
                value = rv.wet,
                valueRange = 0f..1f,
                onValueChange = {
                    onUpdateSettings(settings.copy(reverb = rv.copy(wet = it, preset = ReverbPreset.CUSTOM)))
                },
            )
            LabeledDspSlider(
                label = "Dry Level",
                valueText = "${(rv.dry * 100).toInt()}%",
                value = rv.dry,
                valueRange = 0f..1f,
                onValueChange = {
                    onUpdateSettings(settings.copy(reverb = rv.copy(dry = it, preset = ReverbPreset.CUSTOM)))
                },
            )
            LabeledDspSlider(
                label = "Decay",
                valueText = "${(rv.decay * 100).toInt()}%",
                value = rv.decay,
                valueRange = 0f..1f,
                onValueChange = {
                    onUpdateSettings(settings.copy(reverb = rv.copy(decay = it, preset = ReverbPreset.CUSTOM)))
                },
            )
            LabeledDspSlider(
                label = "Damping",
                valueText = "${(rv.damping * 100).toInt()}%",
                value = rv.damping,
                valueRange = 0f..1f,
                onValueChange = {
                    onUpdateSettings(settings.copy(reverb = rv.copy(damping = it, preset = ReverbPreset.CUSTOM)))
                },
            )
        }
    }
}

/**
 * Modules 3 & 12: AutoEQ Headphone Correction & scalable profile management.
 * Never fabricates headphone measurements. Communicates unavailability honestly and supports
 * importing genuine AutoEQ ParametricEQ.txt or StreamHub JSON profiles.
 */
@Composable
fun HeadphonesAutoEqTab(
    settings: AdvancedEqSettings,
    profiles: List<HeadphoneProfile>,
    onToggleAutoEq: (Boolean) -> Unit,
    onSelectProfile: (HeadphoneProfile) -> Unit,
    onClearProfile: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onCreateCustomProfile: (manufacturer: String, model: String) -> Unit,
    onImportAutoEqClick: () -> Unit,
    onExportProfilesClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var searchQuery by remember { mutableStateOf("") }
    var selectedManufacturer by remember { mutableStateOf("All") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }

    val filtered = remember(profiles, searchQuery, selectedManufacturer, favoritesOnly) {
        profiles.filter { p ->
            val matchFav = !favoritesOnly || p.isFavorite
            val matchMfg = selectedManufacturer == "All" ||
                p.manufacturer.equals(selectedManufacturer, ignoreCase = true) ||
                (selectedManufacturer == "Custom" && p.isCustom)
            val q = searchQuery.trim().lowercase(Locale.US)
            val matchQuery = q.isEmpty() ||
                p.manufacturer.lowercase(Locale.US).contains(q) ||
                p.model.lowercase(Locale.US).contains(q)
            matchFav && matchMfg && matchQuery
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Active AutoEQ card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
            border = BorderStroke(1.dp, colorScheme.secondary.copy(alpha = if (settings.autoEqEnabled) 0.5f else 0.2f)),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Headphones,
                        contentDescription = null,
                        tint = colorScheme.secondary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AutoEQ Correction",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = if (settings.selectedHeadphoneName.isNotBlank()) {
                                "${settings.selectedHeadphoneName} · ${settings.autoEqFilters.size} filters"
                            } else {
                                "No measurement profile selected"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Switch(
                        checked = settings.autoEqEnabled,
                        onCheckedChange = onToggleAutoEq,
                        modifier = Modifier.testTag("toggle_autoeq"),
                    )
                }

                if (settings.autoEqEnabled && settings.autoEqFilters.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = String.format(
                            Locale.US,
                            "Correction Preamp: %+.1f dB · Combines cleanly with manual Graphic/Parametric EQ",
                            settings.autoEqPreampDb,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.secondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onClearProfile) {
                        Text("Clear Selected Profile")
                    }
                }
            }
        }

        // Honest measurement transparency banner
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = null,
                    tint = colorScheme.secondary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Genuine measurements only: StreamHub does not bundle invented headphone curves. Import official AutoEQ ParametricEQ.txt or StreamHub JSON files, or create your own profile.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }

        // Import / Export / Create actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = onImportAutoEqClick,
                modifier = Modifier
                    .weight(1f)
                    .testTag("import_autoeq_btn"),
            ) {
                Icon(Icons.Outlined.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Import", maxLines = 1)
            }
            OutlinedButton(
                onClick = onExportProfilesClick,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Export", maxLines = 1)
            }
            OutlinedButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("New", maxLines = 1)
            }
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Search manufacturer or model") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("headphone_search_input"),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = favoritesOnly,
                onClick = { favoritesOnly = !favoritesOnly },
                label = { Text("Favorites") },
            )
            AdvancedEqRepository.MANUFACTURERS.forEach { mfg ->
                FilterChip(
                    selected = selectedManufacturer == mfg,
                    onClick = { selectedManufacturer = mfg },
                    label = { Text(mfg) },
                )
            }
        }

        if (filtered.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Outlined.Headphones,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (profiles.isEmpty()) {
                            "No headphone profiles imported yet"
                        } else {
                            "No matching profile available for \"$selectedManufacturer\""
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Tap Import to load an AutoEQ ParametricEQ.txt file from your device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            filtered.forEach { profile ->
                val isActive = profile.id == settings.selectedHeadphoneId
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectProfile(profile) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isActive) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = profile.displayName,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isActive) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = "Active profile",
                                        tint = colorScheme.secondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                text = "${profile.source} · ${profile.filters.size} filters · Preamp ${String.format(Locale.US, "%+.1f dB", profile.preampDb)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onToggleFavorite(profile.id) }) {
                            Icon(
                                imageVector = if (profile.isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = if (profile.isFavorite) "Remove from favorites" else "Add to favorites",
                                tint = if (profile.isFavorite) colorScheme.primary else colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onDeleteProfile(profile.id) }) {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                contentDescription = "Delete headphone profile",
                                tint = colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var mfg by remember { mutableStateOf("") }
        var model by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Create Custom Headphone") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Saves your current Parametric EQ filters as a reusable headphone profile.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = mfg,
                        onValueChange = { mfg = it },
                        label = { Text("Manufacturer") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("Model") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (model.isNotBlank()) {
                            onCreateCustomProfile(mfg.trim(), model.trim())
                            showCreateDialog = false
                        }
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") }
            },
        )
    }
}
