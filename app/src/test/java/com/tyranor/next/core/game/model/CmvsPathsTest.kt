package com.tyranor.next.core.game.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CmvsPathsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun layout(vararg paths: String) = temporaryFolder.newFolder().apply {
        for (path in paths) {
            val file = resolve("data/$path")
            file.parentFile?.mkdirs()
            file.writeText("fixture")
        }
    }

    @Test
    fun distinguishesPackedCmvsAndCvns() {
        for (start in listOf("start.ps2", "start.ps3")) {
            val root = layout("pack/script.cpz", "pack/$start")
            assertEquals(CmvsPaths.Layout.PACKED_CMVS, CmvsPaths.resolveLayout(root))
        }
        val cvns = layout("pack/script.cpz", "pack/start.pss")
        assertEquals(CmvsPaths.Layout.PACKED_CVNS, CmvsPaths.resolveLayout(cvns))
    }

    @Test
    fun looseScriptsDoNotRequireAnArchive() {
        val root = layout("code/start.ps3", "code/main.ps3")
        assertEquals(CmvsPaths.Layout.LOOSE_CMVS, CmvsPaths.resolveLayout(root))
    }

    @Test
    fun rejectsCompetingStartsEvenIfOneLayoutIsIncomplete() {
        val packed = layout("pack/script.cpz", "pack/start.ps3", "pack/start.pss")
        val mixed = layout("pack/script.cpz", "pack/start.ps2", "code/start.ps3")
        val loose = layout("code/start.ps3", "code/main.ps3", "pack/start.pss")
        assertNull(CmvsPaths.resolveLayout(packed))
        assertNull(CmvsPaths.resolveLayout(mixed))
        assertNull(CmvsPaths.resolveLayout(loose))
    }

    @Test
    fun rejectsIncompleteLooseLayoutAndShaderArchiveAlone() {
        assertNull(CmvsPaths.resolveLayout(layout("code/start.ps3", "pack/ps.cpz")))
        assertNull(CmvsPaths.resolveLayout(layout("pack/ps.cpz")))
    }

    @Test
    fun userDirIsStableAndGameScoped() {
        val files = temporaryFolder.newFolder("files")
        val first = CmvsPaths.userDataDir(files, "content://tree/game-a")
        val again = CmvsPaths.userDataDir(files, "content://tree/game-a")
        val other = CmvsPaths.userDataDir(files, "content://tree/game-b")

        assertEquals(first, again)
        assertNotEquals(first, other)
        assertEquals("users", first.parentFile?.name)
    }

    @Test
    fun launchConfigAndFontDirStayUnderFilesDir() {
        val files = temporaryFolder.newFolder("files")
        assertEquals(files, CmvsPaths.launchConfig(files).parentFile)
        assertEquals(files, CmvsPaths.fontDir(files).parentFile)
    }
}
