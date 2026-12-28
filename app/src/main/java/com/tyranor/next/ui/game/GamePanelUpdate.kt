package com.tyranor.next.ui.game

import androidx.compose.ui.graphics.Color
import com.tyranor.next.R

/** 游戏操作面板上的更新提示条目。模块更新与 krkrwgpu3 内核更新共用同一图标与条目结构。 */
internal fun gamePanelUpdateAction(
    key: String,
    title: String,
    summary: String?,
    iconTint: Color,
    kind: GameActionKind = GameActionKind.Inline,
    onClick: () -> Unit,
): GameActionItem = GameActionItem(
    key = key,
    title = title,
    summary = summary,
    icon = R.drawable.ic_update_download,
    kind = kind,
    iconTint = iconTint,
    onClick = onClick,
)
