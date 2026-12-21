package com.example

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Interactive logarithmic frequency response graph (20 Hz - 20 kHz, -15 dB to +15 dB).
 * Reflects the exact combined BiquadMath DSP curve and optionally shows a dashed AutoEQ
 * target curve + draggable Parametric EQ control points.
 */
@Composable
fun FrequencyResponseGraph(
    settings: AdvancedEqSettings,
    modifier: Modifier = Modifier,
    showAutoEqOverlay: Boolean = true,
    showParametricHandles: Boolean = false,
    selectedFilterId: String? = null,
    onSelectFilter: ((String) -> Unit)? = null,
    onDragParametricFilter: ((id: String, freqHz: Float, gainDb: Float) -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val primary = colorScheme.primary
    val secondary = colorScheme.secondary
    val tertiary = colorScheme.tertiary
    val outline = colorScheme.outlineVariant.copy(alpha = 0.45f)
    val zeroLineColor = colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    val bgTop = colorScheme.surfaceContainerLow
    val bgBottom = colorScheme.surfaceContainerLowest

    val minDb = -15f
    val maxDb = 15f
    val latestSettings by rememberUpdatedState(settings)
    val latestOnDrag by rememberUpdatedState(onDragParametricFilter)
    val latestOnSelect by rememberUpdatedState(onSelectFilter)

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var draggingFilterId by remember { mutableStateOf<String?>(null) }

    val freqMarks = remember { listOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f) }
    val dbMarks = remember { listOf(12f, 6f, 0f, -6f, -12f) }

    val interactionModifier = if (showParametricHandles && onDragParametricFilter != null) {
        Modifier
            .onSizeChanged { canvasSize = it }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = canvasSize.width.toFloat().coerceAtLeast(1f)
                    val h = canvasSize.height.toFloat().coerceAtLeast(1f)
                    val padX = 16.dp.toPx()
                    val padY = 16.dp.toPx()
                    val innerW = (w - padX * 2).coerceAtLeast(1f)
                    val innerH = (h - padY * 2).coerceAtLeast(1f)
                    val hitRadius = 28.dp.toPx()
                    val closest = latestSettings.parametricFilters.minByOrNull { f ->
                        val fx = padX + BiquadMath.freqToNormalizedX(f.frequencyHz) * innerW
                        val fy = padY + ((maxDb - f.gainDb.coerceIn(minDb, maxDb)) / (maxDb - minDb)) * innerH
                        hypot(offset.x - fx, offset.y - fy)
                    }
                    if (closest != null) {
                        val fx = padX + BiquadMath.freqToNormalizedX(closest.frequencyHz) * innerW
                        val fy = padY + ((maxDb - closest.gainDb.coerceIn(minDb, maxDb)) / (maxDb - minDb)) * innerH
                        if (hypot(offset.x - fx, offset.y - fy) <= hitRadius) {
                            latestOnSelect?.invoke(closest.id)
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { start ->
                        val w = canvasSize.width.toFloat().coerceAtLeast(1f)
                        val h = canvasSize.height.toFloat().coerceAtLeast(1f)
                        val padX = 16.dp.toPx()
                        val padY = 16.dp.toPx()
                        val innerW = (w - padX * 2).coerceAtLeast(1f)
                        val innerH = (h - padY * 2).coerceAtLeast(1f)
                        val hitRadius = 32.dp.toPx()
                        val closest = latestSettings.parametricFilters.minByOrNull { f ->
                            val fx = padX + BiquadMath.freqToNormalizedX(f.frequencyHz) * innerW
                            val fy = padY + ((maxDb - f.gainDb.coerceIn(minDb, maxDb)) / (maxDb - minDb)) * innerH
                            hypot(start.x - fx, start.y - fy)
                        }
                        if (closest != null) {
                            val fx = padX + BiquadMath.freqToNormalizedX(closest.frequencyHz) * innerW
                            val fy = padY + ((maxDb - closest.gainDb.coerceIn(minDb, maxDb)) / (maxDb - minDb)) * innerH
                            if (hypot(start.x - fx, start.y - fy) <= hitRadius) {
                                draggingFilterId = closest.id
                                latestOnSelect?.invoke(closest.id)
                            }
                        }
                    },
                    onDragEnd = { draggingFilterId = null },
                    onDragCancel = { draggingFilterId = null },
                    onDrag = { change, _ ->
                        val id = draggingFilterId ?: return@detectDragGestures
                        change.consume()
                        val w = canvasSize.width.toFloat().coerceAtLeast(1f)
                        val h = canvasSize.height.toFloat().coerceAtLeast(1f)
                        val padX = 16.dp.toPx()
                        val padY = 16.dp.toPx()
                        val innerW = (w - padX * 2).coerceAtLeast(1f)
                        val innerH = (h - padY * 2).coerceAtLeast(1f)
                        val normX = ((change.position.x - padX) / innerW).coerceIn(0f, 1f)
                        val normY = ((change.position.y - padY) / innerH).coerceIn(0f, 1f)
                        val newFreq = BiquadMath.normalizedXToFreq(normX)
                        val newGain = (maxDb - normY * (maxDb - minDb)).coerceIn(-12f, 12f)
                        latestOnDrag?.invoke(id, newFreq, newGain)
                    },
                )
            }
    } else {
        Modifier
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
            .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(top = 8.dp, bottom = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp)
                .semantics { contentDescription = "Frequency response graph from 20 Hz to 20 kHz" }
                .then(interactionModifier),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val padX = 16.dp.toPx()
                val padY = 16.dp.toPx()
                val innerW = (size.width - padX * 2).coerceAtLeast(1f)
                val innerH = (size.height - padY * 2).coerceAtLeast(1f)
                val zeroY = padY + innerH * 0.5f

                fun dbToY(db: Float): Float =
                    padY + ((maxDb - db.coerceIn(minDb, maxDb)) / (maxDb - minDb)) * innerH

                // Horizontal dB grid
                dbMarks.forEach { db ->
                    val y = dbToY(db)
                    drawLine(
                        color = if (db == 0f) zeroLineColor else outline,
                        start = Offset(padX, y),
                        end = Offset(padX + innerW, y),
                        strokeWidth = if (db == 0f) 1.5f else 1f,
                    )
                }

                // Vertical log frequency grid
                freqMarks.forEach { freq ->
                    val x = padX + BiquadMath.freqToNormalizedX(freq) * innerW
                    drawLine(
                        color = outline.copy(alpha = 0.5f),
                        start = Offset(x, padY),
                        end = Offset(x, padY + innerH),
                        strokeWidth = 1f,
                    )
                }

                val samples = 112
                // Dashed AutoEQ target curve overlay
                if (showAutoEqOverlay && settings.autoEqEnabled && settings.autoEqFilters.isNotEmpty()) {
                    val autoPath = Path()
                    for (i in 0..samples) {
                        val t = i.toFloat() / samples
                        val f = BiquadMath.normalizedXToFreq(t)
                        val db = BiquadMath.autoEqCurveDb(settings.autoEqPreampDb, settings.autoEqFilters, f)
                        val x = padX + t * innerW
                        val y = dbToY(db)
                        if (i == 0) autoPath.moveTo(x, y) else autoPath.lineTo(x, y)
                    }
                    drawPath(
                        path = autoPath,
                        color = secondary.copy(alpha = 0.8f),
                        style = Stroke(
                            width = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                            cap = StrokeCap.Round,
                        ),
                    )
                }

                // Combined response curve
                val curvePath = Path()
                val fillPath = Path()
                for (i in 0..samples) {
                    val t = i.toFloat() / samples
                    val f = BiquadMath.normalizedXToFreq(t)
                    val db = BiquadMath.combinedMagnitudeDb(settings, f)
                    val x = padX + t * innerW
                    val y = dbToY(db)
                    if (i == 0) {
                        curvePath.moveTo(x, y)
                        fillPath.moveTo(x, zeroY)
                        fillPath.lineTo(x, y)
                    } else {
                        curvePath.lineTo(x, y)
                        fillPath.lineTo(x, y)
                    }
                }
                fillPath.lineTo(padX + innerW, zeroY)
                fillPath.close()

                val curveColor = if (settings.enabled) primary else colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(curveColor.copy(alpha = 0.28f), curveColor.copy(alpha = 0.02f)),
                        startY = padY,
                        endY = padY + innerH,
                    ),
                )
                drawPath(
                    path = curvePath,
                    color = curveColor,
                    style = Stroke(
                        width = 2.5.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )

                // Draggable Parametric EQ control nodes
                if (showParametricHandles) {
                    settings.parametricFilters.forEachIndexed { idx, filter ->
                        val fx = padX + BiquadMath.freqToNormalizedX(filter.frequencyHz) * innerW
                        val fy = dbToY(if (filter.type.supportsGain()) filter.gainDb else 0f)
                        val isSelected = filter.id == selectedFilterId || filter.id == draggingFilterId
                        val nodeColor = when {
                            !filter.enabled -> colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            isSelected -> tertiary
                            else -> secondary
                        }
                        if (isSelected) {
                            drawCircle(
                                color = nodeColor.copy(alpha = 0.28f),
                                radius = 14.dp.toPx(),
                                center = Offset(fx, fy),
                            )
                        }
                        drawCircle(
                            color = colorScheme.surfaceContainerLowest,
                            radius = (if (isSelected) 9 else 7).dp.toPx(),
                            center = Offset(fx, fy),
                        )
                        drawCircle(
                            color = nodeColor,
                            radius = (if (isSelected) 9 else 7).dp.toPx(),
                            center = Offset(fx, fy),
                            style = Stroke(width = 2.5.dp.toPx()),
                        )
                        drawCircle(
                            color = nodeColor,
                            radius = 2.5.dp.toPx(),
                            center = Offset(fx, fy),
                        )
                    }
                }
            }

            // Corner dB scale labels
            Text(
                text = "+12 dB",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 2.dp),
            )
            Text(
                text = "-12 dB",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 10.dp, bottom = 2.dp),
            )
            if (showAutoEqOverlay && settings.autoEqEnabled && settings.autoEqFilters.isNotEmpty()) {
                Text(
                    text = "Dashed: AutoEQ",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = secondary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 10.dp, top = 2.dp),
                )
            }
        }

        // Frequency axis labels
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            listOf("31", "125", "500", "2k", "8k", "16k").forEach { lbl ->
                Text(
                    text = lbl,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
    }
}

