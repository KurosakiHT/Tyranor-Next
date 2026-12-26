package com.tyranor.next.ui.engine

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.engine.external.TestedDevice
import com.tyranor.next.core.engine.external.TestedEdition
import com.tyranor.next.core.engine.external.TestedIssue
import com.tyranor.next.core.engine.external.TestedProgress
import com.tyranor.next.core.engine.external.TestedWork
import com.tyranor.next.core.engine.external.TestedWorkRecord
import com.tyranor.next.theme.AppItemShape
import com.tyranor.next.theme.DialogItemSurface
import com.tyranor.next.theme.TextColor
import com.tyranor.next.theme.glassBorder
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.motion.dialogEntryEntrance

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

/** 「已测试游戏」列表弹窗；[record] 为 null 时显示空状态。与 VNDB 名单分开，只列有出处的实测记录。 */
@Composable
internal fun EngineTestedWorksDialog(engineName: String, record: TestedWorkRecord?, onDismissRequest: () -> Unit) {
    val language = LocalConfiguration.current.locales[0]?.language.orEmpty()
    AppAlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                stringResource(R.string.engine_tested_works, engineName),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (record == null) {
                    SecondaryText(stringResource(R.string.engine_tested_works_empty))
                } else {
                    SecondaryText(stringResource(R.string.engine_tested_works_notice))
                    record.works.forEachIndexed { index, work ->
                        TestedWorkCard(work, language, Modifier.dialogEntryEntrance(index))
                    }
                    SecondaryText(stringResource(R.string.engine_tested_works_source, sourceLabel(record.sourceUrl)))
                }
            }
        },
    )
}

/** 只读卡片：没有点击动作，读屏时整张卡合并成一条朗读。 */
@Composable
private fun TestedWorkCard(work: TestedWork, language: String, modifier: Modifier = Modifier) {
    val title = testedWorkTitle(work, language)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(AppItemShape)
            .background(DialogItemSurface)
            .glassBorder(AppItemShape)
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = TextColor)
        if (work.title != title) SecondaryText(work.title)
        SecondaryText(
            stringResource(R.string.engine_tested_release, work.releaseYear, stringResource(work.edition.labelRes)),
        )
        SecondaryText(
            stringResource(
                R.string.engine_tested_result,
                stringResource(work.progress.labelRes),
                stringResource(work.device.labelRes),
            ),
        )
        if (work.issues.isNotEmpty()) {
            SecondaryText(stringResource(R.string.engine_tested_issues))
            work.issues.forEach { issue ->
                SecondaryText(stringResource(R.string.engine_tested_issue_item, stringResource(issue.labelRes)))
            }
        }
    }
}

@Composable
private fun SecondaryText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = TextColor.copy(alpha = 0.55f))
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
