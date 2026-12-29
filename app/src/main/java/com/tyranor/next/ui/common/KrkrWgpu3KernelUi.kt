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
    if (!enabled) return null
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val revision by KrkrWgpu3KernelManager.stateRevision.collectAsStateWithLifecycle()
    var update by remember(key, revision) { mutableStateOf<KrkrWgpu3KernelUpdate?>(null) }
    LifecycleResumeEffect(key, revision) {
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
                null
            }
            ensureActive()
            update = result
        }
        onPauseOrDispose { job.cancel() }
    }
    return update
}

@Composable
internal fun KrkrWgpu3KernelUpdate.versionSummary(compact: Boolean): String {
    val release = current.release
    if (compact) {
        val shortLabel = when {
            current.local -> stringResource(R.string.krkrwgpu3_kernel_local_short)
            release == null -> stringResource(R.string.krkrwgpu3_kernel_bundled_short)
            else -> release.substringAfterLast('-')
        }
        return stringResource(R.string.krkrwgpu3_kernel_versions_short, shortLabel, latestVersion.substringAfterLast('-'))
    }
    val label = release ?: stringResource(R.string.krkrwgpu3_kernel_bundled_label)
    return stringResource(R.string.engine_module_update_versions, label, latestVersion)
}
