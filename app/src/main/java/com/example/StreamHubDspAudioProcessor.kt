package com.example

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Real-time 16-bit PCM DSP processor attached to ExoPlayer's DefaultAudioSink.
 * Runs the full ordered chain without relying on OEM 5-band AudioEffect APIs:
 * Preamp -> 10-band Graphic EQ -> Parametric EQ -> AutoEQ -> Bass Tuner -> Bass Boost
 * -> Compressor -> Limiter -> Stereo (Mono/M-S Width/Balance) -> Reverb -> Analyser.
 *
 * Uses pure math + java.nio (no Android UI/Handler dependencies) so it can be unit-tested
 * directly on the JVM.
 */
@OptIn(UnstableApi::class)
class StreamHubDspAudioProcessor : BaseAudioProcessor() {

    private class BiquadStage(val maxChannels: Int = 2) {
        var coeffs: BiquadMath.Coeffs = BiquadMath.IDENTITY
        private val z1 = DoubleArray(maxChannels)
        private val z2 = DoubleArray(maxChannels)

        fun reset() {
            z1.fill(0.0)
            z2.fill(0.0)
        }

        fun processSample(x: Double, ch: Int): Double {
            if (coeffs === BiquadMath.IDENTITY) return x
            val y = coeffs.b0 * x + z1[ch]
            z1[ch] = coeffs.b1 * x - coeffs.a1 * y + z2[ch]
            z2[ch] = coeffs.b2 * x - coeffs.a2 * y
            // Guard against NaN / denormals
            if (!y.isFinite()) {
                z1[ch] = 0.0
                z2[ch] = 0.0
                return 0.0
            }
            if (abs(z1[ch]) < 1e-18) z1[ch] = 0.0
            if (abs(z2[ch]) < 1e-18) z2[ch] = 0.0
            return y
        }
    }

    private class CombFilter(size: Int) {
        private val buffer = FloatArray(max(1, size))
        private var index = 0
        private var filterStore = 0f

        fun reset() {
            buffer.fill(0f)
            index = 0
            filterStore = 0f
        }

        fun process(input: Float, feedback: Float, damp1: Float, damp2: Float): Float {
            val output = buffer[index]
            filterStore = output * damp2 + filterStore * damp1
            val next = input + filterStore * feedback
            buffer[index] = if (next.isFinite()) next else 0f
            index++
            if (index >= buffer.size) index = 0
            return output
        }
    }

    private class AllpassFilter(size: Int) {
        private val buffer = FloatArray(max(1, size))
        private var index = 0

        fun reset() {
            buffer.fill(0f)
            index = 0
        }

        fun process(input: Float): Float {
            val bufOut = buffer[index]
            val output = -input + bufOut
            val next = input + bufOut * 0.5f
            buffer[index] = if (next.isFinite()) next else 0f
            index++
            if (index >= buffer.size) index = 0
            return output
        }
    }

    @Volatile
    private var pendingSettings: AdvancedEqSettings = AdvancedEqSettings()

    private val pendingVersion = AtomicInteger(0)

    @Volatile
    private var visualizerActive: Boolean = false

    private var appliedVersion: Int = -1
    private var activeSettings: AdvancedEqSettings = AdvancedEqSettings()

    private var sampleRate = 48000
    private var channelCount = 2

    // Filter stages (audio thread only)
    private val graphicStages = Array(10) { BiquadStage(2) }
    private var parametricStages: Array<BiquadStage> = emptyArray()
    private var autoEqStages: Array<BiquadStage> = emptyArray()
    private val bassTunerLowShelf = BiquadStage(2)
    private val bassTunerPeak = BiquadStage(2)
    private val bassBoostLowShelf = BiquadStage(2)

    // Smoothed linear scalars (audio thread only)
    private var currentPreampLin = 1.0
    private var targetPreampLin = 1.0
    private var currentBalance = 0.0
    private var targetBalance = 0.0
    private var currentWidth = 1.0
    private var targetWidth = 1.0
    private var currentWet = 0f
    private var currentDry = 1f

    // Dynamics state (audio thread only)
    private var compEnvelope = 0.0
    private var compGainLin = 1.0
    private var compGainReductionDb = 0f
    private var limiterGainLin = 1.0

    // Reverb (Freeverb-style tuned stereo comb + allpass bank)
    private var reverbSampleRate = 0
    private var combL: Array<CombFilter> = emptyArray()
    private var combR: Array<CombFilter> = emptyArray()
    private var allpassL: Array<AllpassFilter> = emptyArray()
    private var allpassR: Array<AllpassFilter> = emptyArray()

