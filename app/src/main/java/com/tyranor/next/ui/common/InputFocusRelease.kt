package com.tyranor.next.ui.common

import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.SearchEvent
import android.view.ViewConfiguration
import android.view.Window
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.tyranor.next.ui.common.motion.PageTransitions
import kotlin.math.hypot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** 键盘收起后等待这么久再取消聚焦：切到系统安全键盘时会先收后弹，不能把刚聚焦的密码框打断。 */
private const val IME_SWITCH_GRACE_MILLIS = 500L

/**
 * 输入框聚焦后的退出时机，由 [AppSearchField] 使用：键盘弹出过又收起时取消聚焦；
 * [releaseOnOutsideTap] 时，轻点输入框以外的位置也取消。
 *
 * 返回键盘是否已开始收起：外观据此立即熄灭、与键盘同步，真正交出焦点则留出切换键盘的余量。
 *
 * 只观察触摸、不消费，原本的点击照常生效；滑动不算轻点。选择柄与文本菜单是独立窗口，不经过这里。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberInputImeDismissed(
    focused: () -> Boolean,
    releaseOnOutsideTap: Boolean,
    boundsInWindow: () -> Rect,
): Boolean {
    if (!focused()) return false
    val focusManager = LocalFocusManager.current
    val view = LocalView.current
    val density = LocalDensity.current
    val imeTarget = WindowInsets.imeAnimationTarget
    val animatedVisible = rememberUpdatedState(WindowInsets.isImeVisible)
    val windowInfo = LocalWindowInfo.current
    val currentFocused = rememberUpdatedState(focused)
    var dismissed by remember { mutableStateOf(false) }
    LaunchedEffect(view, windowInfo, imeTarget, density) {
        var shown = false
        snapshotFlow {
            // 两个快照值只用来触发重读：目标占位在收起动画开始时就变化，动画可见性补上不占位的悬浮键盘
            imeTarget.getBottom(density)
            val fallback = animatedVisible.value
            val visible = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) ?: fallback
            visible to windowInfo.isWindowFocused
        }.collectLatest { (visible, windowFocused) ->
            if (visible) shown = true
            dismissed = shown && !visible
            // 切后台时系统会临时收键盘，回到前台后仍未弹出才算收起
            if (dismissed && windowFocused) {
                delay(IME_SWITCH_GRACE_MILLIS)
                // 等待期间焦点可能已移到另一个输入框
                if (currentFocused.value()) focusManager.clearFocus()
            }
        }
    }

    val currentBounds = rememberUpdatedState(boundsInWindow)
    if (releaseOnOutsideTap) {
        DisposableEffect(view, focusManager) {
            val window = PageTransitions.findActivity(view.context)?.window
            val original = window?.callback
            if (window == null || original == null) return@DisposableEffect onDispose { }
            val observer = OutsideTapCallback(
                original,
                ViewConfiguration.get(view.context).scaledTouchSlop.toFloat(),
                isOutside = { !currentBounds.value().contains(it) },
                // 轻点另一个输入框时焦点已经交出去，不能再清掉新的
                onTap = { if (currentFocused.value()) focusManager.clearFocus() },
            )
            window.callback = observer
            onDispose {
                observer.active = false
                // 期间若有别处再包了一层，保留对方；本层只透传
                if (window.callback === observer) window.callback = original
            }
        }
    }
    return dismissed
}

private class OutsideTapCallback(
    private val original: Window.Callback,
    private val touchSlop: Float,
    private val isOutside: (Offset) -> Boolean,
    private val onTap: () -> Unit,
) : Window.Callback by original {
    var active = true
    private var down: Offset? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val position = Offset(event.x, event.y)
        var tapped = false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> down = position.takeIf { active && isOutside(it) }
            MotionEvent.ACTION_MOVE -> down?.let { if (hypot(position.x - it.x, position.y - it.y) > touchSlop) down = null }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> down = null
            MotionEvent.ACTION_UP -> {
                tapped = down != null
                down = null
            }
        }
        val handled = original.dispatchTouchEvent(event)
        if (tapped && active) onTap()
        return handled
    }

    // Java 默认方法不会被 Kotlin 的接口委托转发，需逐个写出
    override fun onSearchRequested(searchEvent: SearchEvent?): Boolean = original.onSearchRequested(searchEvent)

    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        original.onProvideKeyboardShortcuts(data, menu, deviceId)

    override fun onPointerCaptureChanged(hasCapture: Boolean) = original.onPointerCaptureChanged(hasCapture)
}
