package com.tyranor.next.ui.settings

import com.tyranor.next.core.game.storage.GameOverridePartitions
import com.tyranor.next.core.settings.EasyRpgOverride
import com.tyranor.next.core.settings.ImpactoOverride
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.core.settings.RenPy86Override
import com.tyranor.next.core.settings.RenPyOverride
import com.tyranor.next.core.settings.RpgMakerOverride
import com.tyranor.next.core.settings.RuffleOverride
import com.tyranor.next.core.settings.YurisOverride
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 单游戏引擎设置：打开时的空草稿被改过后，保存必须写入改后的覆盖，
 * 重新加载（分区组装 + 覆盖解析）应回显同一组值。
 *
 * 旧实现把打开弹窗时的 `val xxx = xxxOverride ?: Default()` 快照交给保存；
 * 用户拨开关只更新了 MutableState，保存仍写出全 null，重开又变回「跟随全局」。
 */
class PerGameSettingsSaveReloadTest {

    @Test
    fun yurisOverridesSurviveSaveAndReload() {
        var draft: YurisOverride? = null
        val openedSnapshot = draft ?: YurisOverride()
        draft = (draft ?: YurisOverride()).copy(
            mouseMode = true,
            prefetch = true,
            debugLog = true,
            saveCodec = "zlib",
        )
        val saved = requireNotNull(draft)

        assertNull(openedSnapshot.mouseMode)
        assertEquals(true, saved.mouseMode)

        val restored = PerGameSettingsStore.toYurisOverride(roundTrip(yurisBlob(saved)))
        assertEquals(true, restored?.mouseMode)
        assertEquals(true, restored?.prefetch)
        assertEquals(true, restored?.debugLog)
        assertEquals("zlib", restored?.saveCodec)
        assertNull(restored?.audio)
    }

    @Test
    fun renpyOverridesSurviveSaveAndReload() {
        var draft: RenPyOverride? = null
        var draft86: RenPy86Override? = null
        draft = (draft ?: RenPyOverride()).copy(vsync = true, hwVideo = false)
        draft86 = (draft86 ?: RenPy86Override()).copy(gamepad = true, vsync = false)

        val blob = JSONObject()
            .put(PerGameSettingsStore.F_RENPY_VERSION, "8.6")
        putBool(blob, PerGameSettingsStore.F_RENPY_VSYNC, draft?.vsync)
        putBool(blob, PerGameSettingsStore.F_RENPY_HW_VIDEO, draft?.hwVideo)
        putStr(blob, PerGameSettingsStore.F_RENPY86_HW_VIDEO, draft86?.hwVideo)
        putBool(blob, PerGameSettingsStore.F_RENPY86_VSYNC, draft86?.vsync)
        putBool(blob, PerGameSettingsStore.F_RENPY86_GAMEPAD, draft86?.gamepad)

        val restored = roundTrip(blob)
        val renpy = PerGameSettingsStore.toRenPyOverride(restored)
        val renpy86 = PerGameSettingsStore.toRenPy86Override(restored)
        assertEquals("8.6", PerGameSettingsStore.strFrom(restored, PerGameSettingsStore.F_RENPY_VERSION))
        assertEquals(true, renpy?.vsync)
        assertEquals(false, renpy?.hwVideo)
        assertNull(renpy?.cheats)
        assertEquals(false, renpy86?.vsync)
        assertEquals(true, renpy86?.gamepad)
        assertNull(renpy86?.autosave)
    }

    @Test
    fun ruffleOverridesSurviveSaveAndReload() {
        var draft: RuffleOverride? = null
        draft = (draft ?: RuffleOverride()).copy(backend = "vulkan", letterbox = "off")
        val saved = requireNotNull(draft)
        val blob = JSONObject()
        putStr(blob, PerGameSettingsStore.F_RUFFLE_BACKEND, saved.backend)
        putStr(blob, PerGameSettingsStore.F_RUFFLE_LETTERBOX, saved.letterbox)

        val restored = PerGameSettingsStore.toRuffleOverride(roundTrip(blob))
        assertEquals("vulkan", restored?.backend)
        assertEquals("off", restored?.letterbox)
        assertNull(restored?.quality)
    }

    @Test
    fun impactoOverridesSurviveSaveAndReload() {
        var draft: ImpactoOverride? = null
        draft = (draft ?: ImpactoOverride()).copy(vsync = true, debugMode = false, logLevel = "warn")
        val saved = requireNotNull(draft)
        val blob = JSONObject()
        putBool(blob, PerGameSettingsStore.F_IMPACTO_VSYNC, saved.vsync)
        putBool(blob, PerGameSettingsStore.F_IMPACTO_DEBUG_MODE, saved.debugMode)
        putStr(blob, PerGameSettingsStore.F_IMPACTO_LOG_LEVEL, saved.logLevel)

        val restored = PerGameSettingsStore.toImpactoOverride(roundTrip(blob))
        assertEquals(true, restored?.vsync)
        assertEquals(false, restored?.debugMode)
        assertEquals("warn", restored?.logLevel)
        assertNull(restored?.subtitles)
    }

