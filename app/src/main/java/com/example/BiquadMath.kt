package com.example

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Double-precision RBJ Audio EQ Cookbook biquad math and Cooley-Tukey FFT.
 * Shared between StreamHubDspAudioProcessor and the interactive Frequency Response Graphs
 * so displayed curves always reflect the exact real-time DSP response.
 */
object BiquadMath {

    data class Coeffs(
        val b0: Double = 1.0,
        val b1: Double = 0.0,
        val b2: Double = 0.0,
        val a1: Double = 0.0,
        val a2: Double = 0.0,
    )

    val IDENTITY = Coeffs()

    fun computeCoeffs(
        type: ParametricFilterType,
        frequencyHz: Float,
        gainDb: Float,
        q: Float,
        sampleRate: Int,
    ): Coeffs {
        val sr = max(8000, sampleRate).toDouble()
        val fc = frequencyHz.toDouble().coerceIn(10.0, sr * 0.49)
        val safeQ = q.toDouble().coerceIn(0.1, 20.0)
        val gDb = gainDb.toDouble().coerceIn(-24.0, 24.0)

        val w0 = 2.0 * PI * fc / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * safeQ)
        val aAmp = 10.0.pow(gDb / 40.0)

        var b0 = 1.0
        var b1 = 0.0
        var b2 = 0.0
        var a0 = 1.0
        var a1 = 0.0
        var a2 = 0.0

