package com.tyranor.next.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3KernelManager
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3KernelState
import com.tyranor.next.core.engine.krkrwgpu3.KrkrWgpu3KernelUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 每次返回前台或内核切换后重新比较当前内核与最新发布。更换游戏或离开前台时，旧轮次停止发布。 */
@Composable
internal fun rememberKrkrWgpu3KernelUpdate(
    key: Any,
    enabled: Boolean = true,
    shouldCheck: suspend () -> Boolean = { true },
): KrkrWgpu3KernelUpdate? {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val revision by KrkrWgpu3KernelManager.stateRevision.collectAsStateWithLifecycle()
    var update by remember(key) { mutableStateOf<KrkrWgpu3KernelUpdate?>(null) }
    if (enabled) LifecycleResumeEffect(key, revision) {
        val job = scope.launch {
            if (!shouldCheck()) {
                update = null
                return@launch
            }
            val result = try {
                KrkrWgpu3KernelManager.checkUpdate(app)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            ensureActive()
            update = result
        }
        onPauseOrDispose { job.cancel() }
    }
    return if (enabled) update else null
}

@Composable
internal fun KrkrWgpu3KernelUpdate.currentVersionLabel(): String = current.versionLabel()

@Composable
internal fun KrkrWgpu3KernelState.versionLabel(): String = when {
    local -> release.orEmpty()
    release == null -> stringResource(R.string.krkrwgpu3_kernel_bundled_label)
    else -> release.orEmpty()
}
