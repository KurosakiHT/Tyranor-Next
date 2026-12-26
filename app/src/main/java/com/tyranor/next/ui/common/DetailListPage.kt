package com.tyranor.next.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.PageSecondaryTextColor
import com.tyranor.next.theme.TextColor
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold

/** 详情列表的一条：列表里显示 [title] 与 [summary]，点开的弹窗按段显示 [details]。[key] 在同一列表内唯一且稳定。 */
internal data class DetailListItem(
    val key: String,
    val title: String,
    val summary: String,
    val details: List<String>,
)

/**
 * 「列表 + 点条目弹窗看详情」二级页的公共实现：调用方只提供数据，顶栏、列表、空状态与详情弹窗都在这里。
 * 须放在 [AppScreenActivity] 的正文内；[items] 为空时居中显示 [emptyText]，[footer] 显示在列表末尾。
 */
@Composable
internal fun DetailListPage(
    title: String,
    items: List<DetailListItem>,
    emptyText: String,
    @DrawableRes itemIcon: Int,
    footer: String? = null,
) {
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    // 每次呼出换一个编号：上一个弹窗迟到的关闭回调只清除它自己那一次（与引擎页弹窗一致）
    var selectedSeq by rememberSaveable { mutableIntStateOf(0) }
    MiuixSettingsTheme {
        MiuixScaffold(
            modifier = Modifier.fillMaxSize().skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = title,
                    background = Color.Transparent,
                    contentColor = TopBarContentColor,
                )
            },
        ) { innerPadding ->
            LazyColumn(
                // 顶栏透明：列表整体垫在顶栏下方，避免滚动时内容穿过顶栏
                modifier = Modifier.fillMaxSize()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp)
                    .padding(top = innerPadding.calculateTopPadding()),
                contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (items.isEmpty()) {
                    item(key = "empty") {
                        Box(
                            modifier = Modifier
                                .staggeredEntrance(0)
                                .fillParentMaxHeight()
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            SecondaryBody(emptyText, TextAlign.Center)
                        }
                    }
                } else {
                    itemsIndexed(items, key = { _, item -> "item:${item.key}" }) { index, item ->
                        AppNavItem(
                            title = item.title,
                            modifier = Modifier.staggeredEntrance(index),
                            summary = item.summary,
                            leadingIcon = itemIcon,
                            titleMaxLines = 2,
                        ) {
                            selectedKey = item.key
                            selectedSeq++
                        }
                    }
                    if (footer != null) {
                        item(key = "footer") {
                            Box(Modifier.staggeredEntrance(items.size).padding(horizontal = 4.dp)) {
                                SecondaryBody(footer)
                            }
                        }
                    }
                }
            }
        }
    }
    items.firstOrNull { it.key == selectedKey }?.let { item ->
        val seq = selectedSeq
        key(seq) {
            DetailDialog(item) { if (selectedSeq == seq) selectedKey = null }
        }
    }
}

@Composable
private fun DetailDialog(item: DetailListItem, onDismissRequest: () -> Unit) {
    AppAlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                item.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item.details.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = TextColor)
                }
            }
        },
        textScrollEnabled = true,
    )
}

@Composable
private fun SecondaryBody(text: String, textAlign: TextAlign = TextAlign.Start) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = PageSecondaryTextColor, textAlign = textAlign)
}
