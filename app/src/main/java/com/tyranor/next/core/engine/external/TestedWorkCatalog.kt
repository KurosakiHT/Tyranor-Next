package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType

/** 实测推进到哪一步。没有「完美可玩」档：来源里没有任何一部作品被登记为完整验证。 */
enum class TestedProgress {
    /** 至少走到一个结局；不代表全部路线。 */
    EndingReached,

    /** 进入过剧情或正常操作流程，没有走到结局的记录。 */
    InGame,
}

/** 实测用的设备。 */
enum class TestedDevice { Emulator, Phone, PhoneAndEmulator }

/** 实测的游戏版本；来源没写明的一律 [Unrecorded]，不推断。 */
enum class TestedEdition {
    Japanese,
    Chinese,
    JapaneseAndChinese,
    JapaneseTrial,
    SteamChinese,
    SteamEnglishAndChinese,
    SteamJapaneseAndChinese,
    Unrecorded,
}

/** 来源里登记的已知问题与尚未覆盖的部分；文案由界面层映射。 */
enum class TestedIssue {
    /** 没有「从 Tyranor Next 扫描并启动」的记录（直接拉起宿主测的）。 */
    NotLaunchedFromApp,

    /** 测的是引擎内核，外置模块与本应用的联动还没验收。 */
    EngineCoreOnly,

    /** 实测用的是旧版模块，当前版本没有复测。 */
    OldModuleBuild,

    /** 真机只跑到开头，其余在模拟器上测。 */
    PhoneOpeningOnly,
    SaveLoadUntested,
    BattleUntested,

    /** 有声音输出，但没有人工听过效果。 */
    AudioNotListened,

    /** 影片没有解码后端，会被跳过。 */
    MoviesSkipped,
    OpeningMovieFails,

    /** 影片在读档后从头播放。 */
    MovieRestartsAfterLoad,
    MenusIncomplete,
    MenuSoundMissing,
    SubmenuTouchBack,

    /** 依赖 DLL 的外挂汉化不生效，按日文原版运行。 */
    DllPatchIgnored,
    PcSaveUnsupported,

    /** 鉴赏页用模块自带的替代界面。 */
    GalleryFallback,
    VolumeLabelsWrong,

    /** 偶发卡死已在同引擎其他作品上修复，本作没有复测。 */
    FreezeFixNotRetested,
}

/**
 * 一部实测作品。
 *
 * [releaseYear] 是这部作品（重制版、附录、分章作品则为对应那一版）的首次发售年份，取自 [vndbId] 指向的
 * VNDB 条目（`v…` 作品页 / `r…` 发行页），不是汉化版或 Steam 版的上架年份。
 */
data class TestedWork(
    val title: String,
    val latinTitle: String,
    val chineseTitle: String?,
    val releaseYear: Int,
    val vndbId: String,
    val edition: TestedEdition,
    val progress: TestedProgress,
    val device: TestedDevice,
    val issues: List<TestedIssue> = emptyList(),
)

/** 某个引擎的实测登记：[sourceUrl] 固定到登记时核对的那次提交，便于复查。 */
data class TestedWorkRecord(val sourceUrl: String, val works: List<TestedWork>)

/**
 * 外置引擎「已测试作品」登记表。
 *
 * 只收各外置模块仓库里写明在 Android 上实测过的作品；只在桌面端或上游测过、只能识别、或各项实测都为空的不收。
 * 新增或修改条目时：结论照抄来源的程度，不拔高；年份用 VNDB 核对并填 [TestedWork.vndbId]，查不到就不登记；
 * 同步更新 [TestedWorkRecord.sourceUrl] 的提交号。没有登记的引擎返回 null，界面显示空状态。
 * 作品名是专有名词，按原文收录，不进 strings.xml。
 */
object TestedWorkCatalog {
    fun recordOf(engine: EngineType): TestedWorkRecord? = records[engine]

    private const val REPO = "https://github.com/SIRENA-Core/Tyranor-Next-"

