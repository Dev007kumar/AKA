package com.example

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

val GRAPHIC_EQ_FREQUENCIES = listOf(
    31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f,
)

val GRAPHIC_EQ_LABELS = listOf(
    "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k",
)

enum class ParametricFilterType(val shortCode: String, val label: String) {
    PEAKING("PK", "Peaking EQ"),
    LOW_SHELF("LS", "Low Shelf"),
    HIGH_SHELF("HS", "High Shelf"),
    LOW_PASS("LP", "Low Pass"),
    HIGH_PASS("HP", "High Pass"),
    NOTCH("NO", "Notch"),
    BAND_PASS("BP", "Band Pass");

    fun supportsGain(): Boolean = this == PEAKING || this == LOW_SHELF || this == HIGH_SHELF

    companion object {
        fun fromCode(code: String?): ParametricFilterType {
            val upper = code?.trim()?.uppercase().orEmpty()
            return when {
                upper == "PK" || upper == "PEAKING" -> PEAKING
                upper == "LS" || upper == "LSC" || upper == "LOW_SHELF" -> LOW_SHELF
                upper == "HS" || upper == "HSC" || upper == "HIGH_SHELF" -> HIGH_SHELF
                upper == "LP" || upper == "LPQ" || upper == "LOW_PASS" -> LOW_PASS
                upper == "HP" || upper == "HPQ" || upper == "HIGH_PASS" -> HIGH_PASS
                upper == "NO" || upper == "NOTCH" -> NOTCH
                upper == "BP" || upper == "BAND_PASS" -> BAND_PASS
                else -> PEAKING
            }
        }
    }
}

data class ParametricFilter(
    val id: String = UUID.randomUUID().toString(),
    val type: ParametricFilterType = ParametricFilterType.PEAKING,
    val frequencyHz: Float = 1000f,
    val gainDb: Float = 0f,
    val q: Float = 1.41f,
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type.shortCode)
        put("freq", frequencyHz.toDouble())
        put("gain", gainDb.toDouble())
        put("q", q.toDouble())
        put("enabled", enabled)
    }

    companion object {
        fun fromJson(obj: JSONObject): ParametricFilter = ParametricFilter(
            id = obj.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
            type = ParametricFilterType.fromCode(obj.optString("type", "PK")),
            frequencyHz = obj.optDouble("freq", 1000.0).toFloat().coerceIn(20f, 20000f),
            gainDb = obj.optDouble("gain", 0.0).toFloat().coerceIn(-18f, 18f),
            q = obj.optDouble("q", 1.41).toFloat().coerceIn(0.1f, 18f),
            enabled = obj.optBoolean("enabled", true),
        )
    }
}

data class BassTunerSettings(
    val enabled: Boolean = false,
    val intensity: Float = 0.5f, // 0..1
    val frequencyHz: Float = 80f, // 40..180
    val widthQ: Float = 0.9f, // 0.4..3.0
    val subBassDb: Float = 0f, // -6..+9
    val midBassDb: Float = 0f, // -6..+9
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("intensity", intensity.toDouble())
        put("freq", frequencyHz.toDouble())
        put("q", widthQ.toDouble())
        put("subBassDb", subBassDb.toDouble())
        put("midBassDb", midBassDb.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): BassTunerSettings {
            if (obj == null) return BassTunerSettings()
            return BassTunerSettings(
                enabled = obj.optBoolean("enabled", false),
                intensity = obj.optDouble("intensity", 0.5).toFloat().coerceIn(0f, 1f),
                frequencyHz = obj.optDouble("freq", 80.0).toFloat().coerceIn(40f, 180f),
                widthQ = obj.optDouble("q", 0.9).toFloat().coerceIn(0.4f, 3.0f),
                subBassDb = obj.optDouble("subBassDb", 0.0).toFloat().coerceIn(-6f, 9f),
                midBassDb = obj.optDouble("midBassDb", 0.0).toFloat().coerceIn(-6f, 9f),
            )
        }
    }
}

