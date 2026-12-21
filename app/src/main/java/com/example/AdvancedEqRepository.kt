package com.example

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Local atomic JSON persistence for Advanced DSP settings, 21 built-in + custom presets,
 * and imported/custom AutoEQ headphone profiles.
 *
 * NOTE: Does NOT fabricate headphone measurement curves. Users search manufacturers/models
 * metadata or import genuine AutoEQ ParametricEQ.txt / JSON measurement profiles.
 */
class AdvancedEqRepository(context: Context) {

    private val settingsFile = File(context.filesDir, "streamhub_dsp_settings.json")
    private val customPresetsFile = File(context.filesDir, "streamhub_eq_presets.json")
    private val headphonesFile = File(context.filesDir, "streamhub_headphones.json")
    private val favoriteHpFile = File(context.filesDir, "streamhub_headphone_favorites.json")

    fun loadSettings(): AdvancedEqSettings {
        return runCatching {
            if (!settingsFile.exists()) return AdvancedEqSettings()
            AdvancedEqSettings.fromJson(JSONObject(settingsFile.readText()))
        }.getOrDefault(AdvancedEqSettings())
    }

    fun saveSettings(settings: AdvancedEqSettings) {
        writeAtomic(settingsFile, settings.toJson().toString())
    }

    fun loadCustomPresets(): List<EqPreset> {
        return runCatching {
            if (!customPresetsFile.exists()) return emptyList()
            val arr = JSONArray(customPresetsFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(EqPreset.fromJson(it).copy(isCustom = true)) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun getAllPresets(): List<EqPreset> = BUILT_IN_PRESETS + loadCustomPresets()

    fun saveCustomPreset(name: String, settings: AdvancedEqSettings): EqPreset {
        val cleanName = name.trim().ifBlank { "Custom Preset" }
        val existing = loadCustomPresets().toMutableList()
        val preset = EqPreset(
            id = "custom_${UUID.randomUUID()}",
            name = cleanName,
            preampDb = settings.preampDb,
            bandsDb = settings.normalizedBands(),
            isCustom = true,
            parametricFilters = settings.parametricFilters,
            bassTuner = settings.bassTuner,
            bassBoost = settings.bassBoost,
            compressor = settings.compressor,
            stereo = settings.stereo,
            reverb = settings.reverb,
        )
        existing.add(preset)
        persistCustomPresets(existing)
        return preset
    }

    fun renameCustomPreset(id: String, newName: String): List<EqPreset> {
        val cleanName = newName.trim().ifBlank { return getAllPresets() }
        val updated = loadCustomPresets().map { if (it.id == id) it.copy(name = cleanName) else it }
        persistCustomPresets(updated)
        return BUILT_IN_PRESETS + updated
    }

    fun deleteCustomPreset(id: String): List<EqPreset> {
        val updated = loadCustomPresets().filterNot { it.id == id }
        persistCustomPresets(updated)
        return BUILT_IN_PRESETS + updated
    }

    fun restoreDefaultPresets(): List<EqPreset> {
        if (customPresetsFile.exists()) customPresetsFile.delete()
        return BUILT_IN_PRESETS
    }

    fun exportPresetsJson(): String {
        val root = JSONObject()
        root.put("format", "streamhub_presets_v1")
        val arr = JSONArray()
        loadCustomPresets().forEach { arr.put(it.toJson()) }
        root.put("presets", arr)
        return root.toString(2)
    }

    /**
     * Imports presets from JSON (accepts either `{ "presets": [...] }`, a raw JSON array,
     * or a single preset object). Returns count of imported presets.
     */
    fun importPresetsJson(rawText: String): Int {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return 0
        val parsed = mutableListOf<EqPreset>()
        when {
            trimmed.startsWith("[") -> {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let {
                        parsed.add(EqPreset.fromJson(it).copy(id = "custom_${UUID.randomUUID()}", isCustom = true))
                    }
                }
            }
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                val arr = obj.optJSONArray("presets")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let {
                            parsed.add(EqPreset.fromJson(it).copy(id = "custom_${UUID.randomUUID()}", isCustom = true))
                        }
                    }
                } else if (obj.has("bandsDb") || obj.has("parametricFilters")) {
                    parsed.add(EqPreset.fromJson(obj).copy(id = "custom_${UUID.randomUUID()}", isCustom = true))
                }
            }
        }
        if (parsed.isEmpty()) return 0
        val existing = loadCustomPresets().toMutableList()
        existing.addAll(parsed)
        persistCustomPresets(existing)
        return parsed.size
    }

    private fun persistCustomPresets(presets: List<EqPreset>) {
        val arr = JSONArray().apply { presets.forEach { put(it.toJson()) } }
        writeAtomic(customPresetsFile, arr.toString())
    }

    // ---- Headphone Profile Manager (no fabricated measurement curves) ----

    fun loadHeadphoneProfiles(): List<HeadphoneProfile> {
        val favs = loadFavoriteHeadphoneIds()
        return runCatching {
            if (!headphonesFile.exists()) return emptyList()
            val arr = JSONArray(headphonesFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let {
                        val p = HeadphoneProfile.fromJson(it)
                        add(p.copy(isFavorite = p.id in favs || p.isFavorite))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addOrUpdateHeadphoneProfile(profile: HeadphoneProfile): List<HeadphoneProfile> {
        val existing = loadHeadphoneProfiles().toMutableList()
        val idx = existing.indexOfFirst { it.id == profile.id }
        if (idx >= 0) existing[idx] = profile else existing.add(0, profile)
        persistHeadphones(existing)
        return existing
    }

    fun deleteHeadphoneProfile(id: String): List<HeadphoneProfile> {
        val updated = loadHeadphoneProfiles().filterNot { it.id == id }
        persistHeadphones(updated)
        val favs = loadFavoriteHeadphoneIds() - id
        persistFavoriteIds(favs)
        return updated
    }

    fun toggleFavoriteHeadphone(id: String): List<HeadphoneProfile> {
        val favs = loadFavoriteHeadphoneIds().toMutableSet()
        if (!favs.add(id)) favs.remove(id)
        persistFavoriteIds(favs)
        val updated = loadHeadphoneProfiles().map { it.copy(isFavorite = it.id in favs) }
        persistHeadphones(updated)
        return updated
    }

    fun exportHeadphonesJson(): String {
        val root = JSONObject()
        root.put("format", "streamhub_headphones_v1")
        val arr = JSONArray()
        loadHeadphoneProfiles().forEach { arr.put(it.toJson()) }
        root.put("profiles", arr)
        return root.toString(2)
    }

    /**
     * Imports either StreamHub JSON headphone profiles OR genuine AutoEQ ParametricEQ.txt content.
     */
    fun importHeadphoneContent(rawText: String, fallbackName: String): List<HeadphoneProfile> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()
        val imported = mutableListOf<HeadphoneProfile>()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            runCatching {
                if (trimmed.startsWith("[")) {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let {
                            imported.add(HeadphoneProfile.fromJson(it).copy(id = "hp_${UUID.randomUUID()}"))
                        }
                    }
                } else {
                    val obj = JSONObject(trimmed)
                    val arr = obj.optJSONArray("profiles")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let {
                                imported.add(HeadphoneProfile.fromJson(it).copy(id = "hp_${UUID.randomUUID()}"))
                            }
                        }
                    } else if (obj.has("filters") || obj.has("model")) {
                        imported.add(HeadphoneProfile.fromJson(obj).copy(id = "hp_${UUID.randomUUID()}"))
                    }
                }
            }
        } else {
            val cleanTitle = fallbackName
                .removeSuffix(".txt")
                .removeSuffix("ParametricEQ")
                .replace('_', ' ')
                .trim()
                .ifBlank { "Imported Headphone" }
            val parts = cleanTitle.split(" ", limit = 2)
            val mfg = if (parts.size > 1) parts[0] else ""
            val model = if (parts.size > 1) parts[1] else parts[0]
            parseAutoEqTxt(trimmed, mfg, model)?.let { imported.add(it) }
        }
        if (imported.isEmpty()) return emptyList()
        val current = loadHeadphoneProfiles().toMutableList()
        current.addAll(0, imported)
        persistHeadphones(current)
        return imported
    }

    private fun loadFavoriteHeadphoneIds(): Set<String> {
        return runCatching {
            if (!favoriteHpFile.exists()) return emptySet()
            val arr = JSONArray(favoriteHpFile.readText())
            buildSet {
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun persistFavoriteIds(ids: Set<String>) {
        val arr = JSONArray().apply { ids.forEach { put(it) } }
        writeAtomic(favoriteHpFile, arr.toString())
    }

    private fun persistHeadphones(profiles: List<HeadphoneProfile>) {
        val arr = JSONArray().apply { profiles.forEach { put(it.toJson()) } }
        writeAtomic(headphonesFile, arr.toString())
    }

    private fun writeAtomic(target: File, content: String) {
        runCatching {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        }
    }

    companion object {
        /**
         * Manufacturer metadata directory for browsing/categorization only.
         * No measurement curves are invented or hardcoded.
         */
        val MANUFACTURERS: List<String> = listOf(
            "All",
            "Sony",
            "Sennheiser",
            "Audio-Technica",
            "Beyerdynamic",
            "Apple",
            "Samsung",
            "Bose",
            "OnePlus",
            "JBL",
            "Moondrop",
            "KZ",
            "AKG",
            "Focal",
            "HiFiMAN",
            "Shure",
            "Nothing",
            "Soundcore",
            "Custom",
        )

        /**
         * All 21 built-in professional sound presets matching the specification.
         */
        val BUILT_IN_PRESETS: List<EqPreset> = listOf(
            EqPreset("preset_flat", "Flat", 0f, listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
            EqPreset("preset_balanced", "Balanced", -1f, listOf(1.5f, 1f, 0.5f, 0f, -0.5f, 0f, 0.5f, 1f, 1.5f, 1f)),
            EqPreset("preset_deep_bass", "Deep Bass", -3.5f, listOf(6f, 5f, 3.5f, 1.5f, 0f, -0.5f, 0f, 0.5f, 1f, 0.5f)),
            EqPreset("preset_bass_boost", "Bass Boost", -3f, listOf(4.5f, 5.5f, 4f, 1.5f, 0f, 0f, 0f, 0.5f, 1f, 1f)),
            EqPreset("preset_subwoofer", "Subwoofer", -4.5f, listOf(8f, 6.5f, 3f, 0f, -1f, -0.5f, 0f, 0.5f, 1f, 0.5f)),
            EqPreset("preset_vocal_clarity", "Vocal Clarity", -1.5f, listOf(-2f, -1.5f, -0.5f, 0f, 1.5f, 3f, 3.5f, 2f, 0.5f, 0f)),
            EqPreset("preset_vocal_presence", "Vocal Presence", -2f, listOf(-1f, -0.5f, 0f, 1f, 2.5f, 4f, 3f, 1.5f, 1f, 0.5f)),
            EqPreset("preset_rock", "Rock", -2.5f, listOf(3.5f, 2.5f, 1f, -1f, -1.5f, 0.5f, 2f, 3f, 3.5f, 2.5f)),
            EqPreset("preset_pop", "Pop", -2f, listOf(1.5f, 2.5f, 1.5f, 0f, -0.5f, 1f, 2f, 2.5f, 2f, 1.5f)),
            EqPreset("preset_electronic", "Electronic", -3f, listOf(4.5f, 4f, 2f, 0f, -1.5f, 0f, 1.5f, 3f, 4f, 3.5f)),
            EqPreset("preset_hip_hop", "Hip-Hop", -3.5f, listOf(5.5f, 5f, 2.5f, 0.5f, -1f, 0f, 1f, 1.5f, 2f, 1.5f)),
            EqPreset("preset_classical", "Classical", -1.5f, listOf(2f, 1.5f, 0.5f, 0f, 0f, 0f, 0.5f, 1.5f, 2.5f, 2f)),
            EqPreset("preset_jazz", "Jazz", -1.5f, listOf(2.5f, 1.5f, 1f, 1f, 0f, -0.5f, 0.5f, 1.5f, 2f, 1.5f)),
            EqPreset("preset_acoustic", "Acoustic", -1.5f, listOf(1.5f, 2f, 1.5f, 0.5f, 0f, 1f, 2f, 2.5f, 2f, 1f)),
            EqPreset("preset_gaming", "Gaming", -2f, listOf(3f, 2f, 0.5f, -1f, -0.5f, 1.5f, 3f, 4f, 3f, 2f)),
            EqPreset("preset_podcast", "Podcast", -1.5f, listOf(-4f, -3f, -1f, 1f, 2.5f, 3.5f, 2.5f, 1f, -0.5f, -1.5f)),
            EqPreset("preset_cinema", "Cinema", -3f, listOf(5f, 3.5f, 1.5f, -0.5f, 0f, 1.5f, 2.5f, 2f, 2.5f, 2f)),
            EqPreset("preset_treble_boost", "Treble Boost", -2.5f, listOf(0f, 0f, 0f, 0f, 0f, 1f, 2.5f, 4f, 5f, 5.5f)),
            EqPreset("preset_warm_sound", "Warm Sound", -2f, listOf(3f, 3f, 2f, 1f, 0.5f, 0f, -1f, -1.5f, -2f, -2.5f)),
            EqPreset("preset_bright_sound", "Bright Sound", -2f, listOf(-1f, -1f, -0.5f, 0f, 0.5f, 1.5f, 2.5f, 3.5f, 4f, 3.5f)),
            EqPreset("preset_custom", "Custom", 0f, listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
        )

        private val PREAMP_REGEX = Regex("""(?i)Preamp\s*:\s*([+-]?\d+(?:\.\d+)?)\s*dB""")
        private val FILTER_REGEX = Regex(
            """(?i)Filter\s+\d+\s*:\s*(ON|OFF)\s+(PK|LS|LSC|HS|HSC|LP|LPQ|HP|HPQ|NO|BP)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz(?:\s+Gain\s+([+-]?\d+(?:\.\d+)?)\s*dB)?(?:\s+Q\s+(\d+(?:\.\d+)?))?"""
        )

        /**
         * Parses a genuine AutoEQ / EqualizerAPO `ParametricEQ.txt` file into a [HeadphoneProfile].
         * Returns null if no valid filter lines are present.
         */
        fun parseAutoEqTxt(
            text: String,
            fallbackManufacturer: String = "",
            fallbackModel: String = "Imported Headphone",
        ): HeadphoneProfile? {
            var preamp = 0f
            val filters = mutableListOf<ParametricFilter>()

            text.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach

                PREAMP_REGEX.find(line)?.let { match ->
                    preamp = match.groupValues[1].toFloatOrNull()?.coerceIn(-18f, 12f) ?: 0f
                    return@forEach
                }

                FILTER_REGEX.find(line)?.let { match ->
                    val enabled = match.groupValues[1].equals("ON", ignoreCase = true)
                    val type = ParametricFilterType.fromCode(match.groupValues[2])
                    val freq = match.groupValues[3].toFloatOrNull()?.coerceIn(20f, 20000f) ?: return@forEach
                    val gain = match.groupValues[4].toFloatOrNull()?.coerceIn(-18f, 18f) ?: 0f
                    val q = match.groupValues[5].toFloatOrNull()?.coerceIn(0.1f, 18f) ?: 0.707f
                    filters.add(
                        ParametricFilter(
                            type = type,
                            frequencyHz = freq,
                            gainDb = if (type.supportsGain()) gain else 0f,
                            q = q,
                            enabled = enabled,
                        )
                    )
                }
            }

            if (filters.isEmpty()) return null
            return HeadphoneProfile(
                id = "hp_${UUID.randomUUID()}",
                manufacturer = fallbackManufacturer.trim(),
                model = fallbackModel.trim().ifBlank { "Imported Headphone" },
                source = "AutoEQ ParametricEQ",
                preampDb = preamp,
                filters = filters,
                isCustom = true,
                isFavorite = false,
            )
        }
    }
}
