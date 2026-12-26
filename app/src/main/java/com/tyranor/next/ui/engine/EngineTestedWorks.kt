package com.tyranor.next.ui.engine

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.TestedDevice
import com.tyranor.next.core.engine.external.TestedEdition
import com.tyranor.next.core.engine.external.TestedIssue
import com.tyranor.next.core.engine.external.TestedProgress
import com.tyranor.next.core.engine.external.TestedWork
import com.tyranor.next.core.engine.external.TestedWorkCatalog
import com.tyranor.next.core.engine.external.TestedWorkRecord
import com.tyranor.next.ui.common.DetailListItem
import com.tyranor.next.ui.common.DetailListPage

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

/** 「已测试游戏」页：只列有出处的实测记录，与 VNDB 作品列表分开；没有登记时显示空状态。 */
@Composable
internal fun EngineTestedWorksScreen(engine: EngineType) {
    val language = LocalConfiguration.current.locales[0]?.language.orEmpty()
    val record = TestedWorkCatalog.recordOf(engine)
    DetailListPage(
        title = stringResource(R.string.engine_tested_works),
        items = record?.works.orEmpty().map { testedWorkItem(it, language) },
        emptyText = stringResource(R.string.engine_tested_works_empty),
        itemIcon = R.drawable.ic_game,
        footer = record?.let {
            stringResource(R.string.engine_tested_works_notice) + "\n" +
                stringResource(R.string.engine_tested_works_source, sourceLabel(it.sourceUrl))
        },
    )
}

/** 列表里先给年份与结论，其余写进点开的详情。 */
@Composable
private fun testedWorkItem(work: TestedWork, language: String): DetailListItem {
    val title = testedWorkTitle(work, language)
    val progress = stringResource(work.progress.labelRes)
    val details = mutableListOf<String>()
    if (work.title != title) details += stringResource(R.string.engine_tested_original_title, work.title)
    details += stringResource(R.string.engine_tested_release, work.releaseYear)
    details += stringResource(R.string.engine_tested_edition, stringResource(work.edition.labelRes))
    details += stringResource(R.string.engine_tested_result, progress)
    details += stringResource(R.string.engine_tested_device, stringResource(work.device.labelRes))
    if (work.issues.isNotEmpty()) {
        val lines = work.issues.map { stringResource(R.string.engine_tested_issue_item, stringResource(it.labelRes)) }
        details += (listOf(stringResource(R.string.engine_tested_issues)) + lines).joinToString("\n")
    }
    return DetailListItem(
        key = work.vndbId,
        title = title,
        summary = stringResource(R.string.engine_tested_item_summary, work.releaseYear, progress),
        details = details,
    )
}

/** 来源链接的短写：仓库名 + 文件名，如 `Tyranor-Next-AGE / README.md`。 */
internal fun sourceLabel(sourceUrl: String): String =
    sourceUrl.substringBefore("/blob/").substringAfterLast('/') + " / " + sourceUrl.substringAfterLast('/')

@get:StringRes
private val TestedProgress.labelRes: Int
    get() = when (this) {
        TestedProgress.EndingReached -> R.string.engine_tested_progress_ending
        TestedProgress.InGame -> R.string.engine_tested_progress_in_game
    }

@get:StringRes
private val TestedDevice.labelRes: Int
    get() = when (this) {
        TestedDevice.Emulator -> R.string.engine_tested_device_emulator
        TestedDevice.Phone -> R.string.engine_tested_device_phone
        TestedDevice.PhoneAndEmulator -> R.string.engine_tested_device_both
    }

@get:StringRes
private val TestedEdition.labelRes: Int
    get() = when (this) {
        TestedEdition.Japanese -> R.string.engine_tested_edition_japanese
        TestedEdition.Chinese -> R.string.engine_tested_edition_chinese
        TestedEdition.JapaneseAndChinese -> R.string.engine_tested_edition_japanese_chinese
        TestedEdition.JapaneseTrial -> R.string.engine_tested_edition_trial
        TestedEdition.SteamChinese -> R.string.engine_tested_edition_steam_chinese
        TestedEdition.SteamEnglishAndChinese -> R.string.engine_tested_edition_steam_english_chinese
        TestedEdition.SteamJapaneseAndChinese -> R.string.engine_tested_edition_steam_japanese_chinese
        TestedEdition.Unrecorded -> R.string.engine_tested_edition_unrecorded
    }

@get:StringRes
private val TestedIssue.labelRes: Int
    get() = when (this) {
        TestedIssue.NotLaunchedFromApp -> R.string.engine_tested_issue_not_launched_from_app
        TestedIssue.EngineCoreOnly -> R.string.engine_tested_issue_engine_core_only
        TestedIssue.OldModuleBuild -> R.string.engine_tested_issue_old_module_build
        TestedIssue.PhoneOpeningOnly -> R.string.engine_tested_issue_phone_opening_only
        TestedIssue.SaveLoadUntested -> R.string.engine_tested_issue_save_load_untested
        TestedIssue.BattleUntested -> R.string.engine_tested_issue_battle_untested
        TestedIssue.AudioNotListened -> R.string.engine_tested_issue_audio_not_listened
        TestedIssue.MoviesSkipped -> R.string.engine_tested_issue_movies_skipped
        TestedIssue.OpeningMovieFails -> R.string.engine_tested_issue_opening_movie_fails
        TestedIssue.MovieRestartsAfterLoad -> R.string.engine_tested_issue_movie_restarts_after_load
        TestedIssue.MenusIncomplete -> R.string.engine_tested_issue_menus_incomplete
        TestedIssue.MenuSoundMissing -> R.string.engine_tested_issue_menu_sound_missing
        TestedIssue.SubmenuTouchBack -> R.string.engine_tested_issue_submenu_touch_back
        TestedIssue.DllPatchIgnored -> R.string.engine_tested_issue_dll_patch_ignored
        TestedIssue.PcSaveUnsupported -> R.string.engine_tested_issue_pc_save_unsupported
        TestedIssue.GalleryFallback -> R.string.engine_tested_issue_gallery_fallback
        TestedIssue.VolumeLabelsWrong -> R.string.engine_tested_issue_volume_labels_wrong
        TestedIssue.FreezeFixNotRetested -> R.string.engine_tested_issue_freeze_fix_not_retested
    }
