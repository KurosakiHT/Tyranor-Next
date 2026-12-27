package com.tyranor.next.ui.engine

import com.tyranor.next.R
import com.tyranor.next.core.engine.external.EngineListing
import com.tyranor.next.core.engine.external.TestedWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTestedWorksTest {
    private val yuno = TestedWork("この世の果てで恋を唄う少女YU-NO", "YU-NO", "在世界尽头咏唱恋曲的少女YU-NO", 1996, "elf", "v1377")
    private val shuusaku = TestedWork("臭作", "Shuusaku", null, 1998, "elf", "v1130")
    private val works = listOf(yuno, shuusaku)
    private val link = "https://vndb.org/r?f=fwAGE-"

    private fun listing(
        id: String = "AI5WIN",
        works: List<TestedWork> = this.works,
        fullySupported: Boolean = false,
        name: String? = null,
        category: String? = null,
    ) = EngineListing(id, name, category, null, fullySupported, works)

    @Test
    fun recordedWorksAreOfferedForEveryEngine() {
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = link, listing = listing()))
        // 没有 VNDB 名单、但有实测数据的引擎也要能看到
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = null, listing = listing()))
        assertTrue(offersTestedWorks(isExternal = false, gameListUrl = link, listing = listing()))
    }

    @Test
    fun withoutRecordsOnlyExternalEnginesWithAVndbListOfferTheEmptyPage() {
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = link, listing = null))
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = link, listing = listing(works = emptyList())))
        assertFalse(offersTestedWorks(isExternal = true, gameListUrl = null, listing = null))
        assertFalse(offersTestedWorks(isExternal = false, gameListUrl = link, listing = null))
    }

    @Test
    fun fullySupportedEnginesHideTestedWorksAndSayAllAreSupported() {
        val full = listing(fullySupported = true)
        assertFalse(offersTestedWorks(isExternal = true, gameListUrl = link, listing = full))
        assertEquals(R.string.engine_game_list_supported, gameListSummaryRes(true, false, full))
        assertEquals(R.string.engine_game_list_unverified, gameListSummaryRes(true, true, listing()))
        assertNull(gameListSummaryRes(true, false, null))
    }

    @Test
    fun enginesNotIntegratedNeverClaimToBeSupported() {
        assertEquals(
            R.string.engine_game_list_not_integrated,
            gameListSummaryRes(false, false, listing(fullySupported = true)),
        )
    }

    @Test
    fun onlyUnknownEnginesWithNewNamesGetTheirOwnRow() {
        val listings = listOf(
            listing(),
            listing(id = "NEW_B", name = "Beta", category = "RPGM"),
            listing(id = "NEW_A", name = "Alpha", category = "?"),
            listing(id = "CAT_SYSTEM_2", name = "catsystem2"),
        ).associateBy { it.id }
        val rows = unintegratedEngines(listings, listOf("AI5WIN", "CatSystem2"))
        assertEquals(listOf("NEW_A", "NEW_B"), rows.map { it.id })
        assertEquals(listOf(EngineTab.GAL, EngineTab.RPGM), rows.map { engineTabOf(it) })
        assertTrue(unintegratedEngines(null, emptyList()).isEmpty())
    }

    @Test
    fun titleFollowsTheInterfaceLanguageAndFallsBackToTheOriginal() {
        assertEquals(yuno.chineseTitle, testedWorkTitle(yuno, "zh"))
        assertEquals(shuusaku.title, testedWorkTitle(shuusaku, "zh"))
        assertEquals(yuno.title, testedWorkTitle(yuno, "ja"))
        assertEquals("YU-NO", testedWorkTitle(yuno, "en"))
    }
}