/**
 * Real-time spectrum / bars / waveform visualizer driven strictly by live PCM FFT or
 * Web Audio AnalyserNode telemetry. Never displays fabricated or simulated waves.
 */
@Composable
fun RealtimeAudioVisualizer(
    telemetry: DspTelemetry,
    style: VisualizerStyle,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val primary = colorScheme.primary
    val secondary = colorScheme.secondary
    val tertiary = colorScheme.tertiary

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colorScheme.surfaceContainerLowest)
            .border(
                width = 1.dp,
                color = if (telemetry.bassEnergy > 0.4f && telemetry.isLive) {
                    primary.copy(alpha = (0.35f + telemetry.bassEnergy * 0.45f).coerceIn(0.35f, 0.85f))
                } else {
                    colorScheme.outlineVariant.copy(alpha = 0.4f)
                },
                shape = RoundedCornerShape(14.dp),
            )
            .semantics { contentDescription = "Live audio ${style.label.lowercase()} visualizer" },
        contentAlignment = Alignment.Center,
    ) {
        when {
            telemetry.webCorsBlocked -> {
                Text(
                    text = "Visualizer & Web DSP blocked by stream CORS policy",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            !telemetry.isLive || (style == VisualizerStyle.WAVEFORM && telemetry.waveform.isEmpty()) ||
                (style != VisualizerStyle.WAVEFORM && telemetry.spectrum.isEmpty()) -> {
                Text(
                    text = "Play audio to see live ${style.label.lowercase()} telemetry",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                )
            }
            else -> {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    when (style) {
                        VisualizerStyle.BARS -> {
                            val bins = telemetry.spectrum
                            val count = bins.size.coerceAtLeast(1)
                            val gap = 2.dp.toPx()
                            val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
                            bins.forEachIndexed { i, v ->
                                val mag = v.coerceIn(0.02f, 1f)
                                val bh = mag * size.height
                                val x = i * (barW + gap)
                                val y = size.height - bh
                                val barColor = if (i < count / 5) {
                                    primary.copy(alpha = 0.7f + 0.3f * telemetry.bassEnergy)
                                } else {
                                    secondary
                                }
                                drawRoundRect(
                                    brush = Brush.verticalGradient(
                                        listOf(tertiary, barColor),
                                        startY = y,
                                        endY = size.height,
                                    ),
                                    topLeft = Offset(x, y),
                                    size = Size(barW, bh),
                                    cornerRadius = CornerRadius(barW * 0.4f, barW * 0.4f),
                                )
                            }
                        }
                        VisualizerStyle.SPECTRUM -> {
                            val bins = telemetry.spectrum
                            val count = bins.size.coerceAtLeast(2)
                            val linePath = Path()
                            val fillPath = Path()
                            bins.forEachIndexed { i, v ->
                                val x = i.toFloat() / (count - 1) * size.width
                                val y = size.height - v.coerceIn(0f, 1f) * size.height
                                if (i == 0) {
                                    linePath.moveTo(x, y)
                                    fillPath.moveTo(x, size.height)
                                    fillPath.lineTo(x, y)
                                } else {
                                    linePath.lineTo(x, y)
                                    fillPath.lineTo(x, y)
                                }
                            }
                            fillPath.lineTo(size.width, size.height)
                            fillPath.close()
                            drawPath(
                                path = fillPath,
                                brush = Brush.verticalGradient(
                                    listOf(primary.copy(alpha = 0.45f), secondary.copy(alpha = 0.05f)),
                                ),
                            )
                            drawPath(
                                path = linePath,
                                color = primary,
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                        VisualizerStyle.WAVEFORM -> {
                            val wave = telemetry.waveform
                            val count = wave.size.coerceAtLeast(2)
                            val midY = size.height * 0.5f
                            drawLine(
                                color = colorScheme.outlineVariant.copy(alpha = 0.35f),
                                start = Offset(0f, midY),
                                end = Offset(size.width, midY),
                                strokeWidth = 1f,
                            )
                            val path = Path()
                            wave.forEachIndexed { i, s ->
                                val x = i.toFloat() / (count - 1) * size.width
                                val y = midY - s.coerceIn(-1f, 1f) * (size.height * 0.46f)
                                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(
                                path = path,
                                color = secondary,
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                    }
                }
            }
        }

        // Peak dB & bass pulse indicator
        if (telemetry.isLive) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = String.format(Locale.US, "PK %.1f dB", telemetry.peakDb),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
                    color = if (telemetry.peakDb > -1.0f) colorScheme.error else colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Live compressor gain-reduction meter bar.
 */
@Composable
fun GainReductionMeter(
    gainReductionDb: Float,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val grAbs = abs(min(0f, gainReductionDb)).coerceIn(0f, 24f)
    val fraction = grAbs / 24f
    val barColor = if (grAbs > 8f) colorScheme.error else colorScheme.tertiary

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Gain Reduction",
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurfaceVariant,
            )
            Text(
                text = String.format(Locale.US, "%.1f dB", if (grAbs < 0.05f) 0f else -grAbs),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (grAbs > 0.2f) barColor else colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(colorScheme.surfaceContainerLowest),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(max(0.0f, fraction))
                    .height(10.dp)
                    .align(Alignment.CenterEnd)
                    .clip(RoundedCornerShape(5.dp))
                    .background(barColor),
            )
        }
    }
}
