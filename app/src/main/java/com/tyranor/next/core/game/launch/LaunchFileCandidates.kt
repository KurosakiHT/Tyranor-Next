package com.tyranor.next.core.game.launch

import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.EngineScanner
import java.util.Locale

/**
 * 「启动文件」候选的纯选择逻辑（过滤 / 排序 / 当前项推导），目录 I/O 由调用方注入。
 *
 * 目录枚举有两套来源：真实路径 File 直读（内置存储或已授予“所有文件访问”）与 SAF 兜底
 * （SD 卡 / 未授权时 File 枚举静默为空）。本对象只消费统一的 [LaunchFileEntry]，保证两条来源下的
 * 过滤、排序与回显语义一致，并可脱离 Android 运行时做单元测试。
 */
internal object LaunchFileCandidates {

    /** 旧版目录哨兵 launchTarget（“[游戏目录]”）。 */
    const val LEGACY_GAME_DIR_TARGET = "\u005B\u6E38\u620F\u76EE\u5F55\u005D"

    /** KRKR 脚本/主启动归档优先顺序（自动探测与弹窗回显共用，避开 bgimage 等纯素材档）。 */
    val KR_PREFERRED_NAMES = listOf(
        "data.xp3", "main.xp3", "scn.xp3", "patch.xp3", "scenario.xp3",
        "startup.tjs", "0.ebk",
    )

    /** 手动启动文件（可含子目录相对路径）归一为文件名。 */
    fun fileNameOf(manual: String): String =
        manual.trim().replace('\\', '/').substringAfterLast('/')

    /** KRKR 候选展示顺序：xp3 在前、exe 在后，组内按名称忽略大小写排序。 */
    fun krkrNames(entries: List<LaunchFileEntry>): List<String> {
        val xp3 = entries.filter { it.name.isNotBlank() && it.name.lowercase(Locale.ROOT).endsWith(".xp3") }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .map { it.name }
        val exe = entries.filter { it.name.isNotBlank() && it.name.lowercase(Locale.ROOT).endsWith(".exe") }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .map { it.name }
        return xp3 + exe
    }

    /** launchTarget 是否可作为自动入口候选（排除目录哨兵与 bg* 素材档）。 */
    fun isLaunchTargetCandidate(target: String?): Boolean {
        if (target.isNullOrBlank()) return false
        if (target == LEGACY_GAME_DIR_TARGET) return false
        if (target.equals(EngineScanner.LAUNCH_TARGET_GAME_DIR, ignoreCase = true)) return false
        return !target.lowercase(Locale.ROOT).startsWith("bg")
    }

    /**
     * KRKR 当前入口名：手动 → 常见启动档 → launchTarget → 首个非 bg xp3；
     * 按 [entries] 原始枚举顺序推导，与 `KirikiriAdapter.pickKrActivateEntry` 保持一致。
     * 返回项可能不在展示候选（如 `startup.tjs` / 子目录手动项）内，由弹窗选择是否预选。
     */
    fun krkrCurrentName(entries: List<LaunchFileEntry>, game: ScanGame): String? {
        fun find(name: String): String? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }?.name

        game.launchFile?.takeIf { it.isNotBlank() }?.let { manual ->
            val normalized = manual.trim().replace('\\', '/')
            // 子目录手动项不在根目录候选列表内：原样返回（弹窗不预选），
            // 避免确认后被改写为根目录同名文件而改变启动项
            if (normalized.contains('/')) return normalized
            return find(normalized) ?: normalized
        }
        KR_PREFERRED_NAMES.forEach { preferred -> find(preferred)?.let { return it } }
        if (isLaunchTargetCandidate(game.launchTarget)) {
            find(fileNameOf(game.launchTarget))?.let { return it }
        }
        return entries.firstOrNull {
            it.name.lowercase(Locale.ROOT).endsWith(".xp3") && !it.name.lowercase(Locale.ROOT).startsWith("bg")
        }?.name
    }

    private val pcAuxiliary = Regex(
        "settings|unins|setup|install|update|patch|crack|keygen|^inst$|^sdrt[0-9]{4}(_x64|_win32)?$|^unitycrashhandler(32|64)$",
        RegexOption.IGNORE_CASE,
    )

    /** 仅接受游戏目录下的单个文件名，避免向 Winlator 传递绝对路径或跨目录路径。 */
    fun isPcExecutable(name: String): Boolean =
        name.endsWith(".exe", ignoreCase = true) &&
            name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }

    /** 扫描与启动文件选择器共用排序。辅助工具排在最后，仍允许用户显式选择。 */
    fun pcOptions(entries: List<LaunchFileEntry>, dirName: String, manual: String?): LaunchFileOptions {
        fun normalized(value: String) = value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        val directory = normalized(dirName)
        val names = entries.filter { isPcExecutable(it.name) }.sortedWith(
            compareBy<LaunchFileEntry> {
                val base = it.name.substringBeforeLast('.')
                val stem = normalized(base)
                when {
                    base.startsWith('.') || pcAuxiliary.containsMatchIn(base) -> 3
                    directory.isEmpty() || stem.isEmpty() -> 2
                    stem == directory -> 0
                    stem.contains(directory) || directory.contains(stem) -> 1
                    else -> 2
                }
            }.thenByDescending { it.size }.thenBy { it.name.lowercase(Locale.ROOT) }.thenBy { it.name },
        ).map { it.name }
        val current = manual?.let { value ->
            names.firstOrNull { it == value }
        }
        return LaunchFileOptions(names, current)
    }
}
