package com.tyranor.next.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.theme.DialogItemSurface
import com.tyranor.next.ui.common.motion.dialogEntryEntrance
import com.tyranor.next.ui.common.notice.AppNotice

/** 弹窗里的一条跳转条目；[summary] 为 null 时只显示标题。 */
internal sealed interface ExternalLinkDialogEntry {
    val title: String

    @get:DrawableRes
    val iconRes: Int
    val summary: String?
}

/** 外链条目：标题 + 左侧图标 + 外置浏览器打开的地址。 */
internal data class ExternalLinkEntry(
    override val title: String,
    @DrawableRes override val iconRes: Int,
    val url: String,
    override val summary: String? = null,
) : ExternalLinkDialogEntry

/** 应用内条目：弹窗退场后执行 [onOpen]（如进入二级页），执行后本弹窗关闭。 */
internal data class InAppLinkEntry(
    override val title: String,
    @DrawableRes override val iconRes: Int,
    override val summary: String? = null,
    val onOpen: () -> Unit,
) : ExternalLinkDialogEntry

/** 弹窗底部的外链按钮：文字 + 外置浏览器（或能处理该链接的应用）打开的地址。 */
internal data class ExternalLinkButton(val text: String, val url: String)

/** 一次呼出：弹窗标题、条目（按展示顺序）与条目下方的可选按钮。 */
internal data class ExternalLinkRequest(
    val title: String,
    val entries: List<ExternalLinkDialogEntry>,
    val button: ExternalLinkButton? = null,
)

/**
 * 「长按条目 → 弹出弹窗 → 点条目打开外链或执行应用内动作」的公共状态，底部可带一个外链按钮。
 *
 * 每次呼出换一个新编号：弹窗退场期间窗口已放行触摸，此时若又呼出了新弹窗，上一个弹窗迟到的关闭回调
 * 只清除它自己那一次（[dismiss]），不会把新弹窗吞掉；[ExternalLinkDialogHost] 同时按编号换一个全新的弹窗实例。
 */
@Stable
internal class ExternalLinkDialogState internal constructor() {
    /** 当前呼出的弹窗；null 表示未呼出。 */
    var request by mutableStateOf<ExternalLinkRequest?>(null)
        private set
    var seq by mutableIntStateOf(0)
        private set

    /** 呼出弹窗：写入本次的标题、条目与可选按钮，并换一个新编号。可直接作为条目的长按回调。 */
    fun show(title: String, vararg entries: ExternalLinkDialogEntry, button: ExternalLinkButton? = null) {
        request = ExternalLinkRequest(title, entries.toList(), button)
        seq++
    }

    /** 关闭回调：只清除 [seqAtShow] 那一次呼出，期间已有新呼出则不动。 */
    fun dismiss(seqAtShow: Int) {
        if (seq == seqAtShow) request = null
    }

    /**
     * 条目动作结束后的收尾：弹窗此时已播完退场，状态不变的话会被原样恢复显示。
     * 打开成功关闭弹窗；打开失败换一个新编号，让同一内容以全新实例重新入场，用户可以直接重试。
     * 期间已有新呼出则不动（与 [dismiss] 同一条规则）。
     */
    fun onOpenFinished(seqAtShow: Int, opened: Boolean) {
        if (seq != seqAtShow) return
        if (opened) request = null else seq++
    }
}

/**
 * 页面挂一份 [ExternalLinkDialogState]。只留在内存里、不随实例状态保存：条目带 drawable 资源 ID，
 * 资源 ID 跨版本不稳定，长按呼出的临时弹窗在页面重建后直接关闭即可。
 */
@Composable
internal fun rememberExternalLinkDialogState(): ExternalLinkDialogState = remember { ExternalLinkDialogState() }

/**
 * 长按外链弹窗的公共入口：条目长按时调用 [ExternalLinkDialogState.show]，页面挂载一次本组件即可。
 *
 * 弹窗按统一弹窗与功能跳转条目规范绘制（`AppAlertDialog` + `AppNavItem`），传了 [ExternalLinkButton] 才有底部按钮；
 * 点条目先播完退场，再用外置浏览器打开地址（或执行应用内动作）并关闭弹窗；没有应用能打开时提示失败，弹窗重新入场可直接重试。
 */
@Composable
internal fun ExternalLinkDialogHost(state: ExternalLinkDialogState) {
    val request = state.request ?: return
    val seq = state.seq
    // 新呼出用 key(编号) 换成全新的弹窗实例，过期的关闭回调不作用于它
    key(seq) {
        val context = LocalContext.current
        // 弹窗退场后才执行；退场期间若又呼出了新弹窗，这一次的动作作废（与引擎页版本弹窗的 openAfterExit 一致）
        fun finishWith(open: () -> Boolean) {
            if (state.seq == seq) state.onOpenFinished(seq, open())
        }
        AppAlertDialog(
            onDismissRequest = { state.dismiss(seq) },
            actions = listOfNotNull(
                request.button?.let { button ->
                    DialogActionButton(button.text, DialogActionRole.Secondary, closeBeforeClick = true) {
                        finishWith { openLinkOrNotify(context, button.url) }
                    }
                },
            ),
            title = {
                Text(
                    request.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            text = {
                // 点条目 = 先让弹窗播完退场再执行动作；直接置空状态会把弹窗瞬间移出组合，退场动画一帧都来不及播
                val bodyExit = LocalDialogBodyExit.current
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    request.entries.forEachIndexed { index, entry ->
                        AppNavItem(
                            title = entry.title,
                            // 弹窗正文内的条目在正文升起后逐条落位
                            modifier = Modifier.dialogEntryEntrance(index),
                            summary = entry.summary,
                            leadingIcon = entry.iconRes,
                            containerColor = DialogItemSurface,
                            indication = null,
                        ) {
                            val action = { finishWith { openEntry(context, entry) } }
                            if (bodyExit != null) bodyExit.closeThen(action) else action()
                        }
                    }
                }
            },
        )
    }
}

/** 执行条目动作；返回 false 表示没打开成功（已提示），弹窗应重新入场供重试。 */
private fun openEntry(context: Context, entry: ExternalLinkDialogEntry): Boolean = when (entry) {
    is InAppLinkEntry -> {
        entry.onOpen()
        true
    }
    is ExternalLinkEntry -> openLinkOrNotify(context, entry.url)
}

/** 打开 [url]，没有应用能处理时提示失败；返回是否打开成功。 */
internal fun openLinkOrNotify(context: Context, url: String): Boolean =
    openInExternalBrowser(context, url).also { opened ->
        if (!opened) {
            // 借用首页网页域的「未找到可打开该链接的应用」：语义相同，不另设同义键
            AppNotice.makeText(
                context,
                R.string.home_web_open_browser_failed,
                Toast.LENGTH_SHORT,
                AppNotice.Kind.Failure,
            ).show()
        }
    }

/** 用外置浏览器打开 https 地址 [url]；非 https 地址、没有任何应用能处理或系统拒绝时返回 false。 */
private fun openInExternalBrowser(context: Context, url: String): Boolean {
    if (!url.startsWith("https://")) return false
    return try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE),
        )
        true
    } catch (_: RuntimeException) {
        false
    }
}
