package com.tyranor.next.core.status

import com.tyranor.next.core.status.PlayStatusService.HikarinagiStatus
import com.tyranor.next.core.status.PlayStatusService.NextMoeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStatusSourceStateTest {
    private val applied = PlayStatusWriteDecision(applyOptimisticResult = true, triggerHikarinagiReread = false)
    private val active = NextMoeStatus(true, "doing", "main", playtimeMinutes = 120)

    private fun <T> loaded(value: T): PlayStatusSourceState<T> {
        val read = PlayStatusSourceState<T>().beginRead()
        return read.finishRead(read.opEpoch, Result.success(value))
    }

    @Test
    fun statusWriteReplacesPendingConfirmationAndRejectsOldRead() {
        val first = loaded(active).afterNextMoePlaytime(active, 180).beginRead()
        val changed = first.afterNextMoeStatus("done", active, applied)
        assertTrue(changed.pendingConfirmReread)
        assertTrue(changed.refreshNonce > first.refreshNonce)
        val next = changed.beginRead()
        assertSame(next, next.finishRead(first.opEpoch, Result.success(active)))
        assertTrue(next.reading)
        assertEquals("done", next.result?.getOrNull()?.state)
        assertEquals("main", next.result?.getOrNull()?.completion)
        assertEquals(180, next.result?.getOrNull()?.playtimeMinutes)
        val confirmed = next.finishRead(next.opEpoch, Result.success(active.copy(state = "done", playtimeMinutes = 240)))
        assertFalse(confirmed.pendingConfirmReread)
        assertEquals(240, confirmed.result?.getOrNull()?.playtimeMinutes)
    }

    @Test
    fun nextMoeStatusWritePreservesUnconfirmedPlaytimeGuardWithoutAffectingOtherSources() {
        val malformed = active.copy(playtimeMinutes = null, playtimeMalformed = true, playtimeConfirmed = false)
        val cleared = loaded(active).requireConfirmation().beginRead()
        val guarded = cleared.finishRead(cleared.opEpoch, Result.success(malformed), { it.playtimeConfirmed })
        assertFalse(guarded.pendingConfirmReread)
        assertTrue(guarded.awaitingPlaytimeConfirm)

        val written = guarded.afterNextMoeStatus("done", active, applied)
        assertFalse(written.pendingConfirmReread)
        assertTrue(written.awaitingPlaytimeConfirm)
        assertEquals("done", written.result?.getOrNull()?.state)
        assertTrue(written.result?.getOrNull()?.playtimeMalformed == true)
        assertFalse(written.canUpload { it.playtimeConfirmed })
        assertEquals(guarded.refreshNonce, written.refreshNonce)

        // 其他来源的已确认写入仍由 afterWrite 正常清除确认守卫。
        val hikarinagi = HikarinagiStatus(true, "doing", 90, true)
        val hikarinagiGuarded = loaded(hikarinagi).requireConfirmation()
        val hikarinagiWritten = hikarinagiGuarded.afterHikarinagiStatus(
            "completed",
            preservedMinutes = 90,
            written = HikarinagiStatus(true, "completed", 90, true),
            decision = applied,
        )
        assertFalse(hikarinagiWritten.pendingConfirmReread)
        assertFalse(hikarinagiWritten.awaitingPlaytimeConfirm)
        assertTrue(hikarinagiWritten.canUpload { it.timeToFinishConfirmed })
    }

    @Test
    fun unboundRetryClearsReadingAndPendingGuards() {
        val retried = loaded(active).requireConfirmation().retry()
        assertTrue(retried.reading)
        assertFalse(retried.canClearNextMoePlaytime())

        val cleared = retried.clearForUnbound()
        assertFalse(cleared.reading)
        assertFalse(cleared.pendingConfirmReread)
        assertFalse(cleared.awaitingPlaytimeConfirm)
        assertNull(cleared.result)
        assertNull(cleared.lastKnownValue)
        assertFalse(cleared.canUpload { it.playtimeConfirmed })
        assertEquals(retried.opEpoch + 1, cleared.opEpoch)
        assertEquals(retried.refreshNonce, cleared.refreshNonce)
    }

    @Test
    fun degradedNextMoeReadAllowsFirstStatusButNotUpload() {
        val empty = NextMoeStatus(false, null, playtimeConfirmed = false)
        val state = loaded(empty).afterNextMoeStatus("wish", empty, applied)
        assertEquals("wish", state.result?.getOrNull()?.state)
        assertNull(state.result?.getOrNull()?.completion)
        assertFalse(state.canUpload { it.playtimeConfirmed })
    }

    @Test
    fun clearingKeepsAggregateAndMalformedConfirmationOnlyAllowsAnotherClear() {
        val clearing = loaded(active).requireConfirmation()
        assertEquals(120, clearing.result?.getOrNull()?.playtimeMinutes)
        assertFalse(clearing.canClearNextMoePlaytime())
        val read = clearing.beginRead()
        val malformed = active.copy(playtimeMinutes = null, playtimeMalformed = true, playtimeConfirmed = false)
        val result = read.finishRead(read.opEpoch, Result.success(malformed), { it.playtimeConfirmed })
        assertTrue(result.awaitingPlaytimeConfirm)
        assertFalse(result.canUpload { it.playtimeConfirmed })
        assertTrue(result.canClearNextMoePlaytime())
        val retry = result.retry()
        assertSame(retry, retry.retry())
        assertFalse(retry.canClearNextMoePlaytime())
    }

    @Test
    fun ambiguousFailureOnlyBlocksCurrentSessionUntilConfirmedRead() {
        val state = loaded(active)
        val network = PlayStatusError.NEXTMOE_NETWORK
        assertSame(state, state.afterPlaytimeFailure(applied.copy(applyOptimisticResult = false), network))
        assertSame(state, state.afterPlaytimeFailure(applied, PlayStatusError.NEXTMOE_RATE_LIMITED))
        val read = state.afterPlaytimeFailure(applied, network).beginRead()
        assertFalse(read.canUpload { it.playtimeConfirmed })
        val failed = read.finishRead(read.opEpoch, Result.failure(IllegalStateException()))
        assertTrue(failed.pendingConfirmReread)
        val retry = failed.retry().beginRead()
        val confirmed = retry.finishRead(retry.opEpoch, Result.success(active), { it.playtimeConfirmed })
        assertTrue(confirmed.canUpload { it.playtimeConfirmed })
    }

    @Test
    fun hikarinagiStatusBeforeInitialReadDoesNotConfirmEmptyTime() {
        val first = PlayStatusSourceState<HikarinagiStatus>().beginRead()
        val updated = first.afterHikarinagiStatus("doing", null, null, applied)
        assertTrue(updated.awaitingPlaytimeConfirm)
        assertTrue(updated.pendingConfirmReread)
        assertFalse(updated.canUpload { it.timeToFinishConfirmed })
        assertSame(updated, updated.finishRead(first.opEpoch, Result.success(HikarinagiStatus(false, null))))
    }

    @Test
    fun hikarinagiMissingWriteFieldAndMalformedReadPreserveKnownMinutes() {
        val previous = HikarinagiStatus(true, "doing", 90)
        val read = loaded(previous).afterHikarinagiPlaytime(previous, 100, previous.copy(timeToFinishMinutes = null), applied)
            .beginRead()
        assertTrue(read.pendingConfirmReread)
        val malformed = HikarinagiStatus(true, "doing", null, false)
        val result = read.finishRead(read.opEpoch, Result.success(malformed), { it.timeToFinishConfirmed }, ::mergeHikarinagiStatusRead)
        assertEquals(90, result.result?.getOrNull()?.timeToFinishMinutes)
        assertFalse(result.canUpload { it.timeToFinishConfirmed })
    }
}
