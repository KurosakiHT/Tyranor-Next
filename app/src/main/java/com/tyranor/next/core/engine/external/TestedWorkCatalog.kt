package com.tyranor.next.core.engine.external

import android.content.Context
import android.os.SystemClock
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.core.net.httpJsonResult
import com.tyranor.next.core.net.optNonBlankString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * 一部实测作品。[releaseYear] 与 [developer] 取自 [vndbId] 指向的 VNDB 条目（`v…` 作品页 / `r…` 发行页），
 * 不能确定的会社为 null，界面只显示年份。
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

/**
 * 名单里的一个引擎。[id] 与 [EngineType] 的名字相同即为本 App 已接入的引擎；
 * 对不上的是名单先行登记、本版还没接入的引擎，凭 [name] 与 [vndbListUrl] 显示在引擎页，不能运行游戏。
 */
data class EngineListing(
    val id: String,
    val name: String?,
    /** 引擎页分类：`GAL` / `RPGM` / `CONSOLE` / `WEB`，只用于尚未接入的引擎；其余取值归 `GAL`。 */
    val category: String?,
    /** 覆盖 App 内置的 VNDB 作品列表地址。 */
    val vndbListUrl: String?,
    /** 作品都支持：不再列「已测试游戏」。 */
    val fullySupported: Boolean,
    val works: List<TestedWork>,
) {
    val integrated: Boolean get() = EngineType.entries.any { it.name == id }
}

/** 以引擎编号为键的名单。 */
typealias EngineListings = Map<String, EngineListing>

/**
 * 引擎名单：已测试游戏、是否都支持，以及 App 尚未接入的引擎。
 *
 * 名单在独立仓库 `SIRENA-Core/Tyranor-Next-Tested-Works` 维护，合并后 App 不用发版就能取到。
 * 先显示上次取到的名单，没有则用随包快照 `assets/tested-works.json`；联网失败时保持现有名单。
 */
object TestedWorkCatalog {
    private const val FILE_NAME = "tested-works.json"
    private const val REPOSITORY = "SIRENA-Core/Tyranor-Next-Tested-Works"

    /** GitHub 连不上时改用 jsDelivr；数据仓库每次更新后会刷新它的缓存。 */
    private val urls = listOf(
        "https://raw.githubusercontent.com/$REPOSITORY/main/$FILE_NAME",
        "https://cdn.jsdelivr.net/gh/$REPOSITORY@main/$FILE_NAME",
    )

    private val _listings = MutableStateFlow<EngineListings?>(null)

    /** 当前名单；null 表示还没从本机读出来。没有登记的引擎不在其中。 */
    val listings: StateFlow<EngineListings?> = _listings.asStateFlow()

    @Volatile
    private var store: TestedWorkStore? = null

    /** 载入本机名单并按需联网刷新；页面每次可见时调用，间隔由 [TestedWorkStore] 控制。 */
    suspend fun refresh(context: Context) {
        val app = context.applicationContext
        val current = store ?: synchronized(this) {
            store ?: TestedWorkStore(
                cache = File(app.filesDir, FILE_NAME),
                readBundled = { app.assets.open(FILE_NAME).bufferedReader().use { it.readText() } },
                urls = urls,
                publish = { _listings.value = it },
            ).also { store = it }
        }
        withContext(Dispatchers.IO) { current.refresh() }
    }
}

/**
 * 名单的本机读取、联网刷新与缓存；[refresh] 会阻塞读写，须在 IO 线程调用。
 * 名单由全 App 共用，已经发出的刷新在页面离开后仍会完成并发布，回来时直接可用。
 */
