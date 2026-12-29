package com.tyranor.next.ui.game

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.engine.ocs2.Cs2DiscImporter
import com.tyranor.next.core.engine.ocs2.Cs2DiscOutcome
import com.tyranor.next.core.engine.ocs2.Cs2DiscProgress
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.storage.AllFilesAccess
import com.tyranor.next.core.unpack.ArchiveOpGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.CoroutineContext

/** 镜像提取跨旋转与页面切换保持运行，同一时间只处理一个目录。 */
internal class Cs2DiscImportViewModel : ViewModel() {
    enum class Problem { ALL_FILES_ACCESS, DIRECTORY_UNAVAILABLE, NO_IMAGE, BUSY, FAILED }

    sealed interface State {
        data object Idle : State

        /** [progress] 为 null 时还在查找或识别镜像。 */
        data class Working(val progress: Cs2DiscProgress?) : State
        data class Finished(val directory: Uri, val outcomes: List<Cs2DiscOutcome>) : State
        data class Failed(val problem: Problem) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set
    private var job: Job? = null

    fun start(context: Context, directory: Uri) {
        if (state is State.Working) return
        if (AllFilesAccess.isMissing()) {
            state = State.Failed(Problem.ALL_FILES_ACCESS)
            return
        }
        // 与解包 / 封包共用进程级闸门，避免多窗口同时往一个目录写同名临时文件。
        if (!ArchiveOpGate.tryLock()) {
            state = State.Failed(Problem.BUSY)
            return
        }
        val app = context.applicationContext
        state = State.Working(null)
        job = viewModelScope.launch {
            // 中途取消或出错时，已经提取好的游戏仍要告诉用户，并保留扫描入口。
            val outcomes = ArrayList<Cs2DiscOutcome>()
            var result: State = State.Idle
            try {
                result = withContext(Dispatchers.IO) { import(app, directory, outcomes, coroutineContext) }
            } catch (cancelled: CancellationException) {
                if (outcomes.isNotEmpty()) result = State.Finished(directory, outcomes)
                throw cancelled
            } catch (error: Exception) {
                AppDiagnostics.record(AppDiagnosticOperation.CS2_DISC, "IMPORT", error = error)
                Log.w("Cs2DiscImport", "Could not import disc images", error)
                result = if (outcomes.isEmpty()) State.Failed(Problem.FAILED) else State.Finished(directory, outcomes)
            } finally {
                ArchiveOpGate.unlock()
                state = result
            }
        }
    }

    private fun import(
        context: Context,
        directory: Uri,
        outcomes: MutableList<Cs2DiscOutcome>,
        coroutineContext: CoroutineContext,
    ): State {
        val root = GamePathUtils.resolveLocalDirectory(context, directory.toString(), allowSafOnly = false)?.let(::File)
            // Android 10 及以下没授予存储权限时，目录存在但列不出内容。
            ?.takeIf { it.listFiles() != null }
            ?: return State.Failed(Problem.DIRECTORY_UNAVAILABLE)
        Cs2DiscImporter.deleteStaleStaging(root)
        val checkCancelled = { coroutineContext.ensureActive() }
        val images = Cs2DiscImporter.findImages(root, checkCancelled)
        if (images.isEmpty()) return State.Failed(Problem.NO_IMAGE)
        images.forEachIndexed { index, image ->
            var lastUpdate = 0L
            outcomes += Cs2DiscImporter.import(image, root, checkCancelled) { copied, total ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastUpdate >= PROGRESS_INTERVAL_MS || copied == total) {
                    lastUpdate = now
                    val progress = Cs2DiscProgress(image.name, index + 1, images.size, copied, total)
                    viewModelScope.launch { if (state is State.Working) state = State.Working(progress) }
                }
            }
        }
        return State.Finished(directory, outcomes)
    }

    fun cancel() {
        job?.cancel()
    }

    fun dismiss() {
        if (state !is State.Working) state = State.Idle
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 100L
    }
}
