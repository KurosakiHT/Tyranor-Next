package com.tyranor.next.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.PageSecondaryTextColor
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.ui.common.motion.listItemMotion
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold

/** 链接列表的一条：标题、一行摘要与点击后打开的 https 地址。[url] 在同一列表内须唯一。 */
internal data class LinkListItem(val title: String, val summary: String, val url: String)

/**
 * 「列表 + 点条目用外置浏览器打开」二级页的公共实现：调用方只提供数据，顶栏、列表、空状态与打开失败的提示都在这里。
 * 须放在 [AppScreenActivity] 的正文内；[items] 为空时居中显示 [emptyText]。
 */
@Composable
internal fun LinkListPage(
    title: String,
    items: List<LinkListItem>,
    emptyText: String,
    @DrawableRes itemIcon: Int,
) {
    val context = LocalContext.current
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
                                .then(listItemMotion())
                                .fillParentMaxHeight()
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                emptyText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = PageSecondaryTextColor,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    itemsIndexed(items, key = { _, item -> "item:${item.url}" }) { index, item ->
                        AppNavItem(
                            title = item.title,
                            modifier = Modifier.staggeredEntrance(index).then(listItemMotion()),
                            summary = item.summary,
                            leadingIcon = itemIcon,
                            titleMaxLines = 2,
                        ) {
                            openLinkOrNotify(context, item.url)
                        }
                    }
                }
            }
        }
    }
}