internal class TestedWorkStore(
    private val cache: File,
    private val readBundled: () -> String,
    private val urls: List<String>,
    private val publish: (EngineListings) -> Unit,
    private val request: (String) -> HttpJsonResult = {
        // 有备用地址可换，不必在连不上的地址上久等
        httpJsonResult(it, connectTimeoutMs = 5_000, readTimeoutMs = 10_000)
    },
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val lock = Mutex()
    private var current: EngineListings? = null
    private var refreshAfter: Long? = null

    suspend fun refresh() = lock.withLock {
        if (current == null) show(readLocal())
        if (refreshAfter?.let { now() < it } == true) return@withLock
        val fetched = fetch()
        // 内容没变就不重复刷新界面和写盘
        if (fetched != null && fetched.second != current) {
            show(fetched.second)
            save(fetched.first)
        }
        refreshAfter = now() + if (fetched == null) RETRY_DELAY_MS else REFRESH_INTERVAL_MS
    }

    private fun show(listings: EngineListings) {
        current = listings
        publish(listings)
    }

    private fun readLocal(): EngineListings =
        runCatching { parseEngineListings(JSONObject(cache.readText())) }.getOrNull()
            ?: runCatching { parseEngineListings(JSONObject(readBundled())) }.getOrNull()
            ?: emptyMap()

    private fun fetch(): Pair<JSONObject, EngineListings>? {
        var status = 0
        for (url in urls) {
            val response = request(url)
            status = response.status
            val json = response.json?.takeIf { status in 200..299 } ?: continue
            parseEngineListings(json)?.let { return json to it }
        }
        AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "TESTED_WORKS", status = status, warning = true)
        return null
    }

    /** 写缓存失败不影响本次显示，下次启动退回旧名单。 */
    private fun save(json: JSONObject) {
        val temp = File(cache.path + ".tmp")
        try {
            temp.writeText(json.toString())
            Files.move(temp.toPath(), cache.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (error: IOException) {
            temp.delete()
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "TESTED_WORKS_CACHE", error = error, warning = true)
        }
    }

    private companion object {
        /** 与 GitHub 原始文件的 5 分钟缓存一致，更短也取不到更新的内容。 */
        const val REFRESH_INTERVAL_MS = 5 * 60_000L
        const val RETRY_DELAY_MS = 60_000L
    }
}

private const val SCHEMA_VERSION = 1
private val vndbIdPattern = Regex("[vr][1-9][0-9]{0,8}")
private val engineIdPattern = Regex("[A-Z][A-Z0-9_]{1,31}")
private val vndbListUrlPattern = Regex("https://vndb\\.org/r\\?f=[A-Za-z0-9_-]{2,200}")

/**
 * 解析名单。版本不符或一个有效引擎都没有时返回 null，由调用方保留现有名单；
 * 格式不对的引擎、格式不对或编号重复的作品只跳过那一条。
 */
internal fun parseEngineListings(root: JSONObject): EngineListings? {
    if (root.optInt("schemaVersion") != SCHEMA_VERSION) return null
    val engines = root.optJSONObject("engines") ?: return null
    return buildMap {
        engines.keys().forEach { id ->
            engines.optJSONObject(id)?.let { parseEngineListing(id, it) }?.let { put(id, it) }
        }
    }.takeIf { it.isNotEmpty() }
}

private fun parseEngineListing(id: String, json: JSONObject): EngineListing? {
    if (!engineIdPattern.matches(id)) return null
    val items = json.optJSONArray("works")
    val listing = EngineListing(
        id = id,
        name = json.optNonBlankString("name"),
        category = json.optNonBlankString("category"),
        vndbListUrl = json.optNonBlankString("vndbListUrl")?.takeIf(vndbListUrlPattern::matches),
        fullySupported = json.optBoolean("fullySupported"),
        works = (0 until (items?.length() ?: 0))
            .mapNotNull { items?.optJSONObject(it)?.let(::parseTestedWork) }
            .distinctBy { it.vndbId }
            .sortedBy { it.releaseYear },
    )
    val usable = if (listing.integrated) {
        listing.works.isNotEmpty() || listing.fullySupported || listing.vndbListUrl != null
    } else {
        listing.name != null && listing.vndbListUrl != null
    }
    return listing.takeIf { usable }
}

private fun parseTestedWork(json: JSONObject): TestedWork? {
    return TestedWork(
        title = json.optNonBlankString("title") ?: return null,
        latinTitle = json.optNonBlankString("latinTitle") ?: return null,
        chineseTitle = json.optNonBlankString("chineseTitle"),
        releaseYear = json.optInt("releaseYear").takeIf { it in 1980..2100 } ?: return null,
        developer = json.optNonBlankString("developer"),
        vndbId = json.optNonBlankString("vndbId")?.takeIf(vndbIdPattern::matches) ?: return null,
    )
}