        when (type) {
            ParametricFilterType.PEAKING -> {
                if (abs(gDb) < 0.01) return IDENTITY
                b0 = 1.0 + alpha * aAmp
                b1 = -2.0 * cosW0
                b2 = 1.0 - alpha * aAmp
                a0 = 1.0 + alpha / aAmp
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha / aAmp
            }
            ParametricFilterType.LOW_SHELF -> {
                if (abs(gDb) < 0.01) return IDENTITY
                val sqrtA = sqrt(aAmp)
                val shelfAlpha = sinW0 / 2.0 * sqrt((aAmp + 1.0 / aAmp) * (1.0 / safeQ.coerceIn(0.35, 1.4) - 1.0) + 2.0).let {
                    if (it.isFinite()) it else alpha
                }
                val twoSqrtAAlpha = 2.0 * sqrtA * shelfAlpha
                b0 = aAmp * ((aAmp + 1.0) - (aAmp - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = 2.0 * aAmp * ((aAmp - 1.0) - (aAmp + 1.0) * cosW0)
                b2 = aAmp * ((aAmp + 1.0) - (aAmp - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (aAmp + 1.0) + (aAmp - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = -2.0 * ((aAmp - 1.0) + (aAmp + 1.0) * cosW0)
                a2 = (aAmp + 1.0) + (aAmp - 1.0) * cosW0 - twoSqrtAAlpha
            }
            ParametricFilterType.HIGH_SHELF -> {
                if (abs(gDb) < 0.01) return IDENTITY
                val sqrtA = sqrt(aAmp)
                val shelfAlpha = sinW0 / 2.0 * sqrt((aAmp + 1.0 / aAmp) * (1.0 / safeQ.coerceIn(0.35, 1.4) - 1.0) + 2.0).let {
                    if (it.isFinite()) it else alpha
                }
                val twoSqrtAAlpha = 2.0 * sqrtA * shelfAlpha
                b0 = aAmp * ((aAmp + 1.0) + (aAmp - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = -2.0 * aAmp * ((aAmp - 1.0) + (aAmp + 1.0) * cosW0)
                b2 = aAmp * ((aAmp + 1.0) + (aAmp - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (aAmp + 1.0) - (aAmp - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = 2.0 * ((aAmp - 1.0) - (aAmp + 1.0) * cosW0)
                a2 = (aAmp + 1.0) - (aAmp - 1.0) * cosW0 - twoSqrtAAlpha
            }
            ParametricFilterType.LOW_PASS -> {
                b0 = (1.0 - cosW0) / 2.0
                b1 = 1.0 - cosW0
                b2 = (1.0 - cosW0) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            ParametricFilterType.HIGH_PASS -> {
                b0 = (1.0 + cosW0) / 2.0
                b1 = -(1.0 + cosW0)
                b2 = (1.0 + cosW0) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            ParametricFilterType.NOTCH -> {
                b0 = 1.0
                b1 = -2.0 * cosW0
                b2 = 1.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            ParametricFilterType.BAND_PASS -> {
                b0 = alpha
                b1 = 0.0
                b2 = -alpha
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
        }

        if (abs(a0) < 1e-12) return IDENTITY
        val invA0 = 1.0 / a0
        return Coeffs(
            b0 = b0 * invA0,
            b1 = b1 * invA0,
            b2 = b2 * invA0,
            a1 = a1 * invA0,
            a2 = a2 * invA0,
        )
    }

    /**
     * Exact biquad magnitude response |H(e^{jw})| in decibels at frequency [freqHz].
     */
    fun magnitudeDb(coeffs: Coeffs, freqHz: Float, sampleRate: Int): Double {
        val sr = max(8000, sampleRate).toDouble()
        val w = 2.0 * PI * freqHz.toDouble().coerceIn(1.0, sr * 0.499) / sr
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = coeffs.b0 + coeffs.b1 * cosW + coeffs.b2 * cos2W
        val numIm = -(coeffs.b1 * sinW + coeffs.b2 * sin2W)
        val denRe = 1.0 + coeffs.a1 * cosW + coeffs.a2 * cos2W
        val denIm = -(coeffs.a1 * sinW + coeffs.a2 * sin2W)

        val numMag2 = numRe * numRe + numIm * numIm
        val denMag2 = max(1e-18, denRe * denRe + denIm * denIm)
        return 10.0 * log10(max(1e-12, numMag2 / denMag2))
    }

    fun combinedMagnitudeDb(settings: AdvancedEqSettings, freqHz: Float, sampleRate: Int = 48000): Float {
        if (!settings.enabled) return 0f
        var db = settings.preampDb.toDouble()

        val bands = settings.normalizedBands()
        for (i in GRAPHIC_EQ_FREQUENCIES.indices) {
            val g = bands[i]
            if (abs(g) >= 0.01f) {
                db += magnitudeDb(
                    computeCoeffs(ParametricFilterType.PEAKING, GRAPHIC_EQ_FREQUENCIES[i], g, 1.41f, sampleRate),
                    freqHz,
                    sampleRate,
                )
            }
        }

        for (f in settings.parametricFilters) {
            if (!f.enabled) continue
            db += magnitudeDb(
                computeCoeffs(f.type, f.frequencyHz, f.gainDb, f.q, sampleRate),
                freqHz,
                sampleRate,
            )
        }

        if (settings.autoEqEnabled && settings.autoEqFilters.isNotEmpty()) {
            db += settings.autoEqPreampDb.toDouble()
            for (f in settings.autoEqFilters) {
                if (!f.enabled) continue
                db += magnitudeDb(
                    computeCoeffs(f.type, f.frequencyHz, f.gainDb, f.q, sampleRate),
                    freqHz,
                    sampleRate,
                )
            }
        }

        if (settings.bassTuner.enabled) {
            val bt = settings.bassTuner
            val subGain = (bt.subBassDb + bt.intensity * 4f).coerceIn(-9f, 9f)
            val midGain = (bt.midBassDb + bt.intensity * 2.5f).coerceIn(-9f, 9f)
            if (abs(subGain) >= 0.05f) {
                db += magnitudeDb(
                    computeCoeffs(ParametricFilterType.LOW_SHELF, (bt.frequencyHz * 0.72f).coerceIn(30f, 140f), subGain, 0.707f, sampleRate),
                    freqHz,
                    sampleRate,
                )
            }
            if (abs(midGain) >= 0.05f) {
                db += magnitudeDb(
                    computeCoeffs(ParametricFilterType.PEAKING, bt.frequencyHz, midGain, bt.widthQ, sampleRate),
                    freqHz,
                    sampleRate,
                )
            }
        }

        if (settings.bassBoost.enabled) {
            val bb = settings.bassBoost
            val gain = (bb.gainDb * bb.intensity.coerceIn(0f, 1f)).coerceIn(0f, 12f)
            if (gain >= 0.05f) {
                db += magnitudeDb(
                    computeCoeffs(ParametricFilterType.LOW_SHELF, bb.frequencyHz, gain, 0.707f, sampleRate),
                    freqHz,
                    sampleRate,
                )
            }
        }

        return db.toFloat().coerceIn(-30f, 30f)
    }

    fun autoEqCurveDb(preampDb: Float, filters: List<ParametricFilter>, freqHz: Float, sampleRate: Int = 48000): Float {
        var db = preampDb.toDouble()
        for (f in filters) {
            if (!f.enabled) continue
            db += magnitudeDb(computeCoeffs(f.type, f.frequencyHz, f.gainDb, f.q, sampleRate), freqHz, sampleRate)
        }
        return db.toFloat().coerceIn(-24f, 24f)
    }

    fun freqToNormalizedX(freqHz: Float, minFreq: Float = 20f, maxFreq: Float = 20000f): Float {
        val clamped = freqHz.coerceIn(minFreq, maxFreq)
        return (ln(clamped / minFreq) / ln(maxFreq / minFreq)).coerceIn(0f, 1f)
    }

    fun normalizedXToFreq(x: Float, minFreq: Float = 20f, maxFreq: Float = 20000f): Float {
        val t = x.coerceIn(0f, 1f)
        return (minFreq * (maxFreq / minFreq).pow(t)).coerceIn(minFreq, maxFreq)
    }

    fun dbToLinear(db: Float): Double = 10.0.pow(db.toDouble() / 20.0)

    fun linearToDb(linear: Double): Float =
        if (linear <= 1e-6) -120f else (20.0 * log10(linear)).toFloat()

    /**
     * In-place radix-2 Cooley-Tukey FFT. [real] and [imag] lengths must be a power of 2.
     */
    fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = real[i + k]
                    val uIm = imag[i + k]
                    val vRe = real[i + k + half] * wRe - imag[i + k + half] * wIm
                    val vIm = real[i + k + half] * wIm + imag[i + k + half] * wRe
                    real[i + k] = uRe + vRe
                    imag[i + k] = uIm + vIm
                    real[i + k + half] = uRe - vRe
                    imag[i + k + half] = uIm - vIm
                    val nextRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    fun formatFreq(freqHz: Float): String = when {
        freqHz >= 1000f -> {
            val k = freqHz / 1000f
            if (abs(k - k.toInt()) < 0.05f) "${k.toInt()} kHz"
            else String.format(java.util.Locale.US, "%.1f kHz", k)
        }
        else -> "${freqHz.toInt()} Hz"
    }

    fun clampGain(db: Float): Float = min(12f, max(-12f, db))
}
