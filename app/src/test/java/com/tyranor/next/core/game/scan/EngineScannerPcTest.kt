package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.runtime.RuntimeModuleSnapshot
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EngineScannerPcTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun scan(dir: File): EngineScanner.Detection = with(EngineScanner) {
        detectEngine(dir).withPcFallback(dir.name, dir.listFiles()!!)
    }

    @Test
    fun onlyImmediateExecutableFilesQualifyAndNamesPreserveCase() {
        val dir = temporary.newFolder("Story")
        dir.resolve("Other.exe").mkdir()
        dir.resolve("Other.exe/Nested.exe").writeText("nested")
        dir.resolve("Story.exe.bak").writeText("backup")
        assertEquals(EngineType.UNKNOWN, scan(dir).engine)
        dir.resolve("Story.EXE").writeText("game")
        val result = scan(dir)
        assertEquals(EngineType.PC, result.engine)
        assertEquals("Story.EXE", result.launchTarget)
    }

    @Test
    fun specializedEnginesAndIndividualFileGamesTakePriority() {
        val dir = temporary.newFolder("Mixed")
        dir.resolve("Story.exe").writeText("game")
        for (name in listOf("disc.cso", "flash.swf", "console.nsp")) {
            val rom = dir.resolve(name)
            rom.writeText("rom")
            assertEquals(EngineType.UNKNOWN, scan(dir).engine)
            assertTrue(rom.delete())
        }
        dir.resolve("data.xp3").writeText("xp3")
        assertEquals(EngineType.KIRIKIRI, scan(dir).engine)
        val module = EngineScanner.Detection(EngineType.RUNTIME_MODULE, 100, "DIR")
        assertEquals(module, with(EngineScanner) { module.withPcFallback(dir.name, dir.listFiles()!!) })
    }

    private val pc = ScanGame("Story", "/games/Story", EngineType.PC, "Story.exe")

    @Test
    fun scannedPcDoesNotHideChildGamesOrPersistAfterRemoval() {
        assertTrue(EngineScanner.incrementalPruneUris(listOf(pc)).isEmpty())
        assertTrue(EngineScanner.mergeScannedWithManual(listOf(pc), emptyList()).isEmpty())
    }

    @Test
    fun legacyTreeRecordKeepsSelectionAndIdentityAcrossRepeatedScans() {
        val old = pc.copy(
            uri = "content://storage/tree/Story", launchTarget = "DIR", launchFile = "Manual.exe",
            titles = GameTitles(legacy = pc.title),
        )
        assertFalse(old.isScannedPc)
        assertEquals(old, GameTitleMigration.restoreOriginal(old, "New directory name"))
        val current = pc.copy(uri = "content://storage/tree/games/document/Story")
        var saved = old
        repeat(2) {
            saved = EngineScanner.mergeRescanResults(
                listOf(saved), listOf(current), RuntimeModuleSnapshot(emptyList()), emptySet(),
            ) { pc.uri }.single()
            assertTrue(saved.isScannedPc)
            assertEquals(old.uri, saved.uri)
            assertEquals(old.launchFile, saved.launchFile)
            assertEquals(current.launchTarget, saved.launchTarget)
        }
    }

    @Test
    fun specializedEngineMatchingLegacyTreeViaDocumentUriDropsPcSelection() {
        val old = pc.copy(uri = "content://storage/tree/Story", launchTarget = "DIR", launchFile = "old.exe")
        val cs2 = pc.copy(
            uri = "content://storage/tree/games/document/Story",
            engine = EngineType.CATSYSTEM2, launchTarget = "DIR",
        )
        val merged = EngineScanner.mergeRescanResults(
            listOf(old), listOf(cs2), RuntimeModuleSnapshot(emptyList()), emptySet(),
        ) { pc.uri }.single()
        assertEquals(EngineType.CATSYSTEM2, merged.engine)
        assertEquals(null, merged.launchFile)
    }

    @Test
    fun pcDoesNotInheritAnotherEngineEntryOrReplaceProtectedBindings() {
        val kr = pc.copy(engine = EngineType.KIRIKIRI, launchFile = "main.xp3")
        assertFalse(kr.isScannedPc)
        assertEquals(null, EngineScanner.mergeScannedGame(pc, kr, emptySet(), true).launchFile)
        val n2 = pc.copy(engine = EngineType.N2SYSTEM, launchTarget = "DIR")
        val bound = n2.copy(engine = EngineType.UNKNOWN, runtimeModulePackage = "com.tyranor.runtime.example")
        for (game in listOf(n2, bound)) {
            assertEquals(game, EngineScanner.mergeScannedGame(pc, game, emptySet(), true))
        }
    }
}
