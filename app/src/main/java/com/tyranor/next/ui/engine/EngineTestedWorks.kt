package com.tyranor.next.ui.engine

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.TestedWork
import com.tyranor.next.core.engine.external.TestedWorkCatalog
import com.tyranor.next.ui.common.LinkListItem
import com.tyranor.next.ui.common.LinkListPage

/**
 * 长按弹窗里是否提供「已测试游戏」：有登记的都提供，名单注明要更新版本才支持的（空列表）不提供；
 * 没有登记时，只有带 VNDB 名单的外置引擎仍提供（点开是空状态）。「VNDB 作品列表」不受影响。
 */
internal fun offersTestedWorks(isExternal: Boolean, gameListUrl: String?, works: List<TestedWork>?): Boolean =
    works?.isNotEmpty() ?: (isExternal && gameListUrl != null)

/** 作品显示名：中文界面用中文名（没有则原名），日文界面用原名，其余用罗马字 / 英文名。 */
internal fun testedWorkTitle(work: TestedWork, language: String): String = when (language) {
    "zh" -> work.chineseTitle ?: work.title
    "ja" -> work.title
    else -> work.latinTitle
}

/** 「年份 · 会社」；会社不确定时只写年份。 */
@Composable
private fun testedWorkSummary(work: TestedWork): String {
    val year = stringResource(R.string.engine_tested_year, work.releaseYear)
    return if (work.developer == null) year else "$year · ${work.developer}"
}

/** 「已测试游戏」页：点条目打开它的 VNDB 页面；没有登记时显示空状态。停留或返回本页时名单有更新会直接换上。 */
@Composable
internal fun EngineTestedWorksScreen(engine: EngineType) {
    val language = LocalConfiguration.current.locales[0]?.language.orEmpty()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val catalog by TestedWorkCatalog.works.collectAsState()
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { TestedWorkCatalog.refresh(context) }
    }
    LinkListPage(
        title = stringResource(R.string.engine_tested_works),
        items = catalog?.get(engine).orEmpty().map { work ->
            LinkListItem(
                title = testedWorkTitle(work, language),
                summary = testedWorkSummary(work),
                url = work.vndbUrl,
            )
        },
        // 本机名单还没读出来时留白，不提前说「没有」
        emptyText = if (catalog == null) "" else stringResource(R.string.engine_tested_works_empty),
        itemIcon = R.drawable.ic_game,
    )
}
