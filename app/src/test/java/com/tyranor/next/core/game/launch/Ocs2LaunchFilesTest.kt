package com.tyranor.next.core.game.launch

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Ocs2LaunchFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val token = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun configUsesFrozenFieldOrderAndArgumentSequence() {
        val text = Ocs2LaunchFiles.buildLaunchConfigText(
            token = token,
            gameDir = "/games/甜蜜女友2",
            rootUri = "content://tree/game/primary%3ACS2",
            settingsDir = "/files/ocs2/games/0011223344556677/fes-settings",
            saveDir = "/files/ocs2/games/0011223344556677/fes-saves",
            ownSaveDir = "/files/ocs2/games/0011223344556677/own-saves",
        )
        assertNotNull(text)
        assertEquals(
            listOf(
                "token=$token",
                "game_dir=/games/甜蜜女友2",
                "root_uri=content://tree/game/primary%3ACS2",
                "settings_dir=/files/ocs2/games/0011223344556677/fes-settings",
                "save_dir=/files/ocs2/games/0011223344556677/fes-saves",
                "own_save_dir=/files/ocs2/games/0011223344556677/own-saves",
                "arg=--game-dir",
                "arg=/games/甜蜜女友2",
                "arg=--fes-boot",
                "arg=--fes-settings-dir",
                "arg=/files/ocs2/games/0011223344556677/fes-settings",
                "arg=--fes-save-dir",
                "arg=/files/ocs2/games/0011223344556677/fes-saves",
                "arg=--own-save-dir",
                "arg=/files/ocs2/games/0011223344556677/own-saves",
            ),
            text!!.lines().filter { it.isNotEmpty() },
        )
        assertTrue(text.endsWith("\n"))
        assertTrue(text.toByteArray(StandardCharsets.UTF_8).size <= 4096)
    }

    @Test
    fun configRejectsInvalidTokenControlCharactersAndOversizedPayload() {
        fun build(
            token: String = this@Ocs2LaunchFilesTest.token,
            gameDir: String = "/games/game",
            rootUri: String = "content://tree/game",
            settingsDir: String = "/files/settings",
            saveDir: String = "/files/saves",
            ownSaveDir: String = "/files/own",
        ) = Ocs2LaunchFiles.buildLaunchConfigText(
            token, gameDir, rootUri, settingsDir, saveDir, ownSaveDir,
        )

        assertNull(build(token = "not-canonical"))
        assertNull(build(token = "123E4567-E89B-12D3-A456-426614174000"))
        assertNull(build(token = ""))
        for (bad in listOf("line\nbreak", "tab\tvalue", "nul\u0000value", "cr\rvalue")) {
            assertNull("game dir $bad", build(gameDir = bad))
            assertNull("root $bad", build(rootUri = bad))
            assertNull("settings $bad", build(settingsDir = bad))
            assertNull("save $bad", build(saveDir = bad))
            assertNull("own $bad", build(ownSaveDir = bad))
        }
        assertNull(build(gameDir = ""))
        assertNull(build(rootUri = ""))
        assertNull(build(ownSaveDir = ""))
        // 超过 4096 字节上限（多字节路径同样按 UTF-8 字节计数）。
        assertNull(build(gameDir = "/" + "游戏".repeat(700)))
    }

    @Test
    fun hashIsStableAndPathSafe() {
        val first = Ocs2LaunchFiles.gameHash("content://games/example")
        val second = Ocs2LaunchFiles.gameHash("content://games/example")
        val other = Ocs2LaunchFiles.gameHash("content://games/other")
        assertEquals(first, second)
        assertNotEquals(first, other)
        assertTrue(first.matches(Regex("[0-9a-f]{16}")))
    }

    @Test
    fun writeCreatesPrivateDirectoriesConfigAndCleansOldHostError() {
        val filesDir = temporary.newFolder("files")
        val gameDir = temporary.newFolder("game")
        val marker = File(gameDir, "marker.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val before = gameDir.listFiles()!!.map { it.name to it.length() }.toSet()
        val oldError = Ocs2LaunchFiles.launchError(filesDir).apply {
            parentFile?.mkdirs()
            writeText("code=preflight\ntoken=old\nreported=1\n")
        }

        val writtenToken = Ocs2LaunchFiles.write(
            filesDir = filesDir,
            gameIdentity = "content://games/cs2",
            gameDirectory = gameDir,
            rootUri = "content://games/cs2",
        )
        assertNotNull(writtenToken)
        assertTrue(Ocs2LaunchFiles.isCanonicalUuid(writtenToken!!))
        val dirs = Ocs2LaunchFiles.gameDirs(filesDir, "content://games/cs2")
        assertEquals(File(File(filesDir, "ocs2/games"), Ocs2LaunchFiles.gameHash("content://games/cs2")), dirs.data)
        assertTrue(dirs.fesSettings.isDirectory)
        assertTrue(dirs.fesSaves.isDirectory)
        assertTrue(dirs.ownSaves.isDirectory)

        val config = Ocs2LaunchFiles.launchConfig(filesDir)
        assertTrue(config.isFile)
        val text = config.readText(StandardCharsets.UTF_8)
        val lines = text.lines().filter { it.isNotEmpty() }
        val canonicalGameDir = gameDir.canonicalFile
        val canonicalDirs = Ocs2LaunchFiles.gameDirs(filesDir.canonicalFile, "content://games/cs2")
        assertEquals("token=$writtenToken", lines[0])
        assertEquals("game_dir=${canonicalGameDir.path}", lines[1])
        assertEquals("root_uri=content://games/cs2", lines[2])
        assertEquals("settings_dir=${canonicalDirs.fesSettings.path}", lines[3])
        assertEquals("save_dir=${canonicalDirs.fesSaves.path}", lines[4])
        assertEquals("own_save_dir=${canonicalDirs.ownSaves.path}", lines[5])
        assertEquals(
            listOf(
                "--game-dir", canonicalGameDir.path,
                "--fes-boot",
                "--fes-settings-dir", canonicalDirs.fesSettings.path,
                "--fes-save-dir", canonicalDirs.fesSaves.path,
                "--own-save-dir", canonicalDirs.ownSaves.path,
            ),
            lines.drop(6).map { it.removePrefix("arg=") },
        )
        assertFalse(oldError.exists())
        assertTrue(config.length() <= 4096)
        assertEquals(byteArrayOf(1, 2, 3).toList(), marker.readBytes().toList())
        assertEquals(before, gameDir.listFiles()!!.map { it.name to it.length() }.toSet())
        assertTrue(
            "temporary files must be cleaned up",
            Ocs2LaunchFiles.runtimeDir(filesDir).listFiles().orEmpty().none { it.name.endsWith(".tmp") },
        )
    }

    @Test
    fun writeGeneratesDistinctTokensAndRejectsInvalidGameDirectory() {
        val filesDir = temporary.newFolder("files")
        val gameDir = temporary.newFolder("game")
        val first = Ocs2LaunchFiles.write(filesDir, "game-a", gameDir, "content://a")
        val second = Ocs2LaunchFiles.write(filesDir, "game-b", gameDir, "content://b")
        assertNotNull(first)
        assertNotNull(second)
        assertNotEquals(first, second)
        assertTrue(Ocs2LaunchFiles.isCanonicalUuid(first!!))
        assertTrue(Ocs2LaunchFiles.isCanonicalUuid(second!!))

        val regularFile = temporary.newFile("not-a-directory")
        assertNull(Ocs2LaunchFiles.write(filesDir, "bad", regularFile, "content://bad"))
        assertNull(Ocs2LaunchFiles.write(filesDir, "missing", File(filesDir, "missing"), "content://missing"))
    }

    @Test
    fun failedWriteKeepsPreviousConfigAndOldError() {
        val filesDir = temporary.newFolder("files")
        val gameDir = temporary.newFolder("game")
        val token = Ocs2LaunchFiles.write(filesDir, "game", gameDir, "content://game")
        assertNotNull(token)
        val config = Ocs2LaunchFiles.launchConfig(filesDir)
        val previous = config.readBytes()
        val error = Ocs2LaunchFiles.launchError(filesDir).apply { writeText("code=library\n") }

        val fixedToken = UUID.randomUUID().toString()
        val rejected = Ocs2LaunchFiles.writeWithToken(
            filesDir = filesDir,
            gameIdentity = "game",
            gameDirectory = gameDir,
            rootUri = "bad\nuri",
            token = fixedToken,
        )
        assertFalse(rejected)
        assertEquals(previous.toList(), config.readBytes().toList())
        assertTrue(error.exists())
        assertTrue(Ocs2LaunchFiles.runtimeDir(filesDir).listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }
}
