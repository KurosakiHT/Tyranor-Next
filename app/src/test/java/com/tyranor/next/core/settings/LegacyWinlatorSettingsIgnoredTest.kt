package com.tyranor.next.core.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.tyranor.next.core.game.storage.GameOverridePartitions
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D1 旧 Winlator 配置忽略策略：全局 SharedPreferences 中的 `winlator_*` 键不再读取或改写；
 * 单游戏覆盖 JSON 中遗留的 `winlator_*` 键按未知旧键保留（不崩溃、不参与设置解析、不影响其他设置）。
 */
class LegacyWinlatorSettingsIgnoredTest {

    private val legacyOverrideKeys = linkedMapOf<String, Any>(
        "winlator_mode" to "custom",
        "winlator_container_id" to "5",
        "winlator_container_name" to "LegacyContainer",
        "winlator_graphics_driver" to "turnip,zink",
        "winlator_dxwrapper" to "wined3d_gl",
        "winlator_screen_size" to "1920x1080",
        "winlator_lc_all" to "ja_JP.UTF-8",
        "winlator_tz" to "Asia/Tokyo",
        "winlator_box64_preset" to "PERFORMANCE",
        "winlator_save" to true,
    )

    @Test
    fun legacyPerGameWinlatorKeysSurviveStorageAndDoNotAffectRealSettings() {
        val blob = JSONObject().apply {
            legacyOverrideKeys.forEach { (key, value) -> put(key, value) }
            put(PerGameSettingsStore.F_RPG_DEBUG, true)
            put(PerGameSettingsStore.F_SIGLUS_LANGUAGE, "ja")
            put(PerGameSettingsStore.F_WEB_SHELL_PORT, "8080")
        }

        val row = GameOverridePartitions.split("/games/cs2", blob, 1L)
        // 旧键未被显式建模后走未知键兜底进入 tyrano 分区，整条 blob 无损往返。
        val tyrano = JSONObject(row.tyranoJson!!)
        legacyOverrideKeys.keys.forEach { assertTrue("$it preserved", tyrano.has(it)) }
        val restored = GameOverridePartitions.assemble(row)
        assertEquals(blob.length(), restored.length())
        legacyOverrideKeys.forEach { (key, value) ->
            assertEquals("legacy $key", value, restored.get(key))
        }

        // 其他引擎/设置仍按原样读取，旧键不会变成任何覆盖值。
        assertEquals(true, PerGameSettingsStore.boolFrom(restored, PerGameSettingsStore.F_RPG_DEBUG))
        assertEquals("ja", PerGameSettingsStore.strFrom(restored, PerGameSettingsStore.F_SIGLUS_LANGUAGE))
        assertEquals("8080", PerGameSettingsStore.strFrom(restored, PerGameSettingsStore.F_WEB_SHELL_PORT))
        assertNull(PerGameSettingsStore.strFrom(restored, PerGameSettingsStore.F_YURIS_FPS))
        assertNull(PerGameSettingsStore.toRenPyOverride(restored))
        assertNull(PerGameSettingsStore.toYurisOverride(restored))
        val rpg = PerGameSettingsStore.toRpgMakerOverride(restored)
        assertEquals(true, rpg?.debug)
        assertNull(rpg?.useRuby18)
        assertNull(rpg?.smoothScaling)
    }

    @Test
    fun legacyGlobalWinlatorPreferencesAreNeitherReadNorRewritten() {
        val legacyPreferences = mutableMapOf<String, Any>(
            "winlator_container_id" to 5,
            "winlator_container_name" to "LegacyContainer",
            "winlator_graphics_driver" to "turnip,zink",
            "winlator_screen_size" to "1920x1080",
            "winlator_box64_preset" to "PERFORMANCE",
            "winlator_save" to true,
            "winlator_exec_args" to "-legacy",
            "winlator_legacy_clean_version" to 3,
        )
        val prefs = RecordingPreferences(legacyPreferences)
        val context = prefs.context

        assertEquals("", EngineSettingsStore.getKrDefaultFont(context))
        assertTrue(EngineSettingsStore.isKrScopedSaveDir(context))
        assertEquals("", EngineSettingsStore.getCmvsFont(context))
        assertEquals(EngineSettingsStore.PPSSPP_VERSION_STANDARD, EngineSettingsStore.getPpssppVersion(context))
        assertEquals(EngineSettingsStore.XSYS35_RENDERER_AUTO, EngineSettingsStore.getXs35Renderer(context))

        assertTrue(prefs.requestedKeys.isNotEmpty())
        assertFalse(
            "legacy Winlator keys must not be read: ${prefs.requestedKeys.filter { it.startsWith("winlator") }}",
            prefs.requestedKeys.any { it.startsWith("winlator") },
        )
        assertEquals("no rewrite", 0, prefs.edits)
        assertEquals(legacyPreferences, prefs.values)
    }

    private class RecordingPreferences(initial: MutableMap<String, Any>) {
        val values: MutableMap<String, Any> = initial.toMutableMap()
        val requestedKeys = mutableListOf<String>()
        var edits = 0
            private set

        private val preferences: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, rawArgs ->
            val args = rawArgs ?: emptyArray()
            when (method.name) {
                "getString", "getBoolean", "getInt", "getLong", "getFloat", "getStringSet" -> {
                    val key = args[0] as String
                    requestedKeys += key
                    values[key] ?: args[1]
                }
                "getAll" -> values.toMap()
                "edit" -> {
                    edits++
                    error("legacy Winlator preferences must not be rewritten")
                }
                else -> error("unexpected SharedPreferences call: ${method.name}")
            }
        } as SharedPreferences

        val context: Context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
        }
    }
}
