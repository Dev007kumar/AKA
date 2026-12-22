package com.example

import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Global output-mix DSP engine (audioSessionId = 0) inspired by Wavelet / Poweramp Equalizer.
 * Processes WebView and cross-origin streaming music in real time via Android's native
 * DynamicsProcessing (API 28+) with Equalizer + BassBoost fallback (API 24-27).
 *
 * Automatically bypassed when Offline ExoPlayer (StreamHubDspAudioProcessor) or same-origin
 * Web Audio DSP is already actively processing the audio stream to prevent double-EQ.
 */
class SystemGlobalDspEngine {

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var legacyEqualizer: Equalizer? = null
    private var legacyBassBoost: BassBoost? = null
    private var initialized = false
    private var dpFailed = false
    private var failedGlobally = false

    @Volatile
    var isActive: Boolean = false
        private set

    @Volatile
    var engineName: String = ""
        private set

    @Volatile
    var isUnsupportedOnDevice: Boolean = false
        private set

    fun apply(settings: AdvancedEqSettings, shouldProcessGlobalMix: Boolean) {
        if (!settings.enabled || !shouldProcessGlobalMix) {
            setEffectsEnabled(false)
            isActive = false
            return
        }

        if (failedGlobally) {
            isActive = false
            isUnsupportedOnDevice = true
            return
        }

        if (!initialized) {
            initEffects()
        }

        var applied = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dynamicsProcessing != null) {
            applied = applyToDynamicsProcessing(dynamicsProcessing!!, settings)
            if (!applied && !initialized && !failedGlobally) {
                initEffects()
                if (legacyEqualizer != null) {
                    applied = applyToLegacyEffects(settings)
                }
            }
        } else if (legacyEqualizer != null) {
            applied = applyToLegacyEffects(settings)
        }