data class BassBoostSettings(
    val enabled: Boolean = false,
    val intensity: Float = 0.5f, // 0..1
    val gainDb: Float = 3f, // 0..12
    val frequencyHz: Float = 75f, // 40..160
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("intensity", intensity.toDouble())
        put("gainDb", gainDb.toDouble())
        put("freq", frequencyHz.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): BassBoostSettings {
            if (obj == null) return BassBoostSettings()
            return BassBoostSettings(
                enabled = obj.optBoolean("enabled", false),
                intensity = obj.optDouble("intensity", 0.5).toFloat().coerceIn(0f, 1f),
                gainDb = obj.optDouble("gainDb", 3.0).toFloat().coerceIn(0f, 12f),
                frequencyHz = obj.optDouble("freq", 75.0).toFloat().coerceIn(40f, 160f),
            )
        }
    }
}

data class CompressorSettings(
    val enabled: Boolean = false,
    val thresholdDb: Float = -18f, // -40..0
    val ratio: Float = 3.0f, // 1..20
    val attackMs: Float = 15f, // 1..200
    val releaseMs: Float = 150f, // 20..1000
    val kneeDb: Float = 6f, // 0..24
    val makeupGainDb: Float = 0f, // 0..18
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("thresholdDb", thresholdDb.toDouble())
        put("ratio", ratio.toDouble())
        put("attackMs", attackMs.toDouble())
        put("releaseMs", releaseMs.toDouble())
        put("kneeDb", kneeDb.toDouble())
        put("makeupGainDb", makeupGainDb.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): CompressorSettings {
            if (obj == null) return CompressorSettings()
            return CompressorSettings(
                enabled = obj.optBoolean("enabled", false),
                thresholdDb = obj.optDouble("thresholdDb", -18.0).toFloat().coerceIn(-40f, 0f),
                ratio = obj.optDouble("ratio", 3.0).toFloat().coerceIn(1f, 20f),
                attackMs = obj.optDouble("attackMs", 15.0).toFloat().coerceIn(1f, 200f),
                releaseMs = obj.optDouble("releaseMs", 150.0).toFloat().coerceIn(20f, 1000f),
                kneeDb = obj.optDouble("kneeDb", 6.0).toFloat().coerceIn(0f, 24f),
                makeupGainDb = obj.optDouble("makeupGainDb", 0.0).toFloat().coerceIn(0f, 18f),
            )
        }
    }
}

data class LimiterSettings(
    val enabled: Boolean = true,
    val thresholdDb: Float = -1.5f, // -12..0
    val ceilingDb: Float = -0.3f, // -6..0
    val releaseMs: Float = 80f, // 10..500
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("thresholdDb", thresholdDb.toDouble())
        put("ceilingDb", ceilingDb.toDouble())
        put("releaseMs", releaseMs.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): LimiterSettings {
            if (obj == null) return LimiterSettings()
            return LimiterSettings(
                enabled = obj.optBoolean("enabled", true),
                thresholdDb = obj.optDouble("thresholdDb", -1.5).toFloat().coerceIn(-12f, 0f),
                ceilingDb = obj.optDouble("ceilingDb", -0.3).toFloat().coerceIn(-6f, 0f),
                releaseMs = obj.optDouble("releaseMs", 80.0).toFloat().coerceIn(10f, 500f),
            )
        }
    }
}

enum class StereoMode {
    STEREO,
    MONO,
}

data class StereoSettings(
    val width: Float = 1.0f, // 0..2 (0 = mono, 1 = normal, 2 = wide)
    val balance: Float = 0f, // -1 (L) .. +1 (R)
    val mode: StereoMode = StereoMode.STEREO,
    val midSideEnabled: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("width", width.toDouble())
        put("balance", balance.toDouble())
        put("mode", mode.name)
        put("midSideEnabled", midSideEnabled)
    }

    companion object {
        fun fromJson(obj: JSONObject?): StereoSettings {
            if (obj == null) return StereoSettings()
            return StereoSettings(
                width = obj.optDouble("width", 1.0).toFloat().coerceIn(0f, 2f),
                balance = obj.optDouble("balance", 0.0).toFloat().coerceIn(-1f, 1f),
                mode = runCatching { StereoMode.valueOf(obj.optString("mode", "STEREO")) }
                    .getOrDefault(StereoMode.STEREO),
                midSideEnabled = obj.optBoolean("midSideEnabled", false),
            )
        }
    }
}

