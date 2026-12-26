package com.tyranor.next.ui.engine

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.TestedWork
import com.tyranor.next.core.engine.external.TestedWorkCatalog
import com.tyranor.next.core.engine.external.TestedWorkRecord
import com.tyranor.next.ui.common.LinkListItem
import com.tyranor.next.ui.common.LinkListPage

/**
 * 长按弹窗里是否提供「已测试游戏」：只给外置引擎。没有实测记录时，有 VNDB 名单的仍提供（点开是空状态），
 * 两样都没有的不提供，条目也就不响应长按。
 */
internal fun offersTestedWorks(isExternal: Boolean, gameListUrl: String?, record: TestedWorkRecord?): Boolean =
    isExternal && (gameListUrl != null || record != null)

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

/** 「已测试游戏」页：只列有出处的实测作品，点条目打开它的 VNDB 页面；没有登记时显示空状态。 */
@Composable
internal fun EngineTestedWorksScreen(engine: EngineType) {
    val language = LocalConfiguration.current.locales[0]?.language.orEmpty()
    LinkListPage(
        title = stringResource(R.string.engine_tested_works),
        items = TestedWorkCatalog.recordOf(engine)?.works.orEmpty().map { work ->
            LinkListItem(
                title = testedWorkTitle(work, language),
                summary = testedWorkSummary(work),
                url = work.vndbUrl,
            )
        },
        emptyText = stringResource(R.string.engine_tested_works_empty),
        itemIcon = R.drawable.ic_game,
    )
}
