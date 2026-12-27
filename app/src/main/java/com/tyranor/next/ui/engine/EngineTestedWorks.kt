package com.tyranor.next.ui.engine

import androidx.annotation.StringRes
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
import com.tyranor.next.core.engine.external.EngineListing
import com.tyranor.next.core.engine.external.EngineListings
import com.tyranor.next.core.engine.external.TestedWork
import com.tyranor.next.core.engine.external.TestedWorkCatalog
import com.tyranor.next.ui.common.ExternalLinkDialogEntry
import com.tyranor.next.ui.common.ExternalLinkEntry
import com.tyranor.next.ui.common.InAppLinkEntry
import com.tyranor.next.ui.common.LinkListItem
import com.tyranor.next.ui.common.LinkListPage
import com.tyranor.next.ui.common.motion.startActivityWithPageTransition

/**
 * 长按弹窗里是否提供「已测试游戏」：有登记的都提供；没有登记时，只有带 VNDB 名单的外置引擎仍提供（点开是空状态）。
 * 名单标明「都支持」的不提供。
 */
internal fun offersTestedWorks(isExternal: Boolean, gameListUrl: String?, listing: EngineListing?): Boolean = when {
    listing?.fullySupported == true -> false
    listing != null && listing.works.isNotEmpty() -> true
    else -> isExternal && gameListUrl != null
}

/** 「VNDB 作品列表」的摘要：名单里的作品与本 App 的关系；内置引擎没有特别说明时为 null。 */
@StringRes
internal fun gameListSummaryRes(integrated: Boolean, testedOffered: Boolean, listing: EngineListing?): Int? = when {
    !integrated -> R.string.engine_game_list_not_integrated
    listing?.fullySupported == true -> R.string.engine_game_list_supported
    testedOffered -> R.string.engine_game_list_unverified
    else -> null
}

/**
 * 名单中需要在引擎页另列的引擎：App 还没接入的。[shownNames] 是引擎页已有条目的名称，
 * 同名的不再列，避免接入时编号与名单不一致而出现两条。
 */
internal fun unintegratedEngines(listings: EngineListings?, shownNames: Collection<String>): List<EngineListing> =
    listings.orEmpty().values
        .filter { listing -> !listing.integrated && shownNames.none { it.equals(listing.name, ignoreCase = true) } }
        .sortedBy { it.name }

/** 尚未接入的引擎所属分类；没写或不认识时归视觉小说。 */
internal fun engineTabOf(listing: EngineListing): EngineTab =
    EngineTab.entries.firstOrNull { it.name == listing.category } ?: EngineTab.GAL

/** 引擎条目长按弹窗的内容：「已测试游戏」在前，「VNDB 作品列表」在后；都没有时为空，条目不响应长按。 */
@Composable
internal fun engineLinkEntries(
    engineId: String,
    isExternal: Boolean,
    integrated: Boolean,
    gameListUrl: String?,
    listings: EngineListings?,
): List<ExternalLinkDialogEntry> {
    val context = LocalContext.current
    val listing = listings?.get(engineId)
    val testedOffered = offersTestedWorks(isExternal, gameListUrl, listing)
    val testedEntry = if (testedOffered) {
        InAppLinkEntry(
            title = stringResource(R.string.engine_tested_works),
            iconRes = R.drawable.ic_sheet_play_status,
            summary = when {
                // 本机名单还没读出来，不提前说「没有」
                listings == null -> null
                listing == null || listing.works.isEmpty() -> stringResource(R.string.engine_tested_works_none)
                else -> stringResource(R.string.engine_tested_works_count, listing.works.size)
            },
            onOpen = {
                startActivityWithPageTransition(context, EngineTestedWorksActivity.createIntent(context, engineId))
            },
        )
    } else {
        null
    }
    val gameListEntry = gameListUrl?.let { url ->
        ExternalLinkEntry(
            title = stringResource(R.string.engine_game_list),
            iconRes = R.drawable.ic_engine_game_list,
            url = url,
            summary = gameListSummaryRes(integrated, testedOffered, listing)?.let { stringResource(it) },
        )
    }
    return listOfNotNull(testedEntry, gameListEntry)
}

/** 长按动作的无障碍说明。 */
@Composable
internal fun engineLongPressLabel(entries: List<ExternalLinkDialogEntry>): String? =
    if (entries.size > 1) stringResource(R.string.engine_long_press_label) else entries.firstOrNull()?.title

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
internal fun EngineTestedWorksScreen(engineId: String) {
    val language = LocalConfiguration.current.locales[0]?.language.orEmpty()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val listings by TestedWorkCatalog.listings.collectAsState()
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { TestedWorkCatalog.refresh(context) }
    }
    LinkListPage(
        title = stringResource(R.string.engine_tested_works),
        items = listings?.get(engineId)?.works.orEmpty().map { work ->
            LinkListItem(
                title = testedWorkTitle(work, language),
                summary = testedWorkSummary(work),
                url = work.vndbUrl,
            )
        },
        // 本机名单还没读出来时留白，不提前说「没有」
        emptyText = if (listings == null) "" else stringResource(R.string.engine_tested_works_empty),
        itemIcon = R.drawable.ic_game,
    )
}
