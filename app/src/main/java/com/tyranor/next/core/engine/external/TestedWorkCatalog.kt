package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType

/**
 * 一部实测作品。
 *
 * [releaseYear] 是这部作品（重制版、附录、分章作品则为对应那一版）的首次发售年份，不是汉化版或 Steam 版的上架年份；
 * [developer] 是主要开发会社，写法照 VNDB。两者都取自 [vndbId] 指向的 VNDB 条目（`v…` 作品页 / `r…` 发行页），
 * 不能确定的会社留 null，界面只显示年份。
 */
data class TestedWork(
    val title: String,
    val latinTitle: String,
    val chineseTitle: String?,
    val releaseYear: Int,
    val developer: String?,
    val vndbId: String,
) {
    val vndbUrl: String get() = "https://vndb.org/$vndbId"
}

/** 某个引擎的实测登记：[sourceUrl] 固定到登记时核对的那次提交，便于复查。 */
data class TestedWorkRecord(val sourceUrl: String, val works: List<TestedWork>)

/**
 * 外置引擎「已测试游戏」登记表。
 *
 * 只收各外置模块仓库里写明在 Android 上实测过的作品；只在桌面端或上游测过、只能识别、或各项实测都为空的不收。
 * 登记只表示在 Android 上实测过，不表示能完整通关。新增或修改条目时：年份用 VNDB 核对并填 [TestedWork.vndbId]，查不到就不登记；会社不确定就不写；
 * 同步更新 [TestedWorkRecord.sourceUrl] 的提交号。没有登记的引擎返回 null，界面显示空状态。
 * 作品名是专有名词，日文原名、罗马字 / 英文名与中文名作为目录数据收录，由界面按语言选用，不进 strings.xml。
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
                    2008, "Eushully", "v768",
                ),
                TestedWork(
                    "戦女神VERITA", "Ikusa Megami VERITA", "战女神VERITA",
                    2010, "Eushully", "v2836",
                ),
                TestedWork(
                    "神採りアルケミーマイスター", "Kamidori Alchemy Meister", "神采炼金大师",
                    2011, "Eushully", "v5652",
                ),
                TestedWork(
                    "創刻のアテリアル", "Soukoku no Arterial", "创刻的动脉",
                    2012, "Eushully", "v8424",
                ),
                TestedWork(
                    "魔導巧殻 ～闇の月女神は導国で詠う～", "Madou Koukaku", "魔导巧壳 ～暗之月女神在导国咏唱～",
                    2013, "Eushully", "v11620",
                ),
            ),
        ),
        EngineType.IMPACTO to TestedWorkRecord(
            sourceUrl = REPO + "MAGES/blob/f9918520716a58d2b2c4c67f882f5a6f1d583e01/README.md",
            works = listOf(
                TestedWork(
                    "メモリーズオフ6 ～T-wave～", "Memories Off 6 ~T-Wave~", "秋之回忆6 ～三角波澜～",
                    2008, "MAGES.", "v1646",
                ),
                TestedWork(
                    "カオスヘッド ノア", "CHAOS;HEAD NOAH", "混沌头脑 NOAH",
                    2009, "MAGES. / NITRO PLUS", "v22505",
                ),
                TestedWork(
                    "シュタインズ・ゲート", "STEINS;GATE", "命运石之门",
                    2009, "MAGES. / NITRO PLUS", "v2002",
                ),
                TestedWork(
                    "シュタインズ・ゲート ゼロ", "STEINS;GATE 0", "命运石之门 0",
                    2015, "MAGES.", "v17102",
                ),
            ),
        ),
        EngineType.SHIINARIO to TestedWorkRecord(
            sourceUrl = REPO + "ShiinaRio/blob/c74ce27e553a1f7e41766a579ceb9fce0bf8577b/README.md",
            works = listOf(
                TestedWork(
                    "抜きゲーみたいな島に住んでる貧乳はどうすりゃいいですか？", "NUKITASHI", "拔作岛",
                    2018, "Qruppo", "v22899",
                ),
            ),
        ),
        EngineType.MINORI to TestedWorkRecord(
            sourceUrl = REPO + "Minori/blob/0996de89c801b08709109cb952ea1ff69f8a0934/README.md",
            works = listOf(
                TestedWork(
                    "ef - the first tale.", "ef - the first tale.", "悠久之翼 前篇",
                    2006, "minori", "r389",
                ),
                TestedWork(
                    "ef - the latter tale.", "ef - the latter tale.", "悠久之翼 后篇",
                    2008, "minori", "r599",
                ),
                TestedWork(
                    "eden*", "eden*", "伊甸园",
                    2009, "minori", "v1286",
                ),
                TestedWork(
                    "すぴぱら STORY #01", "Supipara Chapter 1", "魔女爱丽丝 STORY #01",
                    2012, "minori", "r13349",
                ),
                TestedWork(
                    "夏空のペルセウス", "Natsuzora no Perseus", "夏空的英仙座",
                    2012, "minori", "v10597",
                ),
                TestedWork(
                    "ソレヨリノ前奏詩", "Soreyori no Prologue", "永不落幕的前奏诗",
                    2015, "minori", "v15637",
                ),
                TestedWork(
                    "ソレヨリノ前奏詩（プロローグ） アペンドH", "Soreyori no Prologue [BugBug Append H]", "永不落幕的前奏诗 序曲（附录）",
                    2015, null, "r40718",
                ),
                TestedWork(
                    "トリノライン：ジェネシス", "TRINOLINE: GENESIS", "特里诺兰：创世纪",
                    2018, "minori", "v21295",
                ),
                TestedWork(
                    "すぴぱら STORY #02", "Supipara Chapter 2", "魔女爱丽丝 STORY #02",
                    2018, "minori", "r53025",
                ),
            ),
        ),
        EngineType.MAJIRO to TestedWorkRecord(
            sourceUrl = REPO + "Majiro/blob/125ef93f081cc113623dc747d114d37fab1e401b/README.md",
            works = listOf(
                TestedWork(
                    "ナルキッソス 1st & 2nd", "Narcissu 1st & 2nd", "水仙 1st & 2nd",
                    2005, "Stage-nana", "v10",
                ),
                TestedWork(
                    "120円の春", "¥120 Spring", "120日元之春",
                    2005, "NekoNeko Soft", "v2585",
                ),
                TestedWork(
                    "ナルキッソス ヒメコのエピローグ", "Narcissu: Himeko's Epilogue", "水仙：姬子的终章",
                    2010, "Stage-nana", "v18736",
                ),
                TestedWork(
                    "ナルキッソス 0 -ZERO-", "Narcissu: Zero", "水仙 Zero",
                    2010, "Stage-nana", "v18738",
                ),
                TestedWork(
                    "双子座のパラドクス", "Futagoza no Paradox", "双子座的悖论",
                    2013, "Cotton Soft", "v11865",
                ),
                TestedWork(
                    "ナルキッソス -スミレ-", "Narcissu: Sumire", "水仙：堇",
                    2015, "Stage-nana", "v18739",
                ),
                TestedWork(
                    "ナルキッソス 小さなイリス", "Narcissu: A Little Iris", "水仙：小小鸢尾花",
                    2016, null, "r44151",
                ),
            ),
        ),
        EngineType.N2SYSTEM to TestedWorkRecord(
            sourceUrl = REPO + "N2System/blob/17e04c6ce8cc799639564278d77ffde18e3c3a18/docs/validation.md",
            works = listOf(
                TestedWork(
                    "鬼哭街（2002）", "Kikokugai: The Cyber Slayer (2002)", "鬼哭街（2002 原版）",
                    2002, "NITRO PLUS", "r464",
                ),
                TestedWork(
                    "斬魔大聖デモンベイン", "Demonbane", "斩魔大圣 Demonbane",
                    2003, "NITRO PLUS", "v231",
                ),
                TestedWork(
                    "装甲悪鬼村正", "Full Metal Daemon: Muramasa", "装甲恶鬼村正",
                    2009, "NITRO PLUS", "v2016",
                ),
                TestedWork(
                    "装甲悪鬼村正 邪念編", "Full Metal Daemon: Muramasa Jyanen-hen", "装甲恶鬼村正 邪念篇",
                    2010, "NITRO PLUS", "v4707",
                ),
                TestedWork(
                    "鬼哭街（2011）", "Kikokugai - The Cyber Slayer (2011)", "鬼哭街（重置版）",
                    2011, "NITRO PLUS", "r13315",
                ),
            ),
        ),
        EngineType.AI5WIN to TestedWorkRecord(
            sourceUrl = REPO + "AI5WIN/blob/dcd2c171e3b0048a1733b3cfea41dfe1edfe0de7/CHANGELOG.md",
            works = listOf(
                TestedWork(
                    "この世の果てで恋を唄う少女YU-NO", "YU-NO", "在世界尽头咏唱恋曲的少女YU-NO",
                    1996, "elf", "v1377",
                ),
                TestedWork(
                    "臭作", "Shuusaku", null,
                    1998, "elf", "v1130",
                ),
            ),
        ),
        EngineType.QLIE to TestedWorkRecord(
            sourceUrl = REPO + "QLIE/blob/3c3088eefe5cbd6ba8847d6d3f6962115f3ffd66/SUPPORTED-WORKS.md",
            works = listOf(
                TestedWork(
                    "死神の接吻は別離の味", "Shinigami no Kiss wa Wakare no Aji", "死神之吻乃离别之味",
                    2009, "ALcot Honey Comb", "v1660",
                ),
                TestedWork(
                    "美少女万華鏡 -呪われし伝説の少女-", "Bishoujo Mangekyou -Norowareshi Densetsu no Shoujo-", "美少女万华镜 -被诅咒之传说少女-",
                    2011, "ωstar", "v8038",
                ),
                TestedWork(
                    "七つのふしぎの終わるとき", "Nanatsu no Fushigi no Owaru Toki", "七之不思议终结之时",
                    2011, "etude", "v7023",
                ),
                TestedWork(
                    "美少女万華鏡 -忘れな草と永遠の少女-", "Bishoujo Mangekyou -Wasurenagusa to Eien no Shoujo-", "美少女万华镜 -勿忘草与永远的少女-",
                    2012, "ωstar", "v11071",
                ),
                TestedWork(
                    "月に寄りそう乙女の作法", "Tsuki ni Yorisou Otome no Sahou", "近月少女的礼仪",
                    2012, "Navel", "v10680",
                ),
                TestedWork(
                    "恋剣乙女", "Koiken Otome", null,
                    2012, "Eufonie", "v10608",
                ),
                TestedWork(
                    "乙女理論とその周辺 -Ecole de Paris-", "Otome Riron to Sono Shuuhen -Ecole de Paris-", "少女理论及其周边 -École de Paris-",
                    2013, "Navel", "v12246",
                ),
                TestedWork(
                    "美少女万華鏡 -かつて少女だった君へ-", "Bishoujo Mangekyou -Katsute Shoujo Datta Kimi e-", "美少女万华镜 -献给曾经是少女的你-",
                    2014, "ωstar", "v14240",
                ),
                TestedWork(
                    "月に寄りそう乙女の作法2", "Tsuki ni Yorisou Otome no Sahou 2", "近月少女的礼仪2",
                    2014, "Navel", "v15293",
                ),
                TestedWork(
                    "美少女万華鏡 -神が造りたもうた少女たち-", "Bishoujo Mangekyou -Kami ga Tsukuritamouta Shoujo-tachi-", "美少女万华镜 -神明所创造的少女们-",
                    2015, "ωstar", "v14365",
                ),
                TestedWork(
                    "乙女理論とその後の周辺 -Belle Epoque-", "Otome Riron to Sono go no Shuuhen -Belle Epoque-", "少女理论及其之后的周边 -美好年代篇-",
                    2016, "Navel", "v18130",
                ),
                TestedWork(
                    "月に寄りそう乙女の作法2.1 E×S×PAR!!", "Tsuki ni Yorisou Otome no Sahou 2.1 ExSxPAR!!", "近月少女的礼仪2.1",
                    2017, "Navel", "v20623",
                ),
                TestedWork(
                    "はにデビ！ Honey & Devil", "Hanidebi! Honey & Devil", null,
                    2017, "Eufonie", "v20470",
                ),
                TestedWork(
                    "美少女万華鏡 -罪と罰の少女-", "Bishoujo Mangekyou -Tsumi to Batsu no Shoujo-", "美少女万华镜 -罪与罚的少女-",
                    2017, "ωstar", "v19182",
                ),
                TestedWork(
                    "月に寄りそう乙女の作法2.2 A×L+SA!!", "Tsuki ni Yorisou Otome no Sahou 2.2 AxL+SA!!", "近月少女的礼仪2.2",
                    2017, "Navel", "v21501",
                ),
                TestedWork(
                    "美少女万華鏡 -理と迷宮の少女-", "Bishoujo Mangekyou -Kotowari to Meikyuu no Shoujo-", "美少女万华镜 -理与迷宫的少女-",
                    2020, "ωstar", "v27057",
                ),
                TestedWork(
                    "ハッピーライヴ ショウアップ！", "Happy Live, Show Up!", null,
                    2021, "FAVORITE", "r79470",
                ),
                TestedWork(
                    "美少女万華鏡異聞 雪おんな", "Bishoujo Mangekyou Ibun - Yuki Onna", "美少女万华镜异闻 雪女",
                    2024, "ωstar", "v44184",
                ),
            ),
        ),
    )
}
