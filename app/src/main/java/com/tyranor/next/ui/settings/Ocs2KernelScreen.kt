package com.tyranor.next.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.ocs2.Ocs2DownloadStatus
import com.tyranor.next.core.engine.ocs2.Ocs2KernelError
import com.tyranor.next.core.engine.ocs2.Ocs2KernelManager
import com.tyranor.next.core.engine.ocs2.Ocs2KernelRelease
import com.tyranor.next.core.engine.ocs2.Ocs2KernelState
import com.tyranor.next.core.engine.ocs2.Ocs2ReleasesResult
import com.tyranor.next.theme.LocalShelfBookLeaf
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppScreenActivity
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.BottomInsetSpacer
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.MotionLinearProgressIndicator
import com.tyranor.next.ui.common.NoRippleButton
import com.tyranor.next.ui.common.NoRippleTextButton
import com.tyranor.next.ui.common.appRowHorizontalPadding
import com.tyranor.next.ui.common.motion.ProvideEntrance
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.motion.startActivityWithPageTransition
import com.tyranor.next.ui.common.notice.AppNotice
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

class Ocs2KernelActivity : AppScreenActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setAppScreenContent {
            ProvideEntrance { Ocs2KernelScreen() }
        }
    }

    companion object {
        fun createIntent(context: Context): Intent =
            Intent(context, Ocs2KernelActivity::class.java)
    }
}

/** 打开 OCS2 运行库切换与更新页。设置入口与游戏操作共用。 */
internal fun openOcs2KernelPage(context: Context) {
    startActivityWithPageTransition(context, Ocs2KernelActivity.createIntent(context))
}

/** 「游戏盒」翻开的书里打开运行库切换与更新，全程留在书页内。 */
@Composable
internal fun Ocs2KernelDialog(onDismiss: () -> Unit) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.ocs2_kernel_entry),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = { Ocs2KernelScreen(inBook = true) },
        textScrollEnabled = false,
        actions = listOf(
            DialogActionButton(
                text = stringResource(R.string.common_close),
                role = DialogActionRole.Cancel,
            ) { onDismiss() },
        ),
    )
}