    // Analyser state (512-point real FFT)
    private val fftSize = 512
    private val spectrumBins = 48
    private val waveformSamples = 96
    private val analyserRing = FloatArray(fftSize)
    private var analyserWriteIdx = 0
    private val fftReal = DoubleArray(fftSize)
    private val fftImag = DoubleArray(fftSize)
    private val hannWindow = DoubleArray(fftSize) { i ->
        0.5 * (1.0 - kotlin.math.cos(2.0 * kotlin.math.PI * i / (fftSize - 1)))
    }
    private val smoothedSpectrum = FloatArray(spectrumBins)
    private var lastTelemetryNs = 0L
    private var blockPeakAbs = 0f
    private var minGainReductionDb = 0f

    private val _telemetry = MutableStateFlow(DspTelemetry())
    val telemetry: StateFlow<DspTelemetry> = _telemetry.asStateFlow()

    fun updateSettings(settings: AdvancedEqSettings) {
        pendingSettings = settings
        pendingVersion.incrementAndGet()
    }

    fun setVisualizerActive(active: Boolean) {
        visualizerActive = active
        if (!active) {
            _telemetry.value = _telemetry.value.copy(isLive = false)
        }
    }

    fun currentGainReductionDb(): Float = compGainReductionDb

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioFormat.NOT_SET
        }
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_24BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_32BIT
        if (!supported) {
            return AudioFormat.NOT_SET
        }
        // Always output universal 16-bit PCM so DefaultAudioSink & every AudioTrack accept it cleanly
        return AudioFormat(
            inputAudioFormat.sampleRate,
            inputAudioFormat.channelCount,
            C.ENCODING_PCM_16BIT,
        )
    }

    override fun onFlush() {
        sampleRate = if (inputAudioFormat.sampleRate > 0) inputAudioFormat.sampleRate else 48000
        channelCount = if (inputAudioFormat.channelCount > 0) inputAudioFormat.channelCount else 2
        resetFilterStates()
        initReverbIfNeeded(sampleRate)
        appliedVersion = -1
        rebuildStagesIfNeeded()
        compEnvelope = 0.0
        compGainLin = 1.0
        compGainReductionDb = 0f
        limiterGainLin = 1.0
        blockPeakAbs = 0f
        minGainReductionDb = 0f
        analyserRing.fill(0f)
        analyserWriteIdx = 0
        smoothedSpectrum.fill(0f)
    }

    override fun onReset() {
        resetFilterStates()
        combL.forEach { it.reset() }
        combR.forEach { it.reset() }
        allpassL.forEach { it.reset() }
        allpassR.forEach { it.reset() }
        analyserRing.fill(0f)
        smoothedSpectrum.fill(0f)
        compEnvelope = 0.0
        compGainLin = 1.0
        compGainReductionDb = 0f
        limiterGainLin = 1.0
        appliedVersion = -1
        _telemetry.value = DspTelemetry()
    }

    private fun resetFilterStates() {
        graphicStages.forEach { it.reset() }
        parametricStages.forEach { it.reset() }
        autoEqStages.forEach { it.reset() }
        bassTunerLowShelf.reset()
        bassTunerPeak.reset()
        bassBoostLowShelf.reset()
    }

    private fun initReverbIfNeeded(sr: Int) {
        if (reverbSampleRate == sr && combL.isNotEmpty()) return
        reverbSampleRate = sr
        val scale = sr / 44100.0
        val combTunings = intArrayOf(1116, 1188, 1277, 1356)
        val allpassTunings = intArrayOf(556, 441)
        val stereoSpread = 23
        combL = Array(combTunings.size) { i -> CombFilter((combTunings[i] * scale).toInt()) }
        combR = Array(combTunings.size) { i -> CombFilter(((combTunings[i] + stereoSpread) * scale).toInt()) }
        allpassL = Array(allpassTunings.size) { i -> AllpassFilter((allpassTunings[i] * scale).toInt()) }
        allpassR = Array(allpassTunings.size) { i -> AllpassFilter(((allpassTunings[i] + stereoSpread) * scale).toInt()) }
    }

    private fun rebuildStagesIfNeeded() {
        val ver = pendingVersion.get()
        if (ver == appliedVersion) return
        val s = pendingSettings
        activeSettings = s
        appliedVersion = ver

        val sr = max(8000, sampleRate)
        val preampTotalDb = s.preampDb + if (s.autoEqEnabled && s.autoEqFilters.isNotEmpty()) s.autoEqPreampDb else 0f
        targetPreampLin = BiquadMath.dbToLinear(preampTotalDb.coerceIn(-24f, 12f))
        targetBalance = s.stereo.balance.toDouble().coerceIn(-1.0, 1.0)
        targetWidth = if (s.stereo.mode == StereoMode.MONO) 0.0 else s.stereo.width.toDouble().coerceIn(0.0, 2.0)

        // Graphic EQ
        val bands = s.normalizedBands()
        for (i in 0 until 10) {
            graphicStages[i].coeffs = BiquadMath.computeCoeffs(
                type = ParametricFilterType.PEAKING,
                frequencyHz = GRAPHIC_EQ_FREQUENCIES[i],
                gainDb = bands[i],
                q = 1.41f,
                sampleRate = sr,
            )
        }

        // Parametric EQ (reuse array when count unchanged to avoid allocations/state loss)
        val pList = s.parametricFilters
        if (parametricStages.size != pList.size) {
            parametricStages = Array(pList.size) { BiquadStage(2) }
        }
        for (i in pList.indices) {
            val f = pList[i]
            parametricStages[i].coeffs = if (f.enabled) {
                BiquadMath.computeCoeffs(f.type, f.frequencyHz, f.gainDb, f.q, sr)
            } else {
                BiquadMath.IDENTITY
            }
        }

        // AutoEQ filters
        val aList = if (s.autoEqEnabled) s.autoEqFilters else emptyList()
        if (autoEqStages.size != aList.size) {
            autoEqStages = Array(aList.size) { BiquadStage(2) }
        }
        for (i in aList.indices) {
            val f = aList[i]
            autoEqStages[i].coeffs = if (f.enabled) {
                BiquadMath.computeCoeffs(f.type, f.frequencyHz, f.gainDb, f.q, sr)
            } else {
                BiquadMath.IDENTITY
            }
        }

        // Bass Tuner (Low-Shelf + Peaking)
        if (s.bassTuner.enabled) {
            val bt = s.bassTuner
            val subGain = (bt.subBassDb + bt.intensity * 4f).coerceIn(-9f, 9f)
            val midGain = (bt.midBassDb + bt.intensity * 2.5f).coerceIn(-9f, 9f)
            bassTunerLowShelf.coeffs = BiquadMath.computeCoeffs(
                ParametricFilterType.LOW_SHELF,
                (bt.frequencyHz * 0.72f).coerceIn(30f, 140f),
                subGain,
                0.707f,
                sr,
            )
            bassTunerPeak.coeffs = BiquadMath.computeCoeffs(
                ParametricFilterType.PEAKING,
                bt.frequencyHz,
                midGain,
                bt.widthQ,
                sr,
            )
        } else {
            bassTunerLowShelf.coeffs = BiquadMath.IDENTITY
            bassTunerPeak.coeffs = BiquadMath.IDENTITY
        }

        // Bass Boost (independent Low-Shelf)
        if (s.bassBoost.enabled) {
            val bb = s.bassBoost
            val gain = (bb.gainDb * bb.intensity.coerceIn(0f, 1f)).coerceIn(0f, 12f)
            bassBoostLowShelf.coeffs = BiquadMath.computeCoeffs(
                ParametricFilterType.LOW_SHELF,
                bb.frequencyHz,
                gain,
                0.707f,
                sr,
            )
        } else {
            bassBoostLowShelf.coeffs = BiquadMath.IDENTITY
        }
    }

    private fun readNormalizedSample(buffer: ByteBuffer, encoding: Int): Double {
        return when (encoding) {
            C.ENCODING_PCM_FLOAT -> {
                val f = buffer.float
                if (f.isFinite()) f.toDouble().coerceIn(-1.0, 1.0) else 0.0
            }
            C.ENCODING_PCM_24BIT -> {
                val b0 = buffer.get().toInt() and 0xFF
                val b1 = buffer.get().toInt() and 0xFF
                val b2 = buffer.get().toInt()
                ((b2 shl 16) or (b1 shl 8) or b0).toDouble() / 8_388_608.0
            }
            C.ENCODING_PCM_32BIT -> {
                buffer.int.toDouble() / 2_147_483_648.0
            }
            else -> buffer.short.toDouble() / 32_768.0
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val chCount = max(1, inputAudioFormat.channelCount)
        val inputEncoding = inputAudioFormat.encoding
        val inputBytesPerSample = when (inputEncoding) {
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
            C.ENCODING_PCM_24BIT -> 3
            else -> 2
        }
        val inputBytesPerFrame = chCount * inputBytesPerSample
        val frameCount = remaining / inputBytesPerFrame
        if (frameCount <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        rebuildStagesIfNeeded()
        initReverbIfNeeded(sampleRate)

        val outBytesPerFrame = chCount * 2
        val outBuffer = replaceOutputBuffer(frameCount * outBytesPerFrame)
        val s = activeSettings
        val bypassed = !s.enabled

        val smoothAlpha = 1.0 - exp(-1.0 / (max(1, sampleRate) * 0.008))

        // Compressor precomputed parameters
        val compEnabled = !bypassed && s.compressor.enabled
        val compThreshDb = s.compressor.thresholdDb.toDouble()
        val compRatio = max(1.0, s.compressor.ratio.toDouble())
        val compKnee = max(0.0, s.compressor.kneeDb.toDouble())
        val compHalfKnee = compKnee * 0.5
        val compAttackCoeff = exp(-1.0 / (max(0.001, s.compressor.attackMs / 1000.0) * sampleRate))
        val compReleaseCoeff = exp(-1.0 / (max(0.005, s.compressor.releaseMs / 1000.0) * sampleRate))
        val compMakeupLin = if (compEnabled) BiquadMath.dbToLinear(s.compressor.makeupGainDb) else 1.0

        // Limiter precomputed parameters
        val limEnabled = !bypassed && s.limiter.enabled
        val limThresholdLin = BiquadMath.dbToLinear(s.limiter.thresholdDb)
        val limCeilingLin = BiquadMath.dbToLinear(s.limiter.ceilingDb).coerceIn(0.25, 1.0)
        val limReleaseCoeff = exp(-1.0 / (max(0.005, s.limiter.releaseMs / 1000.0) * sampleRate))

        // Stereo parameters
        val stereoMono = !bypassed && s.stereo.mode == StereoMode.MONO
        val useMidSide = !bypassed && (s.stereo.midSideEnabled || abs(targetWidth - 1.0) > 0.005 || stereoMono)

        // Reverb parameters
        val revEnabled = !bypassed && s.reverb.enabled && combL.isNotEmpty()
        val revTargetWet = if (revEnabled) s.reverb.wet.coerceIn(0f, 1f) else 0f
        val revTargetDry = if (revEnabled) s.reverb.dry.coerceIn(0f, 1f) else 1f
        val revFeedback = (0.28f + s.reverb.roomSize * 0.44f + s.reverb.decay * 0.24f).coerceIn(0.1f, 0.96f)
        val revDamp1 = (s.reverb.damping * 0.85f).coerceIn(0.05f, 0.88f)
        val revDamp2 = 1f - revDamp1
        val revSmooth = 0.002f

        val isStereo = chCount >= 2
        var localPeak = 0f
        var localMinGr = 0f

        for (frame in 0 until frameCount) {
            var left = readNormalizedSample(inputBuffer, inputEncoding)
            var right = if (isStereo) readNormalizedSample(inputBuffer, inputEncoding) else left

            if (!bypassed) {
                // Smooth scalars
                currentPreampLin += (targetPreampLin - currentPreampLin) * smoothAlpha
                currentBalance += (targetBalance - currentBalance) * smoothAlpha
                currentWidth += (targetWidth - currentWidth) * smoothAlpha

                // 1. Preamp
                left *= currentPreampLin
                right *= currentPreampLin

                // 2. 10-band Graphic EQ
                for (i in 0 until 10) {
                    left = graphicStages[i].processSample(left, 0)
                    if (isStereo) right = graphicStages[i].processSample(right, 1)
                }

                // 3. Parametric EQ
                for (i in parametricStages.indices) {
                    left = parametricStages[i].processSample(left, 0)
                    if (isStereo) right = parametricStages[i].processSample(right, 1)
                }

                // 4. AutoEQ Headphone Correction
                for (i in autoEqStages.indices) {
                    left = autoEqStages[i].processSample(left, 0)
                    if (isStereo) right = autoEqStages[i].processSample(right, 1)
                }

                // 5. Bass Tuner
                left = bassTunerLowShelf.processSample(left, 0)
                left = bassTunerPeak.processSample(left, 0)
                if (isStereo) {
                    right = bassTunerLowShelf.processSample(right, 1)
                    right = bassTunerPeak.processSample(right, 1)
                }

                // 6. Bass Boost
                left = bassBoostLowShelf.processSample(left, 0)
                if (isStereo) right = bassBoostLowShelf.processSample(right, 1)

                if (!isStereo) right = left

                // 7. Compressor (linked stereo peak/RMS envelope with soft knee)
                if (compEnabled) {
                    val detector = max(abs(left), abs(right))
                    val coeff = if (detector > compEnvelope) compAttackCoeff else compReleaseCoeff
                    compEnvelope = coeff * compEnvelope + (1.0 - coeff) * detector
                    val envDb = BiquadMath.linearToDb(compEnvelope).toDouble()

                    val over = envDb - compThreshDb
                    val targetGrDb = when {
                        compKnee > 0.0 && over > -compHalfKnee && over < compHalfKnee -> {
                            val x = over + compHalfKnee
                            ((1.0 / compRatio) - 1.0) * (x * x) / (2.0 * compKnee)
                        }
                        over >= compHalfKnee -> {
                            ((1.0 / compRatio) - 1.0) * over
                        }
                        else -> 0.0
                    }

                    val targetLin = BiquadMath.dbToLinear(targetGrDb.toFloat())
                    compGainLin += (targetLin - compGainLin) * 0.08
                    val totalCompLin = compGainLin * compMakeupLin
                    left *= totalCompLin
                    right *= totalCompLin
                    val grFloat = targetGrDb.toFloat().coerceIn(-36f, 0f)
                    if (grFloat < localMinGr) localMinGr = grFloat
                    compGainReductionDb = grFloat
                } else {
                    compGainLin = 1.0
                    compGainReductionDb = 0f
                }

                // 8. Stereo Processing (Mono / Mid-Side Width / L-R Balance)
                if (isStereo) {
                    if (stereoMono) {
                        val mono = (left + right) * 0.5
                        left = mono
                        right = mono
                    } else if (useMidSide) {
                        val mid = (left + right) * 0.5
                        val side = (left - right) * 0.5 * currentWidth
                        left = mid + side
                        right = mid - side
                    }
                    // Equal-ish power L/R balance
                    val lGain = min(1.0, 1.0 - currentBalance)
                    val rGain = min(1.0, 1.0 + currentBalance)
                    left *= lGain
                    right *= rGain
                }

                // 9. Reverb (Freeverb stereo)
                currentWet += (revTargetWet - currentWet) * revSmooth
                currentDry += (revTargetDry - currentDry) * revSmooth
                if (currentWet > 0.001f || revEnabled) {
                    val revIn = ((left + right) * 0.5 * 0.015).toFloat()
                    var outL = 0f
                    var outR = 0f
                    for (c in combL.indices) {
                        outL += combL[c].process(revIn, revFeedback, revDamp1, revDamp2)
                        outR += combR[c].process(revIn, revFeedback, revDamp1, revDamp2)
                    }
                    for (a in allpassL.indices) {
                        outL = allpassL[a].process(outL)
                        outR = allpassR[a].process(outR)
                    }
                    left = left * currentDry + outL * currentWet * 1.4
                    right = right * currentDry + outR * currentWet * 1.4
                }

                // 10. Limiter + soft-clip safety ceiling
                if (limEnabled) {
                    val peak = max(abs(left), abs(right))
                    val limRef = min(limThresholdLin, limCeilingLin)
                    val desiredGain = if (peak > limRef && peak > 1e-6) limRef / peak else 1.0
                    if (desiredGain < limiterGainLin) {
                        // Instant look-free catch to prevent peaks escaping
                        limiterGainLin = desiredGain
                    } else {
                        limiterGainLin = limReleaseCoeff * limiterGainLin + (1.0 - limReleaseCoeff) * desiredGain
                    }
                    left *= limiterGainLin
                    right *= limiterGainLin

                    // Soft saturation safeguard strictly inside ceiling
                    if (abs(left) > limCeilingLin) {
                        left = tanh(left / limCeilingLin) * limCeilingLin
                    }
                    if (abs(right) > limCeilingLin) {
                        right = tanh(right / limCeilingLin) * limCeilingLin
                    }
                }
            } else {
                compGainReductionDb = 0f
            }

            // Hard safety clamp to 16-bit PCM range
            val outL = left.coerceIn(-1.0, 1.0)
            val outR = right.coerceIn(-1.0, 1.0)
            val monoSample = ((outL + outR) * 0.5).toFloat()
            val samplePeak = max(abs(outL), abs(outR)).toFloat()
            if (samplePeak > localPeak) localPeak = samplePeak

            // Always feed analyser ring if visualizer is open
            if (visualizerActive) {
                analyserRing[analyserWriteIdx] = monoSample
                analyserWriteIdx++
                if (analyserWriteIdx >= fftSize) analyserWriteIdx = 0
            }

            outBuffer.putShort((outL * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
            if (isStereo) {
                outBuffer.putShort((outR * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
            }
            // Pass through any extra surround channels converted to 16-bit PCM
            for (extra in 2 until chCount) {
                val extraSample = readNormalizedSample(inputBuffer, inputEncoding).coerceIn(-1.0, 1.0)
                outBuffer.putShort((extraSample * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
            }
        }

        if (localPeak > blockPeakAbs) blockPeakAbs = localPeak
        if (localMinGr < minGainReductionDb) minGainReductionDb = localMinGr

        if (visualizerActive || compEnabled) {
            maybeEmitTelemetry()
        }

        outBuffer.flip()
    }

    private fun maybeEmitTelemetry() {
        val now = System.nanoTime()
        // Throttle to ~20 fps (50 ms) to keep main thread & Compose smooth
        if (now - lastTelemetryNs < 48_000_000L) return
        lastTelemetryNs = now

        val peakDb = BiquadMath.linearToDb(blockPeakAbs.toDouble()).coerceIn(-60f, 0f)
        blockPeakAbs *= 0.6f
        val emittedGr = minGainReductionDb
        minGainReductionDb *= 0.7f

        if (!visualizerActive) {
            _telemetry.value = DspTelemetry(
                gainReductionDb = emittedGr,
                peakDb = peakDb,
                sampleRateHz = sampleRate,
                channelCount = channelCount,
                isLive = false,
            )
            return
        }

        // Copy chronological ring buffer into FFT array with Hann window
        for (i in 0 until fftSize) {
            val idx = (analyserWriteIdx + i) % fftSize
            fftReal[i] = analyserRing[idx].toDouble() * hannWindow[i]
            fftImag[i] = 0.0
        }
        BiquadMath.fft(fftReal, fftImag)

        val nyquist = sampleRate * 0.5
        val half = fftSize / 2
        val minF = 30.0
        val maxF = min(18000.0, nyquist)
        val logRatio = ln(maxF / minF)

        val outSpectrum = ArrayList<Float>(spectrumBins)
        var bassSum = 0f
        var bassCount = 0

        for (b in 0 until spectrumBins) {
            val f0 = minF * (maxF / minF).pow(b.toDouble() / spectrumBins)
            val f1 = minF * (maxF / minF).pow((b + 1).toDouble() / spectrumBins)
            val i0 = (f0 / nyquist * half).toInt().coerceIn(1, half - 1)
            val i1 = max(i0, (f1 / nyquist * half).toInt().coerceIn(1, half - 1))

            var magMax = 0.0
            for (k in i0..i1) {
                val m = sqrt(fftReal[k] * fftReal[k] + fftImag[k] * fftImag[k]) / (fftSize * 0.25)
                if (m > magMax) magMax = m
            }
            val db = BiquadMath.linearToDb(magMax)
            val normalized = ((db + 62f) / 62f).coerceIn(0f, 1f)
            // Smooth rise/fall
            val prev = smoothedSpectrum[b]
            val smooth = if (normalized > prev) prev * 0.35f + normalized * 0.65f else prev * 0.72f + normalized * 0.28f
            smoothedSpectrum[b] = smooth
            outSpectrum.add(smooth)

            if (f0 < 180.0 && logRatio > 0.0) {
                bassSum += smooth
                bassCount++
            }
        }

        val outWave = ArrayList<Float>(waveformSamples)
        val step = fftSize / waveformSamples
        for (i in 0 until waveformSamples) {
            val idx = (analyserWriteIdx + i * step) % fftSize
            outWave.add(analyserRing[idx].coerceIn(-1f, 1f))
        }

        _telemetry.value = DspTelemetry(
            spectrum = outSpectrum,
            waveform = outWave,
            bassEnergy = if (bassCount > 0) (bassSum / bassCount).coerceIn(0f, 1f) else 0f,
            gainReductionDb = emittedGr,
            peakDb = peakDb,
            sampleRateHz = sampleRate,
            channelCount = channelCount,
            isLive = true,
            webCorsBlocked = false,
        )
    }
}