enum class ReverbPreset(
    val label: String,
    val roomSize: Float,
    val wet: Float,
    val dry: Float,
    val decay: Float,
    val damping: Float,
) {
    SMALL_ROOM("Small Room", 0.30f, 0.16f, 0.90f, 0.32f, 0.55f),
    STUDIO("Studio", 0.45f, 0.22f, 0.88f, 0.45f, 0.48f),
    CONCERT_HALL("Concert Hall", 0.78f, 0.32f, 0.80f, 0.74f, 0.35f),
    LARGE_HALL("Large Hall", 0.92f, 0.38f, 0.75f, 0.88f, 0.28f),
    CUSTOM("Custom", 0.50f, 0.25f, 0.85f, 0.50f, 0.45f),
}

data class ReverbSettings(
    val enabled: Boolean = false,
    val preset: ReverbPreset = ReverbPreset.STUDIO,
    val roomSize: Float = 0.45f, // 0..1
    val wet: Float = 0.22f, // 0..1
    val dry: Float = 0.88f, // 0..1
    val decay: Float = 0.45f, // 0..1
    val damping: Float = 0.48f, // 0..1
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("preset", preset.name)
        put("roomSize", roomSize.toDouble())
        put("wet", wet.toDouble())
        put("dry", dry.toDouble())
        put("decay", decay.toDouble())
        put("damping", damping.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): ReverbSettings {
            if (obj == null) return ReverbSettings()
            return ReverbSettings(
                enabled = obj.optBoolean("enabled", false),
                preset = runCatching { ReverbPreset.valueOf(obj.optString("preset", "STUDIO")) }
                    .getOrDefault(ReverbPreset.STUDIO),
                roomSize = obj.optDouble("roomSize", 0.45).toFloat().coerceIn(0f, 1f),
                wet = obj.optDouble("wet", 0.22).toFloat().coerceIn(0f, 1f),
                dry = obj.optDouble("dry", 0.88).toFloat().coerceIn(0f, 1f),
                decay = obj.optDouble("decay", 0.45).toFloat().coerceIn(0f, 1f),
                damping = obj.optDouble("damping", 0.48).toFloat().coerceIn(0f, 1f),
            )
        }
    }
}

data class HeadphoneProfile(
    val id: String = UUID.randomUUID().toString(),
    val manufacturer: String,
    val model: String,
    val source: String = "Imported AutoEQ",
    val preampDb: Float = 0f,
    val filters: List<ParametricFilter> = emptyList(),
    val isCustom: Boolean = false,
    val isFavorite: Boolean = false,
) {
    val displayName: String
        get() = if (manufacturer.isBlank()) model else "$manufacturer $model"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("manufacturer", manufacturer)
        put("model", model)
        put("source", source)
        put("preampDb", preampDb.toDouble())
        put("isCustom", isCustom)
        put("isFavorite", isFavorite)
        put("filters", JSONArray().apply { filters.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(obj: JSONObject): HeadphoneProfile {
            val arr = obj.optJSONArray("filters")
            val parsedFilters = mutableListOf<ParametricFilter>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { parsedFilters.add(ParametricFilter.fromJson(it)) }
                }
            }
            return HeadphoneProfile(
                id = obj.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                manufacturer = obj.optString("manufacturer", "").trim(),
                model = obj.optString("model", "Unnamed").trim(),
                source = obj.optString("source", "Imported AutoEQ").trim(),
                preampDb = obj.optDouble("preampDb", 0.0).toFloat().coerceIn(-18f, 12f),
                filters = parsedFilters,
                isCustom = obj.optBoolean("isCustom", false),
                isFavorite = obj.optBoolean("isFavorite", false),
            )
        }
    }
}

