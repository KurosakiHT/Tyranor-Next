package com.tyranor.next.core.game.launch

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.EngineScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PcLaunchFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private val game = ScanGame("Demo", "content://test", EngineType.PC, "Demo.EXE")

    @Test
    fun directoryMatchBeatsSizeAndUtilitiesStaySelectableAtTheEnd() {
        val entries = listOf(
            LaunchFileEntry("setup.exe", 500),
            LaunchFileEntry("UnityCrashHandler64.exe", 400),
            LaunchFileEntry("other.exe", 300),
            LaunchFileEntry("Demo Plus.exe", 200),
            LaunchFileEntry("Demo.EXE", 100),
            LaunchFileEntry("demo.bin", 600),
        )
        val auto = LaunchFileCandidates.pcOptions(entries, "Demo", null)
        assertEquals(listOf("Demo.EXE", "Demo Plus.exe", "other.exe", "setup.exe", "UnityCrashHandler64.exe"), auto.names)
        assertNull(auto.current)
        assertEquals("setup.exe", LaunchFileCandidates.pcOptions(entries, "Demo", "setup.exe").current)
    }

    @Test
    fun onlyScannedPcUsesAutomaticOrExplicitRootProgram() {
        val directory = temp.newFolder("Demo")
        File(directory, "Demo.EXE").createNewFile()
        File(directory, "other.exe").createNewFile()
        val manual = game.copy(launchFile = "other.exe")
        assertEquals("Demo.EXE", resolvePcExecutable(directory, game))
        assertEquals("other.exe", resolvePcExecutable(directory, manual))
        assertNull(resolvePcExecutable(directory, manual.copy(launchTarget = EngineScanner.LAUNCH_TARGET_GAME_DIR)))
        assertNull(resolvePcExecutable(directory, manual.copy(engine = EngineType.CATSYSTEM2)))
    }

    @Test
    fun neverLaunchesAnotherProgramWhenTheSelectedFileIsInvalidOrGone() {
        val directory = temp.newFolder("Demo")
        File(directory, "uninstall.exe").createNewFile()
        File(directory, "folder.exe").mkdir()
        val sibling = temp.newFile("outside.exe")
        assertNull(resolvePcExecutable(directory, game))
        for (name in listOf("../outside.exe", "..\\outside.exe", sibling.path, "folder.exe", "missing.exe", "demo.bin")) {
            assertNull(name, resolvePcExecutable(directory, game.copy(launchFile = name)))
        }
    }
}
