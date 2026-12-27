package com.tyranor.next.core.engine.external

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

    private fun ids(listings: EngineListings?) = listings?.get("AGE")?.works?.map { it.vndbId }

    @Test
    fun bundledSnapshotParsesWithoutDroppingAnything() {
        val listings = parseEngineListings(JSONObject(bundledText))!!
        val engines = JSONObject(bundledText).getJSONObject("engines")
        assertEquals(engines.keys().asSequence().toSet(), listings.keys)
        listings.forEach { (id, listing) ->
            assertTrue(id, listing.integrated)
            assertEquals(id, engines.getJSONObject(id).getJSONArray("works").length(), listing.works.size)
        }
    }

    @Test
    fun invalidEntriesAreSkippedAndTheRestIsSortedByYear() {
        val listings = parseEngineListings(
            root(
                """"FUTURE_ENGINE":{"works":[${work("v9")}]},"YURIS":{"works":[]},"AGE":{"works":[
                ${work("v3", 2012, ""","note":"x"""")},${work("v1", 2001)},${work("v1", 2002)},
                ${work("https://example.com")},${work("v4", 0)},${work("v5", "null")},{"title":"only"},7]}""",
            ),
        )!!
        assertEquals(setOf("AGE"), listings.keys)
        assertEquals(listOf("v1", "v3"), ids(listings))
        assertNull(listings.getValue("AGE").works.first().chineseTitle)
        assertEquals("https://vndb.org/v1", listings.getValue("AGE").works.first().vndbUrl)
    }

    @Test
    fun enginesTheAppDoesNotKnowNeedANameAndAVndbList() {
        val vndb = "https://vndb.org/r?f=fwNewEngine-"
        val listings = parseEngineListings(
            root(
                """"NEW_ENGINE":{"name":"New Engine","category":"RPGM","vndbListUrl":"$vndb"},
                "NO_NAME":{"vndbListUrl":"$vndb"},"NO_LIST":{"name":"No List"},
                "BAD_LIST":{"name":"Bad List","vndbListUrl":"https://example.com/r?f=fwNewEngine-"},
                "bad id":{"name":"Bad Id","vndbListUrl":"$vndb"}""",
            ),
        )!!
        assertEquals(setOf("NEW_ENGINE"), listings.keys)
        val listing = listings.getValue("NEW_ENGINE")
        assertFalse(listing.integrated)
        assertEquals("New Engine", listing.name)
        assertEquals("RPGM", listing.category)
        assertEquals(vndb, listing.vndbListUrl)
        assertTrue(listing.works.isEmpty())
    }

    @Test
    fun fullySupportedEnginesNeedNoWorks() {
        val listing = parseEngineListings(root(""""CATSYSTEM2":{"fullySupported":true}"""))!!.getValue("CATSYSTEM2")
        assertTrue(listing.fullySupported)
        assertTrue(listing.integrated)
    }

    @Test
    fun unusableDocumentsAreRejected() {
        assertNull(parseEngineListings(root(""""AGE":{"works":[${work("v1")}]}""", version = 2)))
        assertNull(parseEngineListings(root("")))
        assertNull(parseEngineListings(JSONObject("{}")))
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
    fun unchangedRemoteListIsNeitherPublishedNorSavedAgain() {
        Harness().run {
            answers["main"] = HttpJsonResult(200, list("v1"))
            refresh()
            assertEquals(listOf(listOf("v1")), published)
            assertFalse(cache.exists())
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