data class EqPreset(
    val id: String,
    val name: String,
    val preampDb: Float = 0f,
    val bandsDb: List<Float> = List(10) { 0f },
    val isCustom: Boolean = false,
    val parametricFilters: List<ParametricFilter> = emptyList(),
    val bassTuner: BassTunerSettings? = null,
    val bassBoost: BassBoostSettings? = null,
    val compressor: CompressorSettings? = null,
    val stereo: StereoSettings? = null,
    val reverb: ReverbSettings? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("preampDb", preampDb.toDouble())
        put("isCustom", isCustom)
        put("bandsDb", JSONArray().apply { bandsDb.forEach { put(it.toDouble()) } })
        put("parametricFilters", JSONArray().apply { parametricFilters.forEach { put(it.toJson()) } })
        bassTuner?.let { put("bassTuner", it.toJson()) }
        bassBoost?.let { put("bassBoost", it.toJson()) }
        compressor?.let { put("compressor", it.toJson()) }
        stereo?.let { put("stereo", it.toJson()) }
        reverb?.let { put("reverb", it.toJson()) }
    }

    companion object {
        fun fromJson(obj: JSONObject): EqPreset {
            val bArr = obj.optJSONArray("bandsDb")
            val bands = MutableList(10) { i ->
                bArr?.optDouble(i, 0.0)?.toFloat()?.coerceIn(-12f, 12f) ?: 0f
            }
            val pArr = obj.optJSONArray("parametricFilters")
            val params = mutableListOf<ParametricFilter>()
            if (pArr != null) {
                for (i in 0 until pArr.length()) {
                    pArr.optJSONObject(i)?.let { params.add(ParametricFilter.fromJson(it)) }
                }
            }
            return EqPreset(
                id = obj.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                name = obj.optString("name", "Custom").trim().ifBlank { "Custom" },
                preampDb = obj.optDouble("preampDb", 0.0).toFloat().coerceIn(-12f, 12f),
                bandsDb = bands,
                isCustom = obj.optBoolean("isCustom", true),
                parametricFilters = params,
                bassTuner = obj.optJSONObject("bassTuner")?.let { BassTunerSettings.fromJson(it) },
                bassBoost = obj.optJSONObject("bassBoost")?.let { BassBoostSettings.fromJson(it) },
                compressor = obj.optJSONObject("compressor")?.let { CompressorSettings.fromJson(it) },
                stereo = obj.optJSONObject("stereo")?.let { StereoSettings.fromJson(it) },
                reverb = obj.optJSONObject("reverb")?.let { ReverbSettings.fromJson(it) },
            )
        }
    }
}

enum class VisualizerStyle(val label: String) {
    BARS("Bars"),
    SPECTRUM("Spectrum"),
    WAVEFORM("Waveform"),
}

