package com.tyranor.next.core.status

import com.tyranor.next.core.status.PlayStatusService.HikarinagiStatus
import com.tyranor.next.core.status.PlayStatusService.NextMoeStatus

/** 单个绑定与会话内的读写状态。写入作废旧读；refreshNonce 只在需要发起新读时递增。 */
internal data class PlayStatusSourceState<T>(
    val result: Result<T>? = null,
    val lastKnownValue: T? = null,
    val opEpoch: Int = 0,
    val refreshNonce: Int = 0,
    val pendingConfirmReread: Boolean = false,
    val awaitingPlaytimeConfirm: Boolean = false,
    val reading: Boolean = false,
) {
    fun retry() = if (reading) this else copy(reading = true, refreshNonce = refreshNonce + 1)

    /** 空绑定不会发起回读：丢弃旧结果与待确认守卫，清除重试遗留的 reading 并作废旧读。 */
    fun clearForUnbound() = PlayStatusSourceState<T>(
        opEpoch = opEpoch + 1,
        refreshNonce = refreshNonce,
    )

    fun beginRead() = copy(
        opEpoch = opEpoch + 1,
        reading = true,
        result = result?.takeIf { it.isSuccess },
    )

    fun finishRead(
        epoch: Int,
        loaded: Result<T>,
        isPlaytimeConfirmed: (T) -> Boolean = { true },
        merge: (T?, T) -> T = { _, value -> value },
    ): PlayStatusSourceState<T> {
        if (epoch != opEpoch) return this
        if (loaded.isFailure) return copy(result = loaded, reading = false)
        val value = merge(lastKnownValue, loaded.getOrThrow())
        return copy(
            result = Result.success(value),
            lastKnownValue = value,
            reading = false,
            pendingConfirmReread = false,
            awaitingPlaytimeConfirm = awaitingPlaytimeConfirm && !isPlaytimeConfirmed(value),
        )
    }

    fun afterWrite(
        value: T?,
        reread: Boolean = false,
        blockPlaytime: Boolean = false,
    ) = copy(
        opEpoch = opEpoch + 1,
        reading = false,
        result = value?.let { Result.success(it) },
        lastKnownValue = value ?: lastKnownValue,
        pendingConfirmReread = reread,
        awaitingPlaytimeConfirm = reread && (awaitingPlaytimeConfirm || blockPlaytime),
        refreshNonce = if (reread) refreshNonce + 1 else refreshNonce,
    )

    /** 清除仅影响本应用；歧义失败也可能已提交。两者均不能推断远端当前值。 */
    fun requireConfirmation() = copy(
        opEpoch = opEpoch + 1,
        reading = false,
        pendingConfirmReread = true,
        awaitingPlaytimeConfirm = true,
        refreshNonce = refreshNonce + 1,
    )

    fun afterPlaytimeFailure(decision: PlayStatusWriteDecision, error: PlayStatusError) =
        if (decision.applyOptimisticResult && isAmbiguousPlaytimeMutationError(error)) requireConfirmation() else this

    fun canUpload(confirmed: (T) -> Boolean): Boolean =
        !awaitingPlaytimeConfirm && result?.getOrNull()?.let(confirmed) == true
}

internal fun PlayStatusSourceState<NextMoeStatus>.canClearNextMoePlaytime(): Boolean {
    val loaded = result?.getOrNull() ?: return false
    return !pendingConfirmReread && !reading && (!awaitingPlaytimeConfirm || loaded.playtimeMalformed)
}

internal fun PlayStatusSourceState<NextMoeStatus>.afterNextMoeStatus(
    code: String,
    initial: NextMoeStatus,
    decision: PlayStatusWriteDecision,
): PlayStatusSourceState<NextMoeStatus> {
    val live = result?.getOrNull()
    val value = NextMoeStatus(
        exists = true,
        state = code,
        completion = if (code == NextMoeWorkStates.WISH) null else initial.completion,
        playtimeMinutes = if (live != null) live.playtimeMinutes else initial.playtimeMinutes,
        playtimeMalformed = live?.playtimeMalformed == true,
        playtimeConfirmed = live?.playtimeConfirmed == true,
    )
    val written = afterWrite(
        value,
        reread = pendingConfirmReread || decision.triggerNextMoeReread,
        blockPlaytime = !value.playtimeConfirmed,
    )
    // 五态写入不撤销既有的未确认时长守卫；其余来源继续沿用 afterWrite 的清除/重建语义。
    return if (awaitingPlaytimeConfirm) written.copy(awaitingPlaytimeConfirm = true) else written
}

internal fun PlayStatusSourceState<NextMoeStatus>.afterNextMoePlaytime(
    initial: NextMoeStatus?,
    writtenMinutes: Int,
): PlayStatusSourceState<NextMoeStatus> {
    val failed = result?.isFailure == true
    val optimistic = (result?.getOrNull() ?: initial)?.let {
        applyNextMoeOptimisticPlaytime(it, writtenMinutes, liveReadFailed = failed)
    }
    // 聚合值可能来自其他应用，始终补读，不凭空构造 completion。
    return afterWrite(optimistic, reread = true, blockPlaytime = failed || optimistic?.playtimeConfirmed == false)
}

internal fun PlayStatusSourceState<HikarinagiStatus>.afterHikarinagiStatus(
    code: String,
    preservedMinutes: Int?,
    written: HikarinagiStatus?,
    decision: PlayStatusWriteDecision,
): PlayStatusSourceState<HikarinagiStatus> {
    if (written != null) {
        val rotated = decision.triggerHikarinagiReread
        return afterWrite(
            written.copy(exists = true, status = written.status ?: code),
            reread = rotated || !written.timeToFinishConfirmed,
            blockPlaytime = !rotated && !written.timeToFinishConfirmed,
        )
    }
    val fallback = resolveHikarinagiStatusWriteFallback(result?.getOrNull(), preservedMinutes)
    return afterWrite(
        HikarinagiStatus(true, code, fallback.timeToFinishMinutes, fallback.timeToFinishConfirmed),
        reread = !fallback.timeToFinishConfirmed || pendingConfirmReread || decision.triggerHikarinagiReread,
        blockPlaytime = !fallback.timeToFinishConfirmed,
    )
}

internal fun PlayStatusSourceState<HikarinagiStatus>.afterHikarinagiPlaytime(
    initial: HikarinagiStatus?,
    minutes: Int,
    written: HikarinagiStatus?,
    decision: PlayStatusWriteDecision,
): PlayStatusSourceState<HikarinagiStatus> {
    val previous = result?.getOrNull() ?: initial
    val missing = written?.timeToFinishConfirmed != true || (minutes > 0 && written.timeToFinishMinutes == null)
    val value = HikarinagiStatus(
        exists = true,
        status = written?.status ?: previous?.status,
        timeToFinishMinutes = if (missing) previous?.timeToFinishMinutes else written?.timeToFinishMinutes,
        timeToFinishConfirmed = !missing,
    )
    return afterWrite(
        value,
        reread = decision.triggerHikarinagiReread || written?.status == null || missing,
        blockPlaytime = missing || (minutes == 0 && written?.status == null),
    )
}
