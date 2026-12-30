package com.tyranor.next.core.engine.mkxp

import com.tyranor.next.core.settings.EngineSettingsStore
import org.json.JSONObject

/**
 * Maps the retained RGSS preferences to the host-whitelisted mkxp-z config keys.
 *
 * The native side (`mkxp_managed_config.cpp`) rejects unknown keys and
 * validates ranges. Values without a verified native equivalent stay in the
 * old preference store as read-only history and are deliberately not passed.
 */
object MkxpManagedConfig {
    fun from(settings: EngineSettingsStore.Mkxp): String = toJson(settings).toString()

    /** Legacy projection kept for callers/tests still holding the old RGSS settings type. */
    fun from(settings: EngineSettingsStore.RpgMaker): String = toJson(EngineSettingsStore.Mkxp.fromLegacy(settings)).toString()

    internal fun toJson(settings: EngineSettingsStore.Mkxp): JSONObject {
        return buildJson(settings)
    }

    /** Legacy projection kept for existing regression tests. */
    internal fun toJson(settings: EngineSettingsStore.RpgMaker): JSONObject =
        buildJson(EngineSettingsStore.Mkxp.fromLegacy(settings))

    private fun buildJson(settings: EngineSettingsStore.Mkxp): JSONObject {
        val json = JSONObject()
        val smooth = if (settings.smoothScaling) 1 else 0
        json.put("smoothScaling", smooth)
        json.put("smoothScalingDown", smooth)
        json.put("bitmapSmoothScaling", smooth)
        json.put("bitmapSmoothScalingDown", smooth)
        json.put("vsync", settings.vsync)
        json.put("frameSkip", settings.frameSkip)
        // Windows-authored RGSS projects reference assets with arbitrary casing
        // ("Graphics/System/Window" vs "window.png" / RTP "Window.png"). Android's
        // filesystem is case-sensitive, so the engine's case-insensitive path cache
        // is mandatory for every managed launch regardless of the legacy toggle.
        json.put("pathCache", true)
        json.put("debugMode", settings.debug)

        parseWindowSize(settings.windowSize)?.let { (width, height) ->
            if (settings.windowSize != EngineSettingsStore.RPG_WINDOW_SIZE_DEFAULT) {
                json.put("defScreenW", width)
                json.put("defScreenH", height)
            }
        }
        parseFontScale(settings.fontScale)?.let { json.put("fontScale", it) }
        return json
    }

    private fun parseWindowSize(value: String): Pair<Int, Int>? {
        val parts = value.trim().split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        if (width !in 1..4096 || height !in 1..4096) return null
        return width to height
    }

    private fun parseFontScale(value: String): Double? {
        val scale = value.trim().toDoubleOrNull() ?: return null
        if (scale.isNaN() || scale !in 0.0..4.0) return null
        return scale
    }
}
