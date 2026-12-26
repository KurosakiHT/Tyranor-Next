package com.tyranor.next.ui.engine

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.TestedWorkCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTestedWorksTest {
    private val record = TestedWorkCatalog.recordOf(EngineType.AI5WIN)!!
    private val link = "https://vndb.org/r?f=fwAGE-"

    @Test
    fun externalEnginesOfferTestedWorksWhenEitherListExists() {
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = link, record = record))
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = link, record = null))
        // 没有 VNDB 名单、但有实测数据的外置引擎也要能看到
        assertTrue(offersTestedWorks(isExternal = true, gameListUrl = null, record = record))
        assertFalse(offersTestedWorks(isExternal = true, gameListUrl = null, record = null))
    }

    @Test
    fun builtInEnginesKeepOnlyTheVndbList() {
        assertFalse(offersTestedWorks(isExternal = false, gameListUrl = link, record = null))
    }

    @Test
    fun titleFollowsTheInterfaceLanguageAndFallsBackToTheOriginal() {
        val (yuno, shuusaku) = record.works
        assertEquals(yuno.chineseTitle, testedWorkTitle(yuno, "zh"))
        assertEquals(shuusaku.title, testedWorkTitle(shuusaku, "zh"))
        assertEquals(yuno.title, testedWorkTitle(yuno, "ja"))
        assertEquals("YU-NO", testedWorkTitle(yuno, "en"))
    }

    @Test
    fun sourceLabelNamesTheRepositoryAndFile() {
        assertEquals("Tyranor-Next-AI5WIN / CHANGELOG.md", sourceLabel(record.sourceUrl))
    }
}
