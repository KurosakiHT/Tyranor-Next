package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** CMVS detection must probe data/pack and data/code without widening the global directory whitelist. */
class EngineScannerCmvsTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun game(name: String): java.io.File {
        val root = temporaryFolder.newFolder(name)
        val pack = root.resolve("data/pack")
        pack.mkdirs()
        pack.resolve("script.cpz").writeBytes(byteArrayOf(1, 2, 3))
        return root
    }

    private fun looseGame(header: String): java.io.File {
        val root = temporaryFolder.newFolder()
        val code = root.resolve("data/code").apply { check(mkdirs()) }
        code.resolve("start.ps3").writeText(header)
        code.resolve("main.ps3").writeText("fixture")
        return root
    }

    @Test
    fun detectsLooseCmvsWithShaderArchive() {
        val root = looseGame("PS2A")
        val pack = root.resolve("data/pack").apply { check(mkdirs()) }
        pack.resolve("ps.cpz").writeText("shaders")

        val detection = EngineScanner.detectEngine(root)

        assertEquals(EngineType.CMVS, detection.engine)
        assertEquals(96, detection.confidence)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, detection.launchTarget)
    }

    @Test
    fun detectsLooseCmvsWithoutMatchingHeaderOrPackDirectory() {
        val detection = EngineScanner.detectEngine(looseGame("PSS0"))

        assertEquals(EngineType.CMVS, detection.engine)
        assertEquals(92, detection.confidence)
    }

    @Test
    fun competingStartsAllowOnlyExecutableFallback() {
        val root = game("competing")
        root.resolve("data/pack/start.pss").writeText("PSS0")
        val code = root.resolve("data/code").apply { check(mkdirs()) }
        code.resolve("start.ps3").writeText("PS2A")
        code.resolve("main.ps3").writeText("fixture")
        assertNotEquals(EngineType.CMVS, EngineScanner.detectEngine(root).engine)

        root.resolve("cmvs.exe").writeText("fixture")
        val detection = EngineScanner.detectEngine(root)
        assertEquals(EngineType.CMVS, detection.engine)
        assertEquals(82, detection.confidence)
    }

    @Test
    fun looseStartRequiresExactMainScriptFile() {
        val root = looseGame("PS2A")
        val main = root.resolve("data/code/main.ps3")
        check(main.delete())
        assertNotEquals(EngineType.CMVS, EngineScanner.detectEngine(root).engine)
        check(main.mkdir())
        assertNotEquals(EngineType.CMVS, EngineScanner.detectEngine(root).engine)
        check(main.delete())
        root.resolve("data/code/Main.ps3").writeText("fixture")
        assertNotEquals(EngineType.CMVS, EngineScanner.detectEngine(root).engine)
    }

    @Test
    fun rejectsDuplicateLooseStartDocuments() {
        val detection = EngineScanner.detectEngine(
            children = listOf("data"),
            nameOf = { it },
            isDirectory = { it == "data" || it == "code" },
            childrenOf = {
                when (it) {
                    "data" -> listOf("code")
                    "code" -> listOf("start.ps3", "start.ps3", "main.ps3")
                    else -> emptyList()
                }
            },
        )
        assertNotEquals(EngineType.CMVS, detection.engine)
    }

    @Test
    fun shaderArchiveCannotReplaceScriptArchive() {
        val root = temporaryFolder.newFolder()
        val pack = root.resolve("data/pack").apply { check(mkdirs()) }
        pack.resolve("ps.cpz").writeText("shaders")
        assertNotEquals(EngineType.CMVS, EngineScanner.detectEngine(root).engine)
        pack.resolve("start.ps3").writeText("PS2A")
        assertNotEquals(EngineType.CMVS, EngineScanner.detectEngine(root).engine)
    }

    @Test
    fun detectsStrongCmvsFromPs3Header() {
        val root = game("Realive")
        root.resolve("data/pack/start.ps3").writeBytes(byteArrayOf(0x50, 0x53, 0x32, 0x41, 0, 0, 0))

        val detection = EngineScanner.detectEngine(root)

        assertEquals(EngineType.CMVS, detection.engine)
        assertEquals(96, detection.confidence)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, detection.launchTarget)
    }

    @Test
    fun detectsMediumCmvsWithoutReadingHeader() {
        val root = game("Realive PS2")
        root.resolve("data/pack/start.ps2").writeText("not-a-header")

        val detection = EngineScanner.detectEngine(root)

        assertEquals(EngineType.CMVS, detection.engine)
        assertEquals(92, detection.confidence)
    }

    @Test
    fun detectsCvnsFromPss0StartupScript() {
        val root = game("CVNS")
        root.resolve("data/pack/start.pss").writeText("PSS0")

        val detection = EngineScanner.detectEngine(root)

        assertEquals(EngineType.CMVS, detection.engine)
        assertEquals(96, detection.confidence)
        assertEquals(EngineScanner.LAUNCH_TARGET_GAME_DIR, detection.launchTarget)
    }

    @Test
    fun detectsWeakCmvsFromRootExecutable() {
        val root = temporaryFolder.newFolder("CMVS exe only")
        root.resolve("cmvs64.exe").writeText("fake")

        val detection = EngineScanner.detectEngine(root)

        assertEquals(EngineType.CMVS, detection.engine)
        assertEquals(82, detection.confidence)
    }

    @Test
    fun doesNotDetectCmvsWithoutUniqueStart() {
        val root = game("CMVS broken")
        root.resolve("data/pack/start.ps3").writeBytes(byteArrayOf(0x50, 0x53, 0x32, 0x41))
        root.resolve("data/pack/start.pss").writeText("PSS0")

        assertNotEquals(EngineType.CMVS, EngineScanner.detectEngine(root).engine)
    }
}
