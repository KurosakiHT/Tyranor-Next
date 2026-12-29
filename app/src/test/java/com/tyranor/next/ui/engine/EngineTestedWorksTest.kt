package com.tyranor.next.ui.engine

import com.tyranor.next.core.engine.external.TestedWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTestedWorksTest {
    private val yuno = TestedWork("この世の果てで恋を唄う少女YU-NO", "YU-NO", "在世界尽头咏唱恋曲的少女YU-NO", 1996, "elf", "v1377")
    private val shuusaku = TestedWork("臭作", "Shuusaku", null, 1998, "elf", "v1130")
    private val works = listOf(yuno, shuusaku)
    private val link = "https://vndb.org/r?f=fwAGE-"

    @Test
    fun externalEnginesOfferTestedWorksWhenEitherListExists() {
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = link, works = works))
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = link, works = null))
        // 没有 VNDB 名单、但有实测数据的外置引擎也要能看到
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = null, works = works))
        assertFalse(offersTestedWorks(isExternal = true, gameListUrl = null, works = null))
    }

    @Test
    fun enginesNeedingANewerAppKeepOnlyTheVndbList() {
        assertFalse(offersTestedWorks(isExternal = true, gameListUrl = link, works = emptyList()))
    }

    @Test
    fun builtInEnginesOfferTestedWorksOnlyWhenRecorded() {
        assertTrue(offersTestedWorks(isExternal = false, gameListUrl = link, works = works))
        assertFalse(offersTestedWorks(isExternal = false, gameListUrl = link, works = null))
    }

    @Test
    fun titleFollowsTheInterfaceLanguageAndFallsBackToTheOriginal() {
        assertEquals(yuno.chineseTitle, testedWorkTitle(yuno, "zh"))
        assertEquals(shuusaku.title, testedWorkTitle(shuusaku, "zh"))
        assertEquals(yuno.title, testedWorkTitle(yuno, "ja"))
        assertEquals("YU-NO", testedWorkTitle(yuno, "en"))
    }
}
