package com.tyranor.next.ui.game

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.AppSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStatusWriteDecisionTest {
    private val baseGame = ScanGame(
        title = "Demo",
        uri = "content://games/demo",
        engine = EngineType.KIRIKIRI,
        launchTarget = "/games/demo",
        bangumiId = "4154",
        hikarinagiId = "hkn-1",
    )

    @Test
    fun playtimeInputParsingAndSubDialogReconciliationValidateBounds() {
        assertEquals(0, parsePlaytimeMinutesInput("0", 0, 60_000))
        assertEquals(720, parsePlaytimeMinutesInput(" 720 ", 0, 60_000))
        assertEquals(60_000, parsePlaytimeMinutesInput("60000", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("-50", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("12.5", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("1:30", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("１２３", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("60001", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("00123456", 0, 60_000))
        assertNull(parsePlaytimeMinutesInput("99999999999999999999", 0, 60_000))

        // 输入截断不切裂 UTF-16 代理对
        val emoji = "\uD83D\uDE00"
        val atSurrogateBoundary = "1".repeat(31) + emoji
        val clamped = clampPlaytimeInputChars(atSurrogateBoundary, 32)
        assertEquals(31, clamped.length)
        assertFalse(Character.isHighSurrogate(clamped.last()))
        assertEquals("1".repeat(32), clampPlaytimeInputChars("1".repeat(40), 32))

        // 读回未就绪时不预填本地值防闪变；Hikarinagi 优先远端、其次本地上限截断；
        // 未萌 NextMoe 跨应用聚合值仅展示不预填，仅采用本地统计或留空防误把其他应用最大值写成 Tyranor Next 上报
        assertEquals("", preferredPlaytimeInputText(readReady = false, remoteMinutes = null, localPlaytimeMinutes = 90, maxMinutes = 60_000))
        assertEquals("720", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = 90, maxMinutes = 60_000, preferRemoteValue = true))
        assertEquals("90", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = 90, maxMinutes = 60_000, preferRemoteValue = false))
        assertEquals("", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = null, maxMinutes = 60_000, preferRemoteValue = false))
        assertEquals("90", preferredPlaytimeInputText(readReady = true, remoteMinutes = null, localPlaytimeMinutes = 90, maxMinutes = 60_000))
        assertEquals("60000", preferredPlaytimeInputText(readReady = true, remoteMinutes = 720, localPlaytimeMinutes = 75_000, maxMinutes = 60_000, preferRemoteValue = false))
        assertEquals("60000", preferredPlaytimeInputText(readReady = true, remoteMinutes = null, localPlaytimeMinutes = 75_000, maxMinutes = 60_000))
        assertEquals("", preferredPlaytimeInputText(readReady = true, remoteMinutes = null, localPlaytimeMinutes = null, maxMinutes = 60_000))

        assertTrue(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_NEXTMOE))
        assertTrue(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_HIKARINAGI))
        assertFalse(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_BANGUMI))
        assertFalse(supportsPlaytimeSync(AppSettingsStore.COVER_SOURCE_VNDB))

        val boundGame = baseGame.copy(nextmoeId = "207379", hikarinagiId = "hkn-1", bangumiId = "4154")
        assertEquals(
            AppSettingsStore.COVER_SOURCE_NEXTMOE,
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
        // 二级弹窗关闭或切换来源时，三级时长弹窗同步失效
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = null,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_HIKARINAGI,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
                playtimeSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
            ),
        )
        assertNull(
            reconcilePlayStatusPlaytimeSource(
                baseGame.copy(nextmoeId = null),
                pickSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
                playtimeSource = AppSettingsStore.COVER_SOURCE_NEXTMOE,
            ),
        )
    }

    @Test
    fun reconcilePlayStatusSubDialogSourcesDropsStalePickAndBindSourcesAfterRotation() {
        val boundGame = baseGame.copy(bangumiId = "4154", vndbId = null)
        assertEquals(
            AppSettingsStore.COVER_SOURCE_BANGUMI to AppSettingsStore.COVER_SOURCE_VNDB,
            reconcilePlayStatusSubDialogSources(
                boundGame,
                pickSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
                bindSource = AppSettingsStore.COVER_SOURCE_VNDB,
            ),
        )
        // 异步解绑落库并旋转后，bangumiId 已清空 -> 状态选择子窗必须自动关闭
        // 异步绑定落库并旋转后，vndbId 已存在 -> 搜索绑定子窗必须自动关闭
        val afterMutation = baseGame.copy(bangumiId = null, vndbId = "v562")
        assertEquals(
            null to null,
            reconcilePlayStatusSubDialogSources(
                afterMutation,
                pickSource = AppSettingsStore.COVER_SOURCE_BANGUMI,
                bindSource = AppSettingsStore.COVER_SOURCE_VNDB,
            ),
        )
    }
}