/** Secondary page for viewing the latest three ocs2 runtimes and switching runtime pairs. */
@Composable
internal fun Ocs2KernelScreen(inBook: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloadStatus by Ocs2KernelManager.downloadStatus.collectAsStateWithLifecycle()
    val revision by Ocs2KernelManager.stateRevision.collectAsStateWithLifecycle()
    var current by remember(revision) { mutableStateOf<Ocs2KernelState?>(null) }
    LaunchedEffect(revision) { current = Ocs2KernelManager.currentState(context) }
    val state = current
    var releases by remember { mutableStateOf<List<Ocs2KernelRelease>>(emptyList()) }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<Ocs2KernelError?>(null) }
    var restoring by remember { mutableStateOf(false) }

    fun load() {
        if (loading && loaded) return
        loading = true
        loadError = null
        scope.launch {
            when (val result = Ocs2KernelManager.loadReleases()) {
                is Ocs2ReleasesResult.Success -> {
                    releases = result.releases
                    loadError = null
                }
                is Ocs2ReleasesResult.Failed -> loadError = result.error
            }
            loading = false
            loaded = true
        }
    }

    LaunchedEffect(Unit) { load() }
    LaunchedEffect(state, releases) {
        if (state != null && releases.isNotEmpty() && releases.none { it.tag == selectedTag }) {
            selectedTag = state.release?.takeIf { tag -> releases.any { it.tag == tag } }
                ?: releases.first().tag
        }
    }

    val downloadInProgress = downloadStatus is Ocs2DownloadStatus.Downloading
    val selectedRelease = releases.firstOrNull { it.tag == selectedTag }
    val selectedActive = selectedRelease != null && isActiveRelease(state, selectedRelease)

    fun restoreBundled() {
        if (downloadInProgress || restoring) return
        restoring = true
        scope.launch {
            try {
                if (!Ocs2KernelManager.useBundled(context)) {
                    AppNotice.makeText(
                        context,
                        R.string.ocs2_kernel_restore_failed,
                        Toast.LENGTH_SHORT,
                        AppNotice.Kind.Failure,
                    ).show()
                    return@launch
                }
                Ocs2KernelManager.clearFinishedStatus()
                AppNotice.makeText(
                    context,
                    R.string.ocs2_kernel_restore_success,
                    Toast.LENGTH_SHORT,
                    AppNotice.Kind.Success,
                ).show()
            } finally {
                restoring = false
            }
        }
    }

    val currentRelease = state?.release?.let { tag ->
        releases.firstOrNull { it.tag == tag }
    }
    val currentKernelLabel = when {
        state == null -> stringResource(R.string.common_loading)
        state.release == null -> stringResource(R.string.ocs2_kernel_current_builtin)
        else -> stringResource(
            R.string.ocs2_kernel_current_downloaded,
            currentRelease?.name ?: state.release.orEmpty(),
        )
    }

    val kernelList: @Composable (Modifier) -> Unit = { listModifier ->
        LazyColumn(
            modifier = listModifier,
            contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Box(Modifier.staggeredEntrance(0)) {
                    EngineCard(stringResource(R.string.ocs2_kernel_current_title)) {
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = appRowHorizontalPadding(), vertical = 8.dp),
                        ) {
                            Text(
                                currentKernelLabel,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val stateValue = state
                            if (stateValue != null) {
                                Text(
                                    stringResource(
                                        R.string.ocs2_kernel_sha_label,
                                        stateValue.engineSha256.orEmpty(),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                Text(
                                    stringResource(
                                        R.string.ocs2_kernel_cxx_sha_label,
                                        stateValue.cxxSha256.orEmpty(),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            Text(
                                stringResource(R.string.ocs2_kernel_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
            item {
                Box(Modifier.staggeredEntrance(1)) {
                    EngineCard(
                        stringResource(R.string.ocs2_kernel_versions_title),
                        pressGroup = false,
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            when {
                                !loaded || (loading && releases.isEmpty()) -> Text(
                                    stringResource(R.string.ocs2_kernel_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = appRowHorizontalPadding(), vertical = 12.dp),
                                )
                                releases.isEmpty() -> Column(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = appRowHorizontalPadding(), vertical = 8.dp),
                                ) {
                                    Text(
                                        stringResource(
                                            (loadError ?: Ocs2KernelError.NETWORK).messageRes(),
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    NoRippleTextButton(
                                        text = stringResource(R.string.ocs2_kernel_retry),
                                        modifier = Modifier.align(Alignment.End),
                                        onClick = { load() },
                                    )
                                }
                                else -> releases.forEach { release ->
                                    Ocs2KernelReleaseRow(
                                        release = release,
                                        selected = selectedTag == release.tag,
                                        active = isActiveRelease(state, release),
                                        enabled = !downloadInProgress && !restoring,
                                        onSelect = {
                                            selectedTag = release.tag
                                            Ocs2KernelManager.clearFinishedStatus()
                                        },
                                    )
                                }
                            }
                            if (loaded || downloadStatus is Ocs2DownloadStatus.Downloading) {
                                Ocs2KernelActionArea(
                                    downloadStatus = downloadStatus,
                                    releases = releases,
                                    selectedRelease = selectedRelease,
                                    selectedActive = selectedActive,
                                    onConfirm = {
                                        selectedRelease?.let {
                                            Ocs2KernelManager.startDownload(context, it)
                                        }
                                    },
                                    onCancel = { Ocs2KernelManager.cancelDownload() },
                                    onRestore = { restoreBundled() },
                                    actionsEnabled = state != null && !restoring,
                                )
                            }
                        }
                    }
                }
            }
            if (!inBook) item { BottomInsetSpacer() }
        }
    }

    MiuixSettingsTheme {
        if (inBook) {
            kernelList(Modifier.fillMaxSize().skipEntranceOnDrag())
        } else {
            MiuixScaffold(
                modifier = Modifier.fillMaxSize().skipEntranceOnDrag(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0.dp),
                topBar = {
                    AppSecondaryTopBar(
                        title = stringResource(R.string.ocs2_kernel_entry),
                        background = Color.Transparent,
                        contentColor = TopBarContentColor,
                    )
                },
            ) { innerPadding ->
                kernelList(
                    Modifier.fillMaxSize()
                        .padding(horizontal = 12.dp)
                        .padding(top = innerPadding.calculateTopPadding()),
                )
            }
        }
    }
}

@Composable
private fun Ocs2KernelReleaseRow(
    release: Ocs2KernelRelease,
    selected: Boolean,
    active: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    val inBook = LocalShelfBookLeaf.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = if (inBook) null else LocalIndication.current,
                onClick = onSelect,
            )
            .padding(horizontal = appRowHorizontalPadding(), vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    release.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (active) {
                    Text(
                        stringResource(R.string.ocs2_kernel_active),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Text(
                stringResource(R.string.ocs2_kernel_sha_label, release.engineSha256),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                stringResource(R.string.ocs2_kernel_cxx_sha_label, release.cxxSha256),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun Ocs2KernelActionArea(
    downloadStatus: Ocs2DownloadStatus,
    releases: List<Ocs2KernelRelease>,
    selectedRelease: Ocs2KernelRelease?,
    selectedActive: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onRestore: () -> Unit,
    actionsEnabled: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = appRowHorizontalPadding(), vertical = 8.dp)) {
        if (downloadStatus is Ocs2DownloadStatus.Downloading) {
            val percent = if (downloadStatus.totalBytes > 0) {
                ((downloadStatus.downloadedBytes * 100) / downloadStatus.totalBytes)
                    .toInt().coerceIn(0, 100)
            } else {
                null
            }
            Text(
                if (percent != null) {
                    stringResource(
                        R.string.ocs2_kernel_downloading_target_percent,
                        downloadStatus.release.name,
                        percent,
                    )
                } else {
                    stringResource(
                        R.string.ocs2_kernel_downloading_target,
                        downloadStatus.release.name,
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            MotionLinearProgressIndicator(
                progress = percent?.let { it / 100f },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            NoRippleButton(
                text = stringResource(R.string.ocs2_kernel_cancel_download),
                tonal = true,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                onClick = onCancel,
            )
        } else {
            if (downloadStatus is Ocs2DownloadStatus.Failed) {
                Text(
                    stringResource(downloadStatus.error.messageRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            } else if (downloadStatus is Ocs2DownloadStatus.Completed) {
                val completedName = releases
                    .firstOrNull { it.tag == downloadStatus.release }
                    ?.name
                    ?: downloadStatus.release
                Text(
                    stringResource(
                        R.string.ocs2_kernel_switch_success,
                        completedName,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            NoRippleButton(
                text = stringResource(R.string.common_confirm),
                enabled = actionsEnabled && selectedRelease != null && !selectedActive,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                onClick = onConfirm,
            )
            NoRippleButton(
                text = stringResource(R.string.ocs2_kernel_restore_builtin),
                enabled = actionsEnabled,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                onClick = onRestore,
            )
        }
    }
}

private fun isActiveRelease(state: Ocs2KernelState?, release: Ocs2KernelRelease): Boolean {
    if (state == null) return false
    val activeRelease = state.release ?: return false
    return activeRelease == release.tag &&
        state.engineSha256.equals(release.engineSha256, ignoreCase = true) &&
        state.cxxSha256.equals(release.cxxSha256, ignoreCase = true)
}

private fun Ocs2KernelError.messageRes(): Int = when (this) {
    Ocs2KernelError.NETWORK -> R.string.ocs2_kernel_error_network
    Ocs2KernelError.NO_RELEASES -> R.string.ocs2_kernel_no_releases
    Ocs2KernelError.DOWNLOAD_FAILED -> R.string.ocs2_kernel_error_download
    Ocs2KernelError.CHECKSUM_MISMATCH -> R.string.ocs2_kernel_error_checksum
    Ocs2KernelError.IN_USE -> R.string.kernel_error_in_use
    Ocs2KernelError.STORAGE -> R.string.ocs2_kernel_error_storage
}
