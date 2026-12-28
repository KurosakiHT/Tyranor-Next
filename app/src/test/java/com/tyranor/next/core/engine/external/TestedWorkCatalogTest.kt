package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.builtin.BuiltinEngineRegistry
import com.tyranor.next.core.net.HttpJsonResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TestedWorkCatalogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val bundledText = File("src/main/assets/tested-works.json").readText()

    private fun work(id: String, year: Any = 2010, extra: String = "") =
        """{"title":"T$id","latinTitle":"L$id","chineseTitle":null,"releaseYear":$year,"developer":null,"vndbId":"$id"$extra}"""

    private fun root(engines: String, version: Int = 1) =
        JSONObject("""{"schemaVersion":$version,"engines":{$engines}}""")

    private fun list(vararg ids: String) = root(""""AGE":{"works":[${ids.joinToString { work(it) }}]}""")

    private fun ids(works: TestedWorks?) = works?.get(EngineType.AGE)?.map { it.vndbId }

    @Test
    fun bundledSnapshotParsesWithoutDroppingAnything() {
        // 按支持快照中全部已登记引擎的版本检查数据完整性，最低版本另测。
        val works = parseTestedWorks(JSONObject(bundledText), "1.90")!!
        val engines = JSONObject(bundledText).getJSONObject("engines")
        assertEquals(engines.keys().asSequence().toSet(), works.keys.map { it.name }.toSet())
        works.forEach { (engine, items) ->
            assertTrue(
                engine.name,
                ExternalEngineModuleRegistry.moduleForEngine(engine) != null ||
                    BuiltinEngineRegistry.resolve(engine) != null,
            )
            assertEquals(engine.name, engines.getJSONObject(engine.name).getJSONArray("works").length(), items.size)
        }
    }

    @Test
    fun bundledCatSystemWorksRequireTheBuiltinHostVersion() {
        val snapshot = JSONObject(bundledText)
        val engine = EngineType.CATSYSTEM2
        assertEquals(emptyList<TestedWork>(), parseTestedWorks(snapshot, "1.89")!!.getValue(engine))
        val works = parseTestedWorks(snapshot, "1.90")!!.getValue(engine)
        assertTrue(works.any { it.vndbId == "v18498" && it.title == "ISLAND" })
    }

    @Test
    fun invalidEntriesAreSkippedAndTheRestIsSortedByYear() {
        val works = parseTestedWorks(
            root(
                """"FUTURE_ENGINE":{"works":[${work("v9")}]},"YURIS":{"works":[]},"AGE":{"works":[
                ${work("v3", 2012, ""","note":"x"""")},${work("v1", 2001)},${work("v1", 2002)},
                ${work("https://example.com")},${work("v4", 0)},${work("v5", "null")},{"title":"only"},7]}""",
            ),
        )!!
        assertEquals(setOf(EngineType.AGE), works.keys)
        assertEquals(listOf("v1", "v3"), ids(works))
        assertNull(works.getValue(EngineType.AGE).first().chineseTitle)
        assertEquals("https://vndb.org/v1", works.getValue(EngineType.AGE).first().vndbUrl)
    }

    @Test
    fun unusableDocumentsAreRejected() {
        assertNull(parseTestedWorks(root(""""AGE":{"works":[${work("v1")}]}""", version = 2)))
        assertNull(parseTestedWorks(root("")))
        // 只写了最低版本、没有有效作品的引擎不能让整份名单算作有效
        assertNull(parseTestedWorks(root(""""AGE":{"minAppVersion":"9.0"},"YURIS":{"works":[7]}"""), "1.0"))
        assertNull(parseTestedWorks(JSONObject("{}")))
    }

    /** 每次刷新按地址给出应答，并记录发布过的名单。 */
    private inner class Harness(cacheText: String? = null) {
        val cache = File(folder.root, "tested-works.json").apply { cacheText?.let(::writeText) }
        var time = 0L
        val answers = mutableMapOf<String, HttpJsonResult>()
        val requested = mutableListOf<String>()
        val published = mutableListOf<List<String>?>()
        val store = TestedWorkStore(
            cache = cache,
            readBundled = { list("v1").toString() },
            urls = listOf("main", "mirror"),
            publish = { published += ids(it) },
            request = { url -> requested += url; answers[url] ?: HttpJsonResult(0, null) },
            now = { time },
        )

        fun refresh() = runBlocking { store.refresh() }
    }

    @Test
    fun offlineUsesTheCacheThenTheBundledSnapshot() {
        Harness().run { refresh(); assertEquals(listOf(listOf("v1")), published) }
        Harness("broken").run { refresh(); assertEquals(listOf(listOf("v1")), published) }
        Harness(list("v2").toString()).run { refresh(); assertEquals(listOf(listOf("v2")), published) }
    }

    @Test
    fun newRemoteListIsPublishedAndSurvivesRestart() {
        Harness().run {
            answers["main"] = HttpJsonResult(200, list("v1", "v2"))
            refresh()
            assertEquals(listOf("main"), requested)
            assertEquals(listOf(listOf("v1"), listOf("v1", "v2")), published)
            assertFalse(File(cache.path + ".tmp").exists())
        }
        Harness().run { refresh(); assertEquals(listOf(listOf("v1", "v2")), published) }
    }

    @Test
    fun unchangedRemoteListIsPublishedAndSavedOnlyOnce() {
        Harness().run {
            answers["main"] = HttpJsonResult(200, list("v1"))
            refresh()
            assertEquals(listOf(listOf("v1")), published)
            cache.delete()
            time = 5 * 60_000L
            refresh()
            assertEquals(2, requested.size)
            assertFalse(cache.exists())
        }
    }

    @Test
    fun enginesThisVersionSkipsAreStillCachedForAfterAnUpgrade() {
        Harness().run {
            answers["main"] = HttpJsonResult(200, root(""""AGE":{"works":[${work("v1")}]},"FUTURE":{"works":[${work("v9")}]}"""))
            refresh()
            assertEquals(listOf(listOf("v1")), published)
            assertTrue(cache.readText().contains("FUTURE"))
        }
    }

    @Test
    fun enginesNeedingANewerAppAreListedAsEmptyUntilThatVersion() {
        val json = root(""""CATSYSTEM2":{"minAppVersion":"1.90","works":[${work("v1")}]}""")
        assertEquals(emptyList<TestedWork>(), parseTestedWorks(json, "1.89")!!.getValue(EngineType.CATSYSTEM2))
        listOf("1.90", "1.90.1", "2.0").forEach {
            assertEquals(it, 1, parseTestedWorks(json, it)!!.getValue(EngineType.CATSYSTEM2).size)
        }
    }

    @Test
    fun mirrorIsUsedWhenTheMainAddressFailsOrIsUnusable() {
        Harness().run {
            answers["main"] = HttpJsonResult(200, root("", version = 2))
            answers["mirror"] = HttpJsonResult(200, list("v3"))
            refresh()
            assertEquals(listOf("main", "mirror"), requested)
            assertEquals(listOf("v3"), published.last())
        }
    }

    @Test
    fun requestsAreSpacedAndFailuresRetrySooner() {
        Harness().run {
            refresh()
            time = 59_999
            refresh()
            assertEquals(2, requested.size)
            time = 60_000
            answers["main"] = HttpJsonResult(200, list("v2"))
            refresh()
            assertEquals(3, requested.size)
            time += 5 * 60_000 - 1
            refresh()
            assertEquals(3, requested.size)
            time += 1
            answers.clear()
            refresh()
            assertTrue(requested.size > 3)
            // 刷新失败不清掉已有名单
            assertEquals(listOf("v2"), published.last())
        }
    }
}
