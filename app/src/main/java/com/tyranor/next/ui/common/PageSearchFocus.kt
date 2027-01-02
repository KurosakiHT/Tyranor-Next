package com.tyranor.next.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager

/**
 * 页面常驻搜索框的失焦规则：收起键盘，或按下搜索框以外的页面区域，都结束输入。
 *
 * 焦点留在搜索框里时，抽屉 / 弹窗关闭后窗口重新获得焦点，系统会再次弹出键盘，
 * 与退场动画叠在一起造成画面抽动，因此不能只收键盘而保留焦点。
 */
internal class PageSearchFocus(private val focusManager: FocusManager) {
    var focused by mutableStateOf(false)
    var pageCoordinates: LayoutCoordinates? = null
    var fieldCoordinates: LayoutCoordinates? = null

    fun release() {
        if (focused) focusManager.clearFocus(force = true)
    }

    fun isInsideField(pagePoint: Offset): Boolean {
        val page = pageCoordinates?.takeIf { it.isAttached } ?: return false
        val field = fieldCoordinates?.takeIf { it.isAttached } ?: return false
        return page.localBoundingBoxOf(field).contains(pagePoint)
    }
}

@Composable
internal fun rememberPageSearchFocus(): PageSearchFocus {
    val focusManager = LocalFocusManager.current
    val state = remember(focusManager) { PageSearchFocus(focusManager) }
    ReleaseSearchFocusOnImeDismiss(state)
    return state
}

/** 独立成一个可重启的组合：焦点在这里读取，聚焦 / 失焦时不会带着整个页面重组。 */
@Composable
private fun ReleaseSearchFocusOnImeDismiss(state: PageSearchFocus) {
    rememberInputImeDismissed { state.focused }
}

/** 挂在包含搜索框的页面根上；只观察按下，不消费，卡片点击与列表滚动照常进行。 */
internal fun Modifier.releaseSearchFocusOnOutsidePress(state: PageSearchFocus): Modifier =
    onGloballyPositioned { state.pageCoordinates = it }
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!state.isInsideField(down.position)) state.release()
            }
        }

/** 挂在搜索框的外层容器上；该容器必须位于 [releaseSearchFocusOnOutsidePress] 所在页面根的子树内。 */
internal fun Modifier.pageSearchField(state: PageSearchFocus): Modifier =
    onGloballyPositioned { state.fieldCoordinates = it }
        .onFocusChanged { state.focused = it.hasFocus }