    @Test
    fun easyRpgOverridesSurviveSaveAndReload() {
        var draft: EasyRpgOverride? = null
        draft = (draft ?: EasyRpgOverride()).copy(vsync = true, showFps = false, encoding = "utf8")
        val saved = requireNotNull(draft)
        val blob = JSONObject()
        putBool(blob, PerGameSettingsStore.F_EASYRPG_VSYNC, saved.vsync)
        putBool(blob, PerGameSettingsStore.F_EASYRPG_SHOW_FPS, saved.showFps)
        putStr(blob, PerGameSettingsStore.F_EASYRPG_ENCODING, saved.encoding)

        val restored = PerGameSettingsStore.toEasyRpgOverride(roundTrip(blob))
        assertEquals(true, restored?.vsync)
        assertEquals(false, restored?.showFps)
        assertEquals("utf8", restored?.encoding)
        assertNull(restored?.stretch)
    }

    @Test
    fun rpgMakerRgssOverridesSurviveSaveAndReload() {
        var draft: RpgMakerOverride? = null
        draft = (draft ?: RpgMakerOverride()).copy(vsync = true, debug = false, windowSize = "1280x720")
        val saved = requireNotNull(draft)
        val blob = JSONObject()
        putBool(blob, PerGameSettingsStore.F_RPG_VSYNC, saved.vsync)
        putBool(blob, PerGameSettingsStore.F_RPG_DEBUG, saved.debug)
        putStr(blob, PerGameSettingsStore.F_RPG_WINDOW_SIZE, saved.windowSize)

        val restored = PerGameSettingsStore.toRpgMakerOverride(roundTrip(blob))
        assertEquals(true, restored?.vsync)
        assertEquals(false, restored?.debug)
        assertEquals("1280x720", restored?.windowSize)
        assertNull(restored?.cheats)
    }

    @Test
    fun saveReadsLatestMutableDraftInsteadOfOpenedSnapshot() {
        val source = perGameSettingsSource()
        val saveBody = source.substringAfter("fun save() {").substringBefore("val motionEnhanced")
        listOf(
            "renpyOverride ?: RenPyOverride()",
            "renpy86Override ?: RenPy86Override()",
            "rpgmOverride ?: RpgMakerOverride()",
            "ruffleOverride ?: RuffleOverride()",
            "impactoOverride ?: ImpactoOverride()",
            "easyRpgOverride ?: EasyRpgOverride()",
            "yurisOverride ?: YurisOverride()",
        ).forEach { needle ->
            assertTrue("save() 必须读取最新草稿：$needle", saveBody.contains(needle))
        }
        listOf(
            "setRenPyOverrides(ctx, gid, renpyVersion, renpy)",
            "setRenPy86Overrides(ctx, gid, renpy86)",
            "yuris.mouseMode",
            "yuris.prefetch",
            "yuris.debugLog",
            "ruffle.backend",
            "impacto.vsync",
            "easyRpg.vsync",
            "rpgm.vsync",
        ).forEach { stale ->
            assertTrue("save() 不得再写入打开时的组合快照：$stale", !saveBody.contains(stale))
        }
        assertTrue(source.contains("val commitLatest by rememberUpdatedState { commitPerGameSettings() }"))
        assertTrue(source.contains("onClick = { commitLatest() }"))
    }

    @Test
    fun followGlobalClearsPreviousOverrideOnReload() {
        var draft: YurisOverride? = YurisOverride(mouseMode = true, prefetch = true)
        draft = requireNotNull(draft).copy(mouseMode = null)
        val saved = requireNotNull(draft)
        val blob = yurisBlob(YurisOverride(mouseMode = true, prefetch = true))
        if (saved.mouseMode == null) blob.remove(PerGameSettingsStore.F_YURIS_MOUSE_MODE)
        else blob.put(PerGameSettingsStore.F_YURIS_MOUSE_MODE, saved.mouseMode)

        val restored = PerGameSettingsStore.toYurisOverride(roundTrip(blob))
        assertNull(restored?.mouseMode)
        assertEquals(true, restored?.prefetch)
    }

    private fun perGameSettingsSource(): String {
        val candidates = listOf(
            File("src/main/java/com/tyranor/next/ui/settings/PerGameSettingsScreen.kt"),
            File("app/src/main/java/com/tyranor/next/ui/settings/PerGameSettingsScreen.kt"),
        )
        return candidates.first { it.isFile }.readText()
    }

    private fun yurisBlob(override: YurisOverride): JSONObject {
        val blob = JSONObject()
        putBool(blob, PerGameSettingsStore.F_YURIS_MOUSE_MODE, override.mouseMode)
        putBool(blob, PerGameSettingsStore.F_YURIS_PREFETCH, override.prefetch)
        putBool(blob, PerGameSettingsStore.F_YURIS_DEBUG_LOG, override.debugLog)
        putStr(blob, PerGameSettingsStore.F_YURIS_SAVE_CODEC, override.saveCodec)
        putBool(blob, PerGameSettingsStore.F_YURIS_AUDIO, override.audio)
        return blob
    }

    private fun roundTrip(blob: JSONObject): JSONObject =
        GameOverridePartitions.assemble(GameOverridePartitions.split("/games/demo", blob, 1L))

    private fun putBool(blob: JSONObject, key: String, value: Boolean?) {
        if (value == null) blob.remove(key) else blob.put(key, value)
    }

    private fun putStr(blob: JSONObject, key: String, value: String?) {
        if (value == null) blob.remove(key) else blob.put(key, value)
    }
}