        isActive = applied
        if (!applied && !initialized) {
            isUnsupportedOnDevice = true
        }
    }

    private fun initEffects() {
        initialized = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !dpFailed) {
            try {
                val dp = createDynamicsProcessing()
                dynamicsProcessing = dp
                engineName = "System DynamicsProcessing (10-Band)"
                isUnsupportedOnDevice = false
                Log.d(TAG, "Attached global DynamicsProcessing on session 0")
                return
            } catch (t: Throwable) {
                dpFailed = true
                Log.w(TAG, "Global DynamicsProcessing unavailable, trying legacy EQ: ${t.message}")
                releaseDynamicsProcessing()
            }
        }
        try {
            val eq = Equalizer(0, 0)
            legacyEqualizer = eq
            legacyBassBoost = try {
                BassBoost(0, 0)
            } catch (_: Throwable) {
                null
            }
            engineName = "System ${eq.numberOfBands}-Band EQ"
            isUnsupportedOnDevice = false
            Log.d(TAG, "Attached global legacy Equalizer (${eq.numberOfBands} bands) on session 0")
        } catch (t: Throwable) {
            Log.w(TAG, "Global audio effects unavailable on this device: ${t.message}")
            releaseLegacyEffects()
            failedGlobally = true
            engineName = ""
            isUnsupportedOnDevice = true
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun createDynamicsProcessing(): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount = */ 2,
            /* preEqInUse = */ true,
            /* preEqBandCount = */ BAND_CENTERS_HZ.size,
            /* mbcInUse = */ true,
            /* mbcBandCount = */ 1,
            /* postEqInUse = */ false,
            /* postEqBandCount = */ 0,
            /* limiterInUse = */ true,
        ).build()

        // Initialize band upper-cutoff frequencies to exact octave geometric midpoints
        for (i in BAND_CENTERS_HZ.indices) {
            val band = DynamicsProcessing.EqBand(true, BAND_UPPER_CUTOFFS_HZ[i], 0f)
            config.setPreEqBandAllChannelsTo(i, band)
        }
        val defaultMbc = DynamicsProcessing.MbcBand(
            /* enabled = */ false,
            /* cutoffFrequency = */ 20_000f,
            /* attackTime = */ 15f,
            /* releaseTime = */ 150f,
            /* ratio = */ 1f,
            /* threshold = */ 0f,
            /* kneeWidth = */ 6f,
            /* noiseGateThreshold = */ -90f,
            /* expanderRatio = */ 1f,
            /* preGain = */ 0f,
            /* postGain = */ 0f,
        )
        config.setMbcBandAllChannelsTo(0, defaultMbc)

        val defaultLimiter = DynamicsProcessing.Limiter(
            /* inUse = */ true,
            /* enabled = */ true,
            /* linkGroup = */ 0,
            /* attackTime = */ 1f,
            /* releaseTime = */ 80f,
            /* ratio = */ 10f,
            /* threshold = */ -1.5f,
            /* postGain = */ 0f,
        )
        config.setLimiterAllChannelsTo(defaultLimiter)

        return DynamicsProcessing(/* priority = */ 0, /* audioSession = */ 0, config)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyToDynamicsProcessing(dp: DynamicsProcessing, settings: AdvancedEqSettings): Boolean {
        return try {
            val totalPreampDb = (
                settings.preampDb +
                    if (settings.autoEqEnabled && settings.autoEqFilters.isNotEmpty()) settings.autoEqPreampDb else 0f
                ).coerceIn(-24f, 12f)
            dp.setInputGainAllChannelsTo(totalPreampDb)

            // Sample exact combined EQ curve (excluding preamp, already applied via inputGain)
            val curveSettings = settings.copy(preampDb = 0f, autoEqPreampDb = 0f)
            for (i in BAND_CENTERS_HZ.indices) {
                val gainDb = BiquadMath.combinedMagnitudeDb(curveSettings, BAND_CENTERS_HZ[i], 48000)
                    .coerceIn(-18f, 18f)
                val band = DynamicsProcessing.EqBand(true, BAND_UPPER_CUTOFFS_HZ[i], gainDb)
                dp.setPreEqBandAllChannelsTo(i, band)
            }

            // Wideband dynamic range compressor
            val cp = settings.compressor
            val mbcBand = DynamicsProcessing.MbcBand(
                /* enabled = */ cp.enabled,
                /* cutoffFrequency = */ 20_000f,
                /* attackTime = */ cp.attackMs.coerceIn(1f, 200f),
                /* releaseTime = */ cp.releaseMs.coerceIn(20f, 1000f),
                /* ratio = */ if (cp.enabled) cp.ratio.coerceIn(1f, 20f) else 1f,
                /* threshold = */ if (cp.enabled) cp.thresholdDb.coerceIn(-60f, 0f) else 0f,
                /* kneeWidth = */ cp.kneeDb.coerceIn(0f, 24f),
                /* noiseGateThreshold = */ -90f,
                /* expanderRatio = */ 1f,
                /* preGain = */ 0f,
                /* postGain = */ if (cp.enabled) cp.makeupGainDb.coerceIn(0f, 18f) else 0f,
            )
            dp.setMbcBandAllChannelsTo(0, mbcBand)

            // Limiter
            val lm = settings.limiter
            val limiter = DynamicsProcessing.Limiter(
                /* inUse = */ true,
                /* enabled = */ lm.enabled,
                /* linkGroup = */ 0,
                /* attackTime = */ 1f,
                /* releaseTime = */ lm.releaseMs.coerceIn(10f, 500f),
                /* ratio = */ 10f,
                /* threshold = */ min(lm.thresholdDb, lm.ceilingDb).coerceIn(-24f, 0f),
                /* postGain = */ 0f,
            )
            dp.setLimiterAllChannelsTo(limiter)

            if (!dp.enabled) {
                dp.enabled = true
            }
            true
        } catch (t: Throwable) {
            dpFailed = true
            Log.w(TAG, "Failed updating DynamicsProcessing: ${t.message}")
            releaseDynamicsProcessing()
            // Retry with legacy Equalizer once
            initialized = false
            false
        }
    }

    private fun applyToLegacyEffects(settings: AdvancedEqSettings): Boolean {
        val eq = legacyEqualizer ?: return false
        return try {
            val range = eq.bandLevelRange
            val minMb = range.getOrNull(0)?.toInt() ?: -1500
            val maxMb = range.getOrNull(1)?.toInt() ?: 1500
            val bandCount = eq.numberOfBands.toInt()
            for (i in 0 until bandCount) {
                val centerHz = (eq.getCenterFreq(i.toShort()) / 1000f).coerceAtLeast(20f)
                val gainDb = BiquadMath.combinedMagnitudeDb(settings, centerHz, 48000)
                val levelMb = (gainDb * 100f).roundToInt().coerceIn(minMb, maxMb)
                eq.setBandLevel(i.toShort(), levelMb.toShort())
            }
            if (!eq.enabled) {
                eq.enabled = true
            }
            legacyBassBoost?.let { bb ->
                if (bb.strengthSupported) {
                    val bbAmount = if (settings.bassBoost.enabled) {
                        (settings.bassBoost.gainDb / 12f) * settings.bassBoost.intensity
                    } else 0f
                    val btAmount = if (settings.bassTuner.enabled) {
                        settings.bassTuner.intensity * 0.65f
                    } else 0f
                    val strength = ((bbAmount + btAmount).coerceIn(0f, 1f) * 1000f).roundToInt().toShort()
                    bb.setStrength(strength)
                    bb.enabled = strength > 0
                }
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed updating legacy global Equalizer: ${t.message}")
            false
        }
    }

    private fun setEffectsEnabled(enabled: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dynamicsProcessing?.let { dp ->
                    if (dp.enabled != enabled) dp.enabled = enabled
                }
            }
        } catch (_: Throwable) {
            // Safe ignore
        }
        try {
            legacyEqualizer?.let { eq ->
                if (eq.enabled != enabled) eq.enabled = enabled
            }
        } catch (_: Throwable) {
            // Safe ignore
        }
        try {
            legacyBassBoost?.let { bb ->
                if (bb.enabled != enabled) bb.enabled = enabled
            }
        } catch (_: Throwable) {
            // Safe ignore
        }
    }

    fun release() {
        releaseDynamicsProcessing()
        releaseLegacyEffects()
        initialized = false
        isActive = false
        engineName = ""
    }

    private fun releaseDynamicsProcessing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                dynamicsProcessing?.enabled = false
                dynamicsProcessing?.release()
            } catch (_: Throwable) {
                // Safe ignore
            }
        }
        dynamicsProcessing = null
    }

    private fun releaseLegacyEffects() {
        try {
            legacyEqualizer?.enabled = false
            legacyEqualizer?.release()
        } catch (_: Throwable) {
            // Safe ignore
        }
        try {
            legacyBassBoost?.enabled = false
            legacyBassBoost?.release()
        } catch (_: Throwable) {
            // Safe ignore
        }
        legacyEqualizer = null
        legacyBassBoost = null
    }

    companion object {
        private const val TAG = "SystemGlobalDsp"
        private val BAND_CENTERS_HZ = floatArrayOf(
            31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f,
        )
        private val BAND_UPPER_CUTOFFS_HZ = floatArrayOf(
            44f, 88f, 177f, 355f, 710f, 1420f, 2840f, 5680f, 11360f, 20000f,
        )
    }
}