data class AdvancedEqSettings(
    val enabled: Boolean = false,
    val preampDb: Float = 0f, // -12..+12
    val graphicBandsDb: List<Float> = List(10) { 0f },
    val selectedPresetId: String = "preset_flat",
    val selectedPresetName: String = "Flat",
    val parametricFilters: List<ParametricFilter> = emptyList(),
    val autoEqEnabled: Boolean = false,
    val selectedHeadphoneId: String? = null,
    val selectedHeadphoneName: String = "",
    val autoEqPreampDb: Float = 0f,
    val autoEqFilters: List<ParametricFilter> = emptyList(),
    val bassTuner: BassTunerSettings = BassTunerSettings(),
    val bassBoost: BassBoostSettings = BassBoostSettings(),
    val compressor: CompressorSettings = CompressorSettings(),
    val limiter: LimiterSettings = LimiterSettings(),
    val stereo: StereoSettings = StereoSettings(),
    val reverb: ReverbSettings = ReverbSettings(),
    val visualizerStyle: VisualizerStyle = VisualizerStyle.BARS,
) {
    fun normalizedBands(): List<Float> = List(10) { idx ->
        graphicBandsDb.getOrElse(idx) { 0f }.coerceIn(-12f, 12f)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("preampDb", preampDb.toDouble())
        put("graphicBandsDb", JSONArray().apply { normalizedBands().forEach { put(it.toDouble()) } })
        put("selectedPresetId", selectedPresetId)
        put("selectedPresetName", selectedPresetName)
        put("parametricFilters", JSONArray().apply { parametricFilters.forEach { put(it.toJson()) } })
        put("autoEqEnabled", autoEqEnabled)
        put("selectedHeadphoneId", selectedHeadphoneId ?: "")
        put("selectedHeadphoneName", selectedHeadphoneName)
        put("autoEqPreampDb", autoEqPreampDb.toDouble())
        put("autoEqFilters", JSONArray().apply { autoEqFilters.forEach { put(it.toJson()) } })
        put("bassTuner", bassTuner.toJson())
        put("bassBoost", bassBoost.toJson())
        put("compressor", compressor.toJson())
        put("limiter", limiter.toJson())
        put("stereo", stereo.toJson())
        put("reverb", reverb.toJson())
        put("visualizerStyle", visualizerStyle.name)
    }

    companion object {
        fun fromJson(obj: JSONObject): AdvancedEqSettings {
            val gArr = obj.optJSONArray("graphicBandsDb")
            val gBands = List(10) { i ->
                gArr?.optDouble(i, 0.0)?.toFloat()?.coerceIn(-12f, 12f) ?: 0f
            }
            val pArr = obj.optJSONArray("parametricFilters")
            val pFilters = mutableListOf<ParametricFilter>()
            if (pArr != null) {
                for (i in 0 until pArr.length()) {
                    pArr.optJSONObject(i)?.let { pFilters.add(ParametricFilter.fromJson(it)) }
                }
            }
            val aArr = obj.optJSONArray("autoEqFilters")
            val aFilters = mutableListOf<ParametricFilter>()
            if (aArr != null) {
                for (i in 0 until aArr.length()) {
                    aArr.optJSONObject(i)?.let { aFilters.add(ParametricFilter.fromJson(it)) }
                }
            }
            val selHpId = obj.optString("selectedHeadphoneId", "").takeIf { it.isNotBlank() }
            return AdvancedEqSettings(
                enabled = obj.optBoolean("enabled", false),
                preampDb = obj.optDouble("preampDb", 0.0).toFloat().coerceIn(-12f, 12f),
                graphicBandsDb = gBands,
                selectedPresetId = obj.optString("selectedPresetId", "preset_flat"),
                selectedPresetName = obj.optString("selectedPresetName", "Flat"),
                parametricFilters = pFilters,
                autoEqEnabled = obj.optBoolean("autoEqEnabled", false),
                selectedHeadphoneId = selHpId,
                selectedHeadphoneName = obj.optString("selectedHeadphoneName", ""),
                autoEqPreampDb = obj.optDouble("autoEqPreampDb", 0.0).toFloat().coerceIn(-18f, 12f),
                autoEqFilters = aFilters,
                bassTuner = BassTunerSettings.fromJson(obj.optJSONObject("bassTuner")),
                bassBoost = BassBoostSettings.fromJson(obj.optJSONObject("bassBoost")),
                compressor = CompressorSettings.fromJson(obj.optJSONObject("compressor")),
                limiter = LimiterSettings.fromJson(obj.optJSONObject("limiter")),
                stereo = StereoSettings.fromJson(obj.optJSONObject("stereo")),
                reverb = ReverbSettings.fromJson(obj.optJSONObject("reverb")),
                visualizerStyle = runCatching {
                    VisualizerStyle.valueOf(obj.optString("visualizerStyle", "BARS"))
                }.getOrDefault(VisualizerStyle.BARS),
            )
        }
    }
}

/**
 * Real-time DSP telemetry emitted from the active audio engine (ExoPlayer PCM processor
 * or Web Audio AnalyserNode). Never contains simulated frequency values.
 */
data class DspTelemetry(
    val spectrum: List<Float> = emptyList(), // 32..64 normalized 0..1 bins from real FFT
    val waveform: List<Float> = emptyList(), // 64..128 normalized -1..1 samples from real PCM
    val bassEnergy: Float = 0f, // 0..1
    val gainReductionDb: Float = 0f, // negative or 0 dB from real compressor
    val peakDb: Float = -60f,
    val sampleRateHz: Int = 44100,
    val channelCount: Int = 2,
    val isLive: Boolean = false,
    val webCorsBlocked: Boolean = false,
    val webAttached: Boolean = false,
)
