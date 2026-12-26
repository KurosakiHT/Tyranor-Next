package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestedWorkCatalogTest {
    private val records = EngineType.entries.mapNotNull { engine ->
        TestedWorkCatalog.recordOf(engine)?.let { engine to it }
    }

    @Test
    fun onlyExternalEnginesHaveRecordsAndNoneIsEmpty() {
        assertTrue(records.isNotEmpty())
        records.forEach { (engine, record) ->
            assertNotNull(engine.name, ExternalEngineModuleRegistry.moduleForEngine(engine))
            assertTrue(engine.name, record.works.isNotEmpty())
        }
    }

    @Test
    fun everySourceIsPinnedToACommit() {
        val pinned = Regex("^https://github\\.com/SIRENA-Core/Tyranor-Next-[A-Za-z0-9-]+/blob/[0-9a-f]{40}/.+\\.md$")
        records.forEach { (_, record) -> assertTrue(record.sourceUrl, pinned.matches(record.sourceUrl)) }
    }

    @Test
    fun everyWorkHasAPlausibleYearAndItsOwnVndbEntry() {
        val works = records.flatMap { it.second.works }
        works.forEach { work ->
            assertTrue(work.title, work.releaseYear in 1990..2026)
            assertTrue(work.title, Regex("[vr][0-9]+").matches(work.vndbId))
            assertEquals(work.title, work.issues.size, work.issues.distinct().size)
        }
        assertEquals(works.size, works.map { it.vndbId }.distinct().size)
    }

    @Test
    fun worksAreListedByReleaseYear() {
        records.forEach { (engine, record) ->
            val years = record.works.map { it.releaseYear }
            assertEquals(engine.name, years.sorted(), years)
        }
    }

    @Test
    fun enginesWithoutHostTestsHaveNoRecord() {
        assertNull(TestedWorkCatalog.recordOf(EngineType.YURIS))
        assertNull(TestedWorkCatalog.recordOf(EngineType.RENPY))
        assertNull(TestedWorkCatalog.recordOf(EngineType.CATSYSTEM2))
    }

    @Test
    fun qlieWorksAreMarkedAsCoreOnlyAndUntestedOnesAreLeftOut() {
        val works = TestedWorkCatalog.recordOf(EngineType.QLIE)!!.works
        assertTrue(works.all { TestedIssue.EngineCoreOnly in it.issues })
        assertTrue(works.none { it.title.startsWith("ワルキューレロマンツェ") })
        assertEquals(18, works.size)
    }
}
