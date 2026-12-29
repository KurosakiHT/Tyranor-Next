package com.tyranor.next.core.status

import com.tyranor.next.core.auth.BangumiAuthStore
import com.tyranor.next.core.auth.HikarinagiAuthStore
import com.tyranor.next.core.auth.NextMoeAuthStore
import com.tyranor.next.core.auth.VndbAuthStore
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.AppSettingsStore

/**
 * 合并 Hikarinagi 回读结果：
 * 仅当回读携带已确认的时长证据（`timeToFinishConfirmed == true`，含显式 `null` 或 `0` 清空）时
 * 替换分钟值；若回读返回未确认的畸形 `time_to_finish_minutes`（`timeToFinishConfirmed == false`），
 * 保留最近已知的分钟值并维持 `timeToFinishConfirmed = false`，避免来源摘要丢失最近已知耗时。
 */
internal fun mergeHikarinagiStatusRead(
    previous: PlayStatusService.HikarinagiStatus?,
    loaded: PlayStatusService.HikarinagiStatus,
): PlayStatusService.HikarinagiStatus = if (!loaded.timeToFinishConfirmed && previous?.timeToFinishMinutes != null) {
    loaded.copy(timeToFinishMinutes = previous.timeToFinishMinutes)
} else {
    loaded
}

internal data class HikarinagiStatusWriteFallback(
    val timeToFinishMinutes: Int?,
    val timeToFinishConfirmed: Boolean,
)

/**
 * 计算 Hikarinagi 五态写入响应未携带可确认时长时的回退状态：
 * 仅当当前已有已确认的远端回读结果（含「已确认空值」）时沿用其确认态；
 * 若初次 GET 未完成、读取失败或先前时长本身未确认，必须保持 `timeToFinishConfirmed = false`，
 * 避免把未知远端耗时误当作已确认空值放行后续覆盖写入。
 */
internal fun resolveHikarinagiStatusWriteFallback(
    livePrevious: PlayStatusService.HikarinagiStatus?,
    preservedMinutes: Int?,
): HikarinagiStatusWriteFallback = if (livePrevious != null) {
    HikarinagiStatusWriteFallback(
        timeToFinishMinutes = livePrevious.timeToFinishMinutes,
        timeToFinishConfirmed = livePrevious.timeToFinishConfirmed,
    )
} else {
    HikarinagiStatusWriteFallback(
        timeToFinishMinutes = preservedMinutes,
        timeToFinishConfirmed = false,
    )
}

/**
 * 构造未萌游玩时长写入成功后的乐观状态：
 * 跨应用聚合值按 `maxOf(previous, written)` 乐观展示，同时保留写入前已知的
 * `playtimeMalformed` / `playtimeConfirmed` 标记；若在途确认回读已失败（[liveReadFailed]），
 * 则显式置 `playtimeConfirmed = false`，避免在新的确认回读返回前错误放行上传门控。
 */
internal fun applyNextMoeOptimisticPlaytime(
    previous: PlayStatusService.NextMoeStatus,
    writtenMinutes: Int,
    liveReadFailed: Boolean = false,
): PlayStatusService.NextMoeStatus {
    val optimisticMinutes = previous.playtimeMinutes?.let { maxOf(it, writtenMinutes) } ?: writtenMinutes
    return previous.copy(
        playtimeMinutes = optimisticMinutes,
        playtimeConfirmed = previous.playtimeConfirmed && !liveReadFailed,
    )
}

/**
 * 判定时长写/删失败是否属于「服务端可能已提交但响应丢失/畸形」的歧义故障：
 * 此类故障须立即失效抽屉摘要缓存并触发确认回读，避免保留陈旧的 `Ready` 值或缓存摘要。
 */
internal fun isAmbiguousPlaytimeMutationError(error: PlayStatusError): Boolean = when (error) {
    PlayStatusError.NEXTMOE_NETWORK,
    PlayStatusError.HIKARINAGI_NETWORK,
    PlayStatusError.UNKNOWN,
    -> true
    else -> false
}

/**
 * 写操作回落到 UI 时的状态决策：
 * - [applyOptimisticResult]：目标绑定与登录会话代次（区别于后台刷新递增的 credentialEpoch）均仍一致时为 true；
 * - [triggerBangumiReread]：同登录会话期间 Bangumi 发生了令牌轮换时为 true，写后追加一次确认回读；
 * - [triggerHikarinagiReread]：同登录会话期间 Hikarinagi 发生了令牌轮换时为 true，写后追加一次确认回读；
 * - [triggerNextMoeReread]：同登录会话期间未萌 NextMoe 发生了令牌轮换时为 true，写后追加一次确认回读。
 */
internal data class PlayStatusWriteDecision(
    val applyOptimisticResult: Boolean,
    val triggerHikarinagiReread: Boolean,
    val triggerNextMoeReread: Boolean = false,
    val triggerBangumiReread: Boolean = false,
)

internal fun evaluatePlayStatusWriteDecision(
    source: String,
    targetUri: String,
    boundId: String,
    sourceSessionEpoch: Long,
    sourceCredentialEpoch: Long,
    latestGame: ScanGame,
    liveBangumiSessionEpoch: Long = BangumiAuthStore.sessionEpoch.value,
    liveVndbSessionEpoch: Long = VndbAuthStore.sessionEpoch.value,
    liveHikarinagiSessionEpoch: Long = HikarinagiAuthStore.sessionEpoch.value,
    liveHikarinagiCredentialEpoch: Long = HikarinagiAuthStore.credentialEpoch.value,
    liveNextMoeSessionEpoch: Long = NextMoeAuthStore.sessionEpoch.value,
    liveNextMoeCredentialEpoch: Long = NextMoeAuthStore.credentialEpoch.value,
    liveBangumiCredentialEpoch: Long = BangumiAuthStore.credentialEpoch.value,
): PlayStatusWriteDecision {
    val stillSameSession = latestGame.uri == targetUri && when (source) {
        AppSettingsStore.COVER_SOURCE_BANGUMI ->
            latestGame.bangumiId == boundId && liveBangumiSessionEpoch == sourceSessionEpoch
        AppSettingsStore.COVER_SOURCE_VNDB ->
            latestGame.vndbId == boundId && liveVndbSessionEpoch == sourceSessionEpoch
        AppSettingsStore.COVER_SOURCE_HIKARINAGI ->
            latestGame.hikarinagiId == boundId && liveHikarinagiSessionEpoch == sourceSessionEpoch
        AppSettingsStore.COVER_SOURCE_NEXTMOE ->
            latestGame.nextmoeId == boundId && liveNextMoeSessionEpoch == sourceSessionEpoch
        else -> false
    }
    val triggerBangumiReread = stillSameSession &&
        source == AppSettingsStore.COVER_SOURCE_BANGUMI &&
        liveBangumiCredentialEpoch != sourceCredentialEpoch
    val triggerHikarinagiReread = stillSameSession &&
        source == AppSettingsStore.COVER_SOURCE_HIKARINAGI &&
        liveHikarinagiCredentialEpoch != sourceCredentialEpoch
    val triggerNextMoeReread = stillSameSession &&
        source == AppSettingsStore.COVER_SOURCE_NEXTMOE &&
        liveNextMoeCredentialEpoch != sourceCredentialEpoch
    return PlayStatusWriteDecision(
        applyOptimisticResult = stillSameSession,
        triggerHikarinagiReread = triggerHikarinagiReread,
        triggerNextMoeReread = triggerNextMoeReread,
        triggerBangumiReread = triggerBangumiReread,
    )
}
