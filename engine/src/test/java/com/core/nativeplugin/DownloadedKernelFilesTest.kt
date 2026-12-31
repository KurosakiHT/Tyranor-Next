package com.core.nativeplugin

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedKernelFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = temporary.root
    }

    private val release = "native-arm64-abc1234-1"

    private fun installPair() {
        val source = temporary.newFile().apply { writeText("pair") }
        val sha = requireNotNull(Ocs2KernelStore.sha256Hex(source))
        Ocs2KernelStore.installDownloaded(context, release, sha, sha, source, source)
    }

    private fun installKr3() {
        val source = temporary.newFile().apply { writeText("kr3") }
        val sha = requireNotNull(KrkrWgpu3KernelStore.sha256Hex(source))
        KrkrWgpu3KernelStore.installDownloaded(context, release, sha, source)
    }

    @Test
    fun cleanupHandlesLegacyAndPartialSlotsButPreservesActiveAndUnrelatedFiles() {
        installPair()
        installKr3()
        val engine = Ocs2KernelStore.engineLibraryFile(context)
        val cxx = Ocs2KernelStore.cxxLibraryFile(context)
        val kr3 = KrkrWgpu3KernelStore.libraryFile(context)
        val bundled = File(temporary.root, "engine_runtime/ocs2/${engine.name}")
        check(bundled.parentFile!!.mkdirs())
        bundled.writeText("bundled")
        val other = File(engine.parentFile, "other.so").apply { writeText("unrelated") }
        val staging = File(engine.parentFile, "kernel.123.tmp").apply { writeText("install") }
        check(File(engine.parentFile, "active").delete())
        check(cxx.delete())
        NativeRuntimePack.cleanupInactiveKernels(context)
        assertFalse(engine.exists())
        assertFalse(File(engine.parentFile, "kernel.properties").exists())
        assertNotNull(KrkrWgpu3KernelStore.active(context))
        check(File(kr3.parentFile, "active").delete())
        NativeRuntimePack.cleanupInactiveKernels(context)
        NativeRuntimePack.cleanupInactiveKernels(context)
        assertFalse(kr3.exists())
        assertFalse(File(kr3.parentFile, "kernel.properties").exists())
        assertEquals("bundled", bundled.readText())
        assertEquals("unrelated", other.readText())
        assertEquals("install", staging.readText())
    }

    @Test
    fun localRestoreOnlyRemovesPrivateCopy() {
        val source = temporary.newFile().apply { writeText("local") }
        KrkrWgpu3KernelStore.installLocal(context, source.name, source)
        NativeRuntimePack.cleanupInactiveKernels(context)
        assertTrue(KrkrWgpu3KernelStore.active(context)!!.local)
        assertTrue(KrkrWgpu3KernelStore.useBundled(context))
        assertFalse(KrkrWgpu3KernelStore.libraryFile(context).exists())
        assertEquals("local", source.readText())
    }

    @Test
    fun kr3SelectionProtectsFileBeforeLoadAndUntilHostExit() {
        installKr3()
        val library = KrkrWgpu3KernelStore.libraryFile(context)
        try {
            assertEquals(
                library.absolutePath,
                NativeRuntimePack.libraryPath(context, NativeRuntimePack.PACK_KRKRWGPU3, library.name),
            )
            assertTrue(KrkrWgpu3KernelStore.useBundled(context))
            assertNull(KrkrWgpu3KernelStore.active(context))
            NativeRuntimePack.cleanupInactiveKernels(context)
            assertThrows(KernelInUseException::class.java) { installKr3() }
            assertEquals("kr3", library.readText())
        } finally {
            KrkrWgpu3KernelStore.files.releaseHost(context)
        }
        assertFalse(library.exists())
        installKr3()
        assertNotNull(KrkrWgpu3KernelStore.active(context))
    }

    @Test
    fun restoreWhileRunningKeepsPairAndReactivationCancelsCleanup() {
        installPair()
        val kernel = requireNotNull(Ocs2KernelStore.active(context))
        try {
            NativeRuntimePack.withOcs2Libraries(context) { assertNotNull(it) }
            assertTrue(Ocs2KernelStore.useBundled(context))
            assertNull(Ocs2KernelStore.active(context))
            NativeRuntimePack.cleanupInactiveKernels(context)
            assertTrue(Ocs2KernelStore.isIntact(context, kernel))
            assertThrows(KernelInUseException::class.java) { installPair() }
            assertFalse(Ocs2KernelStore.activate(context, release, kernel.engineSha256, "0".repeat(64)))
            assertTrue(Ocs2KernelStore.activate(context, release, kernel.engineSha256, kernel.cxxSha256))
        } finally {
            Ocs2KernelStore.files.releaseHost(context)
        }
        NativeRuntimePack.cleanupInactiveKernels(context)
        assertEquals(kernel, Ocs2KernelStore.verifiedActive(context))
    }

    @Test
    fun occupiedSlotIsRetriedAfterLockDisappears() {
        installPair()
        RandomAccessFile(File(temporary.root, "ocs2-in-use.lock"), "rw").use { file ->
            file.channel.lock().use {
                assertTrue(Ocs2KernelStore.useBundled(context))
                NativeRuntimePack.cleanupInactiveKernels(context)
                assertNotNull(Ocs2KernelStore.installed(context))
            }
        }
        NativeRuntimePack.cleanupInactiveKernels(context)
        assertFalse(Ocs2KernelStore.engineLibraryFile(context).exists())
        assertFalse(Ocs2KernelStore.cxxLibraryFile(context).exists())
    }

    @Test
    fun cleanupNeverTraversesLinkedDownloadDirectory() {
        val target = temporary.newFolder("unrelated")
        val library = KrkrWgpu3KernelStore.libraryFile(context)
        val original = File(target, library.name).apply { writeText("untouched") }
        val slot = requireNotNull(library.parentFile)
        check(slot.parentFile!!.mkdirs())
        Files.createSymbolicLink(slot.toPath(), target.toPath())
        NativeRuntimePack.cleanupInactiveKernels(context)
        assertEquals("untouched", original.readText())
    }
}
