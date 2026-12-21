package com.example

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdvancedEqDspTest {

    private val sampleRate = 48000

    private fun generateStereoSine(freqHz: Float, amplitude: Double, frames: Int): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * 32767.0)
                .toInt()
                .coerceIn(-32768, 32767)
                .toShort()
            buf.putShort(s)
            buf.putShort(s)
        }
        buf.flip()
        return buf
    }

    private fun readRms(buf: ByteBuffer, skipFrames: Int = 512): Double {
        val dup = buf.duplicate().order(ByteOrder.nativeOrder())
        val totalFrames = dup.remaining() / 4
        if (totalFrames <= skipFrames) return 0.0
        dup.position(skipFrames * 4)
        var sumSq = 0.0
        var count = 0
        while (dup.remaining() >= 2) {
            val s = dup.short.toDouble() / 32768.0
            sumSq += s * s
            count++
        }
        return if (count > 0) sqrt(sumSq / count) else 0.0
    }

    private fun readPeak(buf: ByteBuffer): Double {
        val dup = buf.duplicate().order(ByteOrder.nativeOrder())
        var peak = 0.0
        while (dup.remaining() >= 2) {
            val s = abs(dup.short.toDouble() / 32768.0)
            if (s > peak) peak = s
        }
        return peak
    }

    @Test
    fun `biquad math computes accurate responses for all 7 filter types`() {
        val peak = BiquadMath.computeCoeffs(ParametricFilterType.PEAKING, 1000f, 6f, 1.41f, sampleRate)
        assertEquals(6.0, BiquadMath.magnitudeDb(peak, 1000f, sampleRate), 0.3)
        assertEquals(0.0, BiquadMath.magnitudeDb(peak, 50f, sampleRate), 0.4)

        val lowShelf = BiquadMath.computeCoeffs(ParametricFilterType.LOW_SHELF, 120f, 6f, 0.707f, sampleRate)
        assertTrue(BiquadMath.magnitudeDb(lowShelf, 30f, sampleRate) > 4.5)
        assertTrue(abs(BiquadMath.magnitudeDb(lowShelf, 8000f, sampleRate)) < 0.5)

        val highShelf = BiquadMath.computeCoeffs(ParametricFilterType.HIGH_SHELF, 6000f, -6f, 0.707f, sampleRate)
        assertTrue(BiquadMath.magnitudeDb(highShelf, 15000f, sampleRate) < -4.0)

        val lowPass = BiquadMath.computeCoeffs(ParametricFilterType.LOW_PASS, 1000f, 0f, 0.707f, sampleRate)
        assertTrue(BiquadMath.magnitudeDb(lowPass, 100f, sampleRate) > -0.5)
        assertTrue(BiquadMath.magnitudeDb(lowPass, 8000f, sampleRate) < -20.0)

        val highPass = BiquadMath.computeCoeffs(ParametricFilterType.HIGH_PASS, 1000f, 0f, 0.707f, sampleRate)
        assertTrue(BiquadMath.magnitudeDb(highPass, 100f, sampleRate) < -20.0)
        assertTrue(BiquadMath.magnitudeDb(highPass, 8000f, sampleRate) > -0.5)

        val notch = BiquadMath.computeCoeffs(ParametricFilterType.NOTCH, 1000f, 0f, 4f, sampleRate)
        assertTrue(BiquadMath.magnitudeDb(notch, 1000f, sampleRate) < -30.0)

        val bandPass = BiquadMath.computeCoeffs(ParametricFilterType.BAND_PASS, 1000f, 0f, 2f, sampleRate)
        assertEquals(0.0, BiquadMath.magnitudeDb(bandPass, 1000f, sampleRate), 0.3)
        assertTrue(BiquadMath.magnitudeDb(bandPass, 100f, sampleRate) < -15.0)
    }

    @Test
    fun `parseAutoEqTxt parses genuine EqualizerAPO AutoEQ format`() {
        val sample = """
            Preamp: -6.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 5.4 dB Q 0.70
            Filter 2: ON PK Fc 240 Hz Gain -2.1 dB Q 1.25
            Filter 3: OFF PK Fc 500 Hz Gain 1.0 dB Q 2.00
            Filter 4: ON HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
            Filter 5: ON LPQ Fc 18000 Hz Q 0.71
        """.trimIndent()

        val profile = AdvancedEqRepository.parseAutoEqTxt(sample, "Sennheiser", "HD 650")
        assertNotNull(profile)
        assertEquals(-6.2f, profile!!.preampDb, 0.01f)
        assertEquals(5, profile.filters.size)
        assertEquals(ParametricFilterType.LOW_SHELF, profile.filters[0].type)
        assertEquals(105f, profile.filters[0].frequencyHz, 0.1f)
        assertEquals(5.4f, profile.filters[0].gainDb, 0.01f)
        assertEquals(false, profile.filters[2].enabled)
        assertEquals(ParametricFilterType.LOW_PASS, profile.filters[4].type)

        assertNull(AdvancedEqRepository.parseAutoEqTxt("not an autoeq file"))
    }

    @Test
    fun `dsp processor bypass is transparent`() {
        val proc = StreamHubDspAudioProcessor()
        proc.configure(AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        proc.flush()
        proc.updateSettings(AdvancedEqSettings(enabled = false))

        val input = generateStereoSine(1000f, 0.5, 2048)
        val inRms = readRms(input)
        proc.queueInput(input)
        val out = proc.output
        val outRms = readRms(out)
        assertEquals(inRms, outRms, 0.002)
    }

    @Test
    fun `dsp processor graphic eq boost increases target band energy`() {
        val proc = StreamHubDspAudioProcessor()
        proc.configure(AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        proc.flush()

        val flat = AdvancedEqSettings(enabled = true, limiter = LimiterSettings(enabled = false))
        proc.updateSettings(flat)
        val in1 = generateStereoSine(1000f, 0.25, 4096)
        proc.queueInput(in1)
        val flatRms = readRms(proc.output)

        val boostedBands = List(10) { i -> if (i == 5) 9f else 0f } // 1 kHz +9 dB
        proc.flush()
        proc.updateSettings(flat.copy(graphicBandsDb = boostedBands))
        val in2 = generateStereoSine(1000f, 0.25, 4096)
        proc.queueInput(in2)
        val boostedRms = readRms(proc.output)

        assertTrue("Expected boosted 1kHz RMS ($boostedRms) > flat RMS ($flatRms * 2.0)", boostedRms > flatRms * 2.0)
    }

    @Test
    fun `dsp processor bass boost increases low frequency energy`() {
        val proc = StreamHubDspAudioProcessor()
        proc.configure(AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        proc.flush()
        val base = AdvancedEqSettings(enabled = true, limiter = LimiterSettings(enabled = false))
        proc.updateSettings(base)
        proc.queueInput(generateStereoSine(60f, 0.2, 4096))
        val baseRms = readRms(proc.output)

        proc.flush()
        proc.updateSettings(base.copy(bassBoost = BassBoostSettings(enabled = true, intensity = 1f, gainDb = 8f, frequencyHz = 100f)))
        proc.queueInput(generateStereoSine(60f, 0.2, 4096))
        val boostRms = readRms(proc.output)

        assertTrue("Expected bass-boosted RMS ($boostRms) > base RMS ($baseRms * 1.6)", boostRms > baseRms * 1.6)
    }

    @Test
    fun `dsp processor limiter clamps peaks to ceiling`() {
        val proc = StreamHubDspAudioProcessor()
        proc.configure(AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        proc.flush()
        val ceilingDb = -3.0f
        val ceilingLin = BiquadMath.dbToLinear(ceilingDb)
        proc.updateSettings(
            AdvancedEqSettings(
                enabled = true,
                preampDb = 12f,
                limiter = LimiterSettings(enabled = true, thresholdDb = -3f, ceilingDb = ceilingDb, releaseMs = 80f),
            ),
        )
        proc.queueInput(generateStereoSine(1000f, 0.9, 4096))
        val outPeak = readPeak(proc.output)
        assertTrue("Expected limited peak ($outPeak) <= ceiling ($ceilingLin + 0.02)", outPeak <= ceilingLin + 0.02)
    }

    @Test
    fun `dsp processor mono mode outputs identical L and R channels`() {
        val proc = StreamHubDspAudioProcessor()
        proc.configure(AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        proc.flush()
        proc.updateSettings(
            AdvancedEqSettings(
                enabled = true,
                stereo = StereoSettings(mode = StereoMode.MONO),
            ),
        )
        val buf = ByteBuffer.allocateDirect(1024 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until 1024) {
            buf.putShort((sin(2.0 * PI * 440.0 * i / sampleRate) * 20000).toInt().toShort())
            buf.putShort(0)
        }
        buf.flip()
        proc.queueInput(buf)
        val out = proc.output.order(ByteOrder.nativeOrder())
        var maxDiff = 0
        while (out.remaining() >= 4) {
            val l = out.short.toInt()
            val r = out.short.toInt()
            maxDiff = max(maxDiff, abs(l - r))
        }
        assertTrue("Expected identical L/R in mono mode, maxDiff=$maxDiff", maxDiff <= 1)
    }

    @Test
    fun `dsp processor compressor reduces gain on loud signal`() {
        val proc = StreamHubDspAudioProcessor()
        proc.configure(AudioFormat(sampleRate, 2, C.ENCODING_PCM_16BIT))
        proc.flush()
        proc.updateSettings(
            AdvancedEqSettings(
                enabled = true,
                compressor = CompressorSettings(enabled = true, thresholdDb = -20f, ratio = 8f, attackMs = 2f, releaseMs = 100f, kneeDb = 2f, makeupGainDb = 0f),
                limiter = LimiterSettings(enabled = false),
            ),
        )
        proc.queueInput(generateStereoSine(1000f, 0.85, 8192))
        val gr = proc.currentGainReductionDb()
        assertTrue("Expected negative compressor gain reduction, got $gr dB", gr < -4.0f)
    }

    @Test
    fun `repository persists settings custom presets and 21 defaults`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AdvancedEqRepository(ctx)
        assertEquals(21, AdvancedEqRepository.BUILT_IN_PRESETS.size)

        val settings = AdvancedEqSettings(
            enabled = true,
            preampDb = -2.5f,
            graphicBandsDb = listOf(4f, 3f, 2f, 0f, -1f, 0f, 1f, 2f, 3f, 2f),
            parametricFilters = listOf(
                ParametricFilter(type = ParametricFilterType.LOW_SHELF, frequencyHz = 95f, gainDb = 3.5f, q = 0.7f),
            ),
            bassTuner = BassTunerSettings(enabled = true, intensity = 0.7f, frequencyHz = 85f, subBassDb = 3f),
            bassBoost = BassBoostSettings(enabled = true, intensity = 0.6f, gainDb = 4f, frequencyHz = 70f),
            compressor = CompressorSettings(enabled = true, thresholdDb = -16f, ratio = 4f),
            stereo = StereoSettings(width = 1.3f, balance = 0.1f, mode = StereoMode.STEREO, midSideEnabled = true),
            reverb = ReverbSettings(enabled = true, preset = ReverbPreset.STUDIO),
            visualizerStyle = VisualizerStyle.SPECTRUM,
        )
        repo.saveSettings(settings)
        val loaded = repo.loadSettings()
        assertEquals(settings.enabled, loaded.enabled)
        assertEquals(settings.preampDb, loaded.preampDb, 0.01f)
        assertEquals(settings.graphicBandsDb, loaded.graphicBandsDb)
        assertEquals(1, loaded.parametricFilters.size)
        assertEquals(settings.visualizerStyle, loaded.visualizerStyle)

        val savedPreset = repo.saveCustomPreset("My Test Mix", settings)
        val exported = repo.exportPresetsJson()
        repo.deleteCustomPreset(savedPreset.id)
        val count = repo.importPresetsJson(exported)
        assertEquals(1, count)
        repo.restoreDefaultPresets()
    }
}