    private val records: Map<EngineType, TestedWorkRecord> = mapOf(
        EngineType.AGE to TestedWorkRecord(
            sourceUrl = REPO + "AGE/blob/3ffa5d74aa43bbe1458281834c7af3ba08582d8b/README.md",
            works = listOf(
                TestedWork(
                    "戦女神ZERO", "Ikusa Megami Zero", "战女神ZERO",
                    2008, "v768", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                    ),
                ),
                TestedWork(
                    "戦女神VERITA", "Ikusa Megami VERITA", "战女神VERITA",
                    2010, "v2836", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.BattleUntested,
                    ),
                ),
                TestedWork(
                    "神採りアルケミーマイスター", "Kamidori Alchemy Meister", "神采炼金大师",
                    2011, "v5652", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.PhoneAndEmulator,
                    listOf(
                        TestedIssue.BattleUntested,
                    ),
                ),
                TestedWork(
                    "創刻のアテリアル", "Soukoku no Arterial", "创刻的动脉",
                    2012, "v8424", TestedEdition.JapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.BattleUntested,
                    ),
                ),
                TestedWork(
                    "魔導巧殻 ～闇の月女神は導国で詠う～", "Madou Koukaku", "魔导巧壳 ～暗之月女神在导国咏唱～",
                    2013, "v11620", TestedEdition.Japanese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.BattleUntested,
                        TestedIssue.SaveLoadUntested,
                        TestedIssue.DllPatchIgnored,
                    ),
                ),
            ),
        ),
        EngineType.IMPACTO to TestedWorkRecord(
            sourceUrl = REPO + "MAGES/blob/f9918520716a58d2b2c4c67f882f5a6f1d583e01/README.md",
            works = listOf(
                TestedWork(
                    "メモリーズオフ6 ～T-wave～", "Memories Off 6 ~T-Wave~", "秋之回忆6 ～三角波澜～",
                    2008, "v1646", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.PhoneAndEmulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.OpeningMovieFails,
                        TestedIssue.MenusIncomplete,
                        TestedIssue.PcSaveUnsupported,
                    ),
                ),
                TestedWork(
                    "カオスヘッド ノア", "CHAOS;HEAD NOAH", "混沌头脑 NOAH",
                    2009, "v22505", TestedEdition.SteamJapaneseAndChinese, TestedProgress.EndingReached, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "シュタインズ・ゲート", "STEINS;GATE", "命运石之门",
                    2009, "v2002", TestedEdition.SteamEnglishAndChinese, TestedProgress.EndingReached, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.MenuSoundMissing,
                        TestedIssue.SubmenuTouchBack,
                    ),
                ),
                TestedWork(
                    "シュタインズ・ゲート ゼロ", "STEINS;GATE 0", "命运石之门 0",
                    2015, "v17102", TestedEdition.SteamChinese, TestedProgress.EndingReached, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.MenuSoundMissing,
                        TestedIssue.SubmenuTouchBack,
                    ),
                ),
            ),
        ),
        EngineType.SHIINARIO to TestedWorkRecord(
            sourceUrl = REPO + "ShiinaRio/blob/c74ce27e553a1f7e41766a579ceb9fce0bf8577b/README.md",
            works = listOf(
                TestedWork(
                    "抜きゲーみたいな島に住んでる貧乳はどうすりゃいいですか？", "NUKITASHI", "拔作岛",
                    2018, "v22899", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.OldModuleBuild,
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.SaveLoadUntested,
                    ),
                ),
            ),
        ),
        EngineType.MINORI to TestedWorkRecord(
            sourceUrl = REPO + "Minori/blob/0996de89c801b08709109cb952ea1ff69f8a0934/README.md",
            works = listOf(
                TestedWork(
                    "ef - the first tale.", "ef - the first tale.", "悠久之翼 前篇",
                    2006, "r389", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.GalleryFallback,
                    ),
                ),
                TestedWork(
                    "ef - the latter tale.", "ef - the latter tale.", "悠久之翼 后篇",
                    2008, "r599", TestedEdition.JapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.GalleryFallback,
                    ),
                ),
                TestedWork(
                    "eden*", "eden*", "伊甸园",
                    2009, "v1286", TestedEdition.JapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                ),
                TestedWork(
                    "すぴぱら STORY #01", "Supipara Chapter 1", "魔女爱丽丝 STORY #01",
                    2012, "r13349", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.Emulator,
                ),
                TestedWork(
                    "夏空のペルセウス", "Natsuzora no Perseus", "夏空的英仙座",
                    2012, "v10597", TestedEdition.JapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                ),
                TestedWork(
                    "ソレヨリノ前奏詩", "Soreyori no Prologue", "永不落幕的前奏诗",
                    2015, "v15637", TestedEdition.JapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.MovieRestartsAfterLoad,
                    ),
                ),
                TestedWork(
                    "ソレヨリノ前奏詩（プロローグ） アペンドH", "Soreyori no Prologue [BugBug Append H]", "永不落幕的前奏诗 序曲（附录）",
                    2015, "r40718", TestedEdition.JapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.VolumeLabelsWrong,
                    ),
                ),
                TestedWork(
                    "トリノライン：ジェネシス", "TRINOLINE: GENESIS", "特里诺兰：创世纪",
                    2018, "v21295", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.Emulator,
                ),
                TestedWork(
                    "すぴぱら STORY #02", "Supipara Chapter 2", "魔女爱丽丝 STORY #02",
                    2018, "r53025", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.Emulator,
                ),
            ),
        ),
        EngineType.MAJIRO to TestedWorkRecord(
            sourceUrl = REPO + "Majiro/blob/125ef93f081cc113623dc747d114d37fab1e401b/README.md",
            works = listOf(
                TestedWork(
                    "ナルキッソス 1st & 2nd", "Narcissu 1st & 2nd", "水仙 1st & 2nd",
                    2005, "v10", TestedEdition.SteamJapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.SaveLoadUntested,
                        TestedIssue.MoviesSkipped,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "120円の春", "¥120 Spring", "120日元之春",
                    2005, "v2585", TestedEdition.Chinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.MoviesSkipped,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "ナルキッソス ヒメコのエピローグ", "Narcissu: Himeko's Epilogue", "水仙：姬子的终章",
                    2010, "v18736", TestedEdition.SteamJapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.MoviesSkipped,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "ナルキッソス 0 -ZERO-", "Narcissu: Zero", "水仙 Zero",
                    2010, "v18738", TestedEdition.SteamJapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.SaveLoadUntested,
                        TestedIssue.MoviesSkipped,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "双子座のパラドクス", "Futagoza no Paradox", "双子座的悖论",
                    2013, "v11865", TestedEdition.Japanese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.MoviesSkipped,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "ナルキッソス -スミレ-", "Narcissu: Sumire", "水仙：堇",
                    2015, "v18739", TestedEdition.SteamJapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.SaveLoadUntested,
                        TestedIssue.MoviesSkipped,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "ナルキッソス 小さなイリス", "Narcissu: A Little Iris", "水仙：小小鸢尾花",
                    2016, "r44151", TestedEdition.SteamJapaneseAndChinese, TestedProgress.InGame, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.SaveLoadUntested,
                        TestedIssue.MoviesSkipped,
                        TestedIssue.AudioNotListened,
                    ),
                ),
            ),
        ),
        EngineType.N2SYSTEM to TestedWorkRecord(
            sourceUrl = REPO + "N2System/blob/17e04c6ce8cc799639564278d77ffde18e3c3a18/docs/validation.md",
            works = listOf(
                TestedWork(
                    "鬼哭街（2002）", "Kikokugai: The Cyber Slayer (2002)", "鬼哭街（2002 原版）",
                    2002, "r464", TestedEdition.Chinese, TestedProgress.EndingReached, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "斬魔大聖デモンベイン", "Demonbane", "斩魔大圣 Demonbane",
                    2003, "v231", TestedEdition.Chinese, TestedProgress.EndingReached, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.SaveLoadUntested,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "装甲悪鬼村正", "Full Metal Daemon: Muramasa", "装甲恶鬼村正",
                    2009, "v2016", TestedEdition.Chinese, TestedProgress.EndingReached, TestedDevice.PhoneAndEmulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.PhoneOpeningOnly,
                        TestedIssue.FreezeFixNotRetested,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "装甲悪鬼村正 邪念編", "Full Metal Daemon: Muramasa Jyanen-hen", "装甲恶鬼村正 邪念篇",
                    2010, "v4707", TestedEdition.Chinese, TestedProgress.EndingReached, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.AudioNotListened,
                    ),
                ),
                TestedWork(
                    "鬼哭街（2011）", "Kikokugai - The Cyber Slayer (2011)", "鬼哭街（重置版）",
                    2011, "r13315", TestedEdition.Chinese, TestedProgress.EndingReached, TestedDevice.Emulator,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                        TestedIssue.SaveLoadUntested,
                        TestedIssue.AudioNotListened,
                    ),
                ),
            ),
        ),
        EngineType.AI5WIN to TestedWorkRecord(
            sourceUrl = REPO + "AI5WIN/blob/dcd2c171e3b0048a1733b3cfea41dfe1edfe0de7/CHANGELOG.md",
            works = listOf(
                TestedWork(
                    "この世の果てで恋を唄う少女YU-NO", "YU-NO", "在世界尽头咏唱恋曲的少女YU-NO",
                    1996, "v1377", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Phone,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                    ),
                ),
                TestedWork(
                    "臭作", "Shuusaku", null,
                    1998, "v1130", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Phone,
                    listOf(
                        TestedIssue.NotLaunchedFromApp,
                    ),
                ),
            ),
        ),
        EngineType.QLIE to TestedWorkRecord(
            sourceUrl = REPO + "QLIE/blob/3c3088eefe5cbd6ba8847d6d3f6962115f3ffd66/SUPPORTED-WORKS.md",
            works = listOf(
                TestedWork(
                    "死神の接吻は別離の味", "Shinigami no Kiss wa Wakare no Aji", "死神之吻乃离别之味",
                    2009, "v1660", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "美少女万華鏡 -呪われし伝説の少女-", "Bishoujo Mangekyou -Norowareshi Densetsu no Shoujo-", "美少女万华镜 -被诅咒之传说少女-",
                    2011, "v8038", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "七つのふしぎの終わるとき", "Nanatsu no Fushigi no Owaru Toki", "七之不思议终结之时",
                    2011, "v7023", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "美少女万華鏡 -忘れな草と永遠の少女-", "Bishoujo Mangekyou -Wasurenagusa to Eien no Shoujo-", "美少女万华镜 -勿忘草与永远的少女-",
                    2012, "v11071", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "月に寄りそう乙女の作法", "Tsuki ni Yorisou Otome no Sahou", "近月少女的礼仪",
                    2012, "v10680", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "恋剣乙女", "Koiken Otome", null,
                    2012, "v10608", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "乙女理論とその周辺 -Ecole de Paris-", "Otome Riron to Sono Shuuhen -Ecole de Paris-", "少女理论及其周边 -École de Paris-",
                    2013, "v12246", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "美少女万華鏡 -かつて少女だった君へ-", "Bishoujo Mangekyou -Katsute Shoujo Datta Kimi e-", "美少女万华镜 -献给曾经是少女的你-",
                    2014, "v14240", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "月に寄りそう乙女の作法2", "Tsuki ni Yorisou Otome no Sahou 2", "近月少女的礼仪2",
                    2014, "v15293", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "美少女万華鏡 -神が造りたもうた少女たち-", "Bishoujo Mangekyou -Kami ga Tsukuritamouta Shoujo-tachi-", "美少女万华镜 -神明所创造的少女们-",
                    2015, "v14365", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "乙女理論とその後の周辺 -Belle Epoque-", "Otome Riron to Sono go no Shuuhen -Belle Epoque-", "少女理论及其之后的周边 -美好年代篇-",
                    2016, "v18130", TestedEdition.Unrecorded, TestedProgress.InGame, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "月に寄りそう乙女の作法2.1 E×S×PAR!!", "Tsuki ni Yorisou Otome no Sahou 2.1 ExSxPAR!!", "近月少女的礼仪2.1",
                    2017, "v20623", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "はにデビ！ Honey & Devil", "Hanidebi! Honey & Devil", null,
                    2017, "v20470", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "美少女万華鏡 -罪と罰の少女-", "Bishoujo Mangekyou -Tsumi to Batsu no Shoujo-", "美少女万华镜 -罪与罚的少女-",
                    2017, "v19182", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "月に寄りそう乙女の作法2.2 A×L+SA!!", "Tsuki ni Yorisou Otome no Sahou 2.2 AxL+SA!!", "近月少女的礼仪2.2",
                    2017, "v21501", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "美少女万華鏡 -理と迷宮の少女-", "Bishoujo Mangekyou -Kotowari to Meikyuu no Shoujo-", "美少女万华镜 -理与迷宫的少女-",
                    2020, "v27057", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "ハッピーライヴ ショウアップ！", "Happy Live, Show Up!", null,
                    2021, "r79470", TestedEdition.JapaneseTrial, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
                TestedWork(
                    "美少女万華鏡異聞 雪おんな", "Bishoujo Mangekyou Ibun - Yuki Onna", "美少女万华镜异闻 雪女",
                    2024, "v44184", TestedEdition.Unrecorded, TestedProgress.EndingReached, TestedDevice.Phone,
                    listOf(
                        TestedIssue.EngineCoreOnly,
                    ),
                ),
            ),
        ),
    )
}
