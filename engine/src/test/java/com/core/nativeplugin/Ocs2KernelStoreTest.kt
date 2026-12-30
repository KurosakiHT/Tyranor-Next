package com.core.nativeplugin

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Ocs2KernelStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun context(): Context {
        val files = temporary.newFolder("files")
        return object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
    }

    private fun source(name: String, size: Int, seed: Int): File {
        val file = temporary.newFile(name)
        file.writeBytes(ByteArray(size) { ((it + seed) and 0xff).toByte() })
        return file
    }

    private fun writeDownloaded(
        context: Context,
        release: String,
        engine: File,
        cxx: File,
        cancel: () -> Boolean = { false },
    ) {
        val engineSha = Ocs2KernelStore.sha256Hex(engine)!!
        val cxxSha = Ocs2KernelStore.sha256Hex(cxx)!!
        Ocs2KernelStore.installDownloaded(
            context,
            release,
            engineSha,
            cxxSha,
            engine,
            cxx,
            isCancelled = cancel,
        )
    }

    @Test
    fun semanticReleaseSurvivesInstallAndVerification() {
        val context = context()
        writeDownloaded(context, "v1.0.4", source("engine.so", 8192, 1), source("cxx.so", 4096, 2))
        assertEquals("v1.0.4", Ocs2KernelStore.active(context)?.release)
        assertNotNull(Ocs2KernelStore.verifiedActive(context))
    }

    @Test
    fun restoreRemovesBothLibrariesAndMetadata() {
        val context = context()
        val engine = source("engine.so", 8192, 1)
        val cxx = source("cxx.so", 4096, 2)
        writeDownloaded(context, "native-arm64-abc1234-1", engine, cxx)

        val active = Ocs2KernelStore.active(context)
        assertNotNull(active)
        assertEquals("native-arm64-abc1234-1", active!!.release)
        assertTrue(active.active)
        assertEquals(Ocs2KernelStore.sha256Hex(engine), active.engineSha256)
        assertEquals(Ocs2KernelStore.sha256Hex(cxx), active.cxxSha256)
        assertArrayEquals(engine.readBytes(), Ocs2KernelStore.engineLibraryFile(context).readBytes())
        assertArrayEquals(cxx.readBytes(), Ocs2KernelStore.cxxLibraryFile(context).readBytes())
        assertNotNull(Ocs2KernelStore.verifiedActive(context))
        assertEquals(
            "release=native-arm64-abc1234-1\nsha256=${active.engineSha256}\ncxx_sha256=${active.cxxSha256}\n",
            File(File(File(context.filesDir, "engine_runtime"), "ocs2_downloaded"), "kernel.properties").readText(),
        )

        assertTrue(Ocs2KernelStore.useBundled(context))
        assertNull(Ocs2KernelStore.active(context))
        assertFalse(Ocs2KernelStore.hasActiveMarker(context))
        assertNull(Ocs2KernelStore.installed(context))
        assertFalse(Ocs2KernelStore.engineLibraryFile(context).exists())
        assertFalse(Ocs2KernelStore.cxxLibraryFile(context).exists())
        assertFalse(File(context.filesDir, "engine_runtime/ocs2_downloaded/kernel.properties").exists())
        assertFalse(Ocs2KernelStore.activate(context, active.release, active.engineSha256, active.cxxSha256))
    }

    @Test
    fun mismatchDuringInstallRollsBackPreviousActivePair() {
        val context = context()
        val engine1 = source("engine1.so", 4096, 3)
        val cxx1 = source("cxx1.so", 2048, 4)
        writeDownloaded(context, "native-arm64-abc1234-1", engine1, cxx1)
        val directory = File(File(context.filesDir, "engine_runtime"), "ocs2_downloaded")
        val engineBefore = Ocs2KernelStore.engineLibraryFile(context).readBytes()
        val cxxBefore = Ocs2KernelStore.cxxLibraryFile(context).readBytes()
        val metaBefore = File(directory, "kernel.properties").readBytes()

        val engine2 = source("engine2.so", 4096, 5)
        val cxx2 = source("cxx2.so", 2048, 6)
        try {
            Ocs2KernelStore.installDownloaded(
                context,
                "native-arm64-abc1234-2",
                Ocs2KernelStore.sha256Hex(engine2)!!,
                "f".repeat(64),
                engine2,
                cxx2,
            )
            throw AssertionError("expected checksum failure")
        } catch (_: IOException) {
            // expected
        }

        val active = Ocs2KernelStore.active(context)
        assertNotNull(active)
        assertEquals("native-arm64-abc1234-1", active!!.release)
        assertArrayEquals(engineBefore, Ocs2KernelStore.engineLibraryFile(context).readBytes())
        assertArrayEquals(cxxBefore, Ocs2KernelStore.cxxLibraryFile(context).readBytes())
        assertArrayEquals(metaBefore, File(directory, "kernel.properties").readBytes())
        assertTrue(directory.listFiles().orEmpty().none { it.name.contains(".tmp") || it.name.contains(".bak-") })
    }

    @Test
    fun cancellationDuringCopyKeepsPreviousActivePair() {
        val context = context()
        val engine1 = source("engine1.so", 2048, 7)
        val cxx1 = source("cxx1.so", 1024, 8)
        writeDownloaded(context, "native-arm64-abc1234-1", engine1, cxx1)
        val engineBefore = Ocs2KernelStore.engineLibraryFile(context).readBytes()
        val cxxBefore = Ocs2KernelStore.cxxLibraryFile(context).readBytes()

        val engine2 = source("engine2.so", 192 * 1024, 9)
        val cxx2 = source("cxx2.so", 1024, 10)
        var checks = 0
        try {
            Ocs2KernelStore.installDownloaded(
                context,
                "native-arm64-abc1234-2",
                Ocs2KernelStore.sha256Hex(engine2)!!,
                Ocs2KernelStore.sha256Hex(cxx2)!!,
                engine2,
                cxx2,
            ) { ++checks >= 2 }
            throw AssertionError("expected cancellation")
        } catch (_: IOException) {
            // expected
        }
        assertTrue(checks >= 2)
        val active = Ocs2KernelStore.active(context)
        assertNotNull(active)
        assertEquals("native-arm64-abc1234-1", active!!.release)
        assertArrayEquals(engineBefore, Ocs2KernelStore.engineLibraryFile(context).readBytes())
        assertArrayEquals(cxxBefore, Ocs2KernelStore.cxxLibraryFile(context).readBytes())
    }

    @Test
    fun verificationRemovesInvalidActiveMarker() {
        val context = context()
        val directory = File(File(context.filesDir, "engine_runtime"), "ocs2_downloaded").apply { check(mkdirs()) }
        File(directory, "active").writeText("")
        assertTrue(Ocs2KernelStore.hasActiveMarker(context))
        assertNull(Ocs2KernelStore.active(context))
        assertNull(Ocs2KernelStore.verifiedActive(context))
        assertFalse(Ocs2KernelStore.hasActiveMarker(context))
    }

    private fun assertWaiting(task: Future<*>) {
        try {
            task.get(200, TimeUnit.MILLISECONDS)
            throw AssertionError("operation completed while the other side held the runtime lock")
        } catch (_: TimeoutException) {
            // Completion is checked again after releasing the other side.
        }
    }

    @Test
    fun loaderKeepsOnePairUntilBothLibrariesAreOpened() {
        val context = context()
        val first = source("first", 128, 1)
        val second = source("second", 128, 2)
        writeDownloaded(context, "native-arm64-abc1234-1", first, first)
        val worker = Executors.newSingleThreadExecutor()
        val ready = CountDownLatch(1)
        try {
            val update = NativeRuntimePack.withOcs2Libraries(context) { paths ->
                val (engine, cxx) = requireNotNull(paths)
                assertArrayEquals(first.readBytes(), File(cxx).readBytes())
                // A JVM monitor alone would not exclude the separate host process.
                RandomAccessFile(File(context.filesDir, "ocs2-runtime.lock"), "rw").use { lock ->
                    try {
                        lock.channel.tryLock()?.use { throw AssertionError("loader missing file lock") }
                    } catch (_: OverlappingFileLockException) {
                        // The host already holds the OS lock in this JVM.
                    }
                }
                val pending = worker.submit {
                    writeDownloaded(context, "native-arm64-abc1234-2", second, second) {
                        ready.countDown()
                        false
                    }
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                assertWaiting(pending)
                assertArrayEquals(first.readBytes(), File(engine).readBytes())
                Ocs2KernelStore.files.releaseHost(context)
                pending
            }
            update.get(5, TimeUnit.SECONDS)
            assertEquals("native-arm64-abc1234-2", Ocs2KernelStore.verifiedActive(context)?.release)
        } finally {
            Ocs2KernelStore.files.releaseHost(context)
            worker.shutdownNow()
        }
    }

    @Test
    fun readerDuringReplacementCannotClearNewActivation() {
        val context = context()
        val first = source("first", 128, 1)
        val second = source("second", 128, 2)
        writeDownloaded(context, "native-arm64-abc1234-1", first, first)
        val replacing = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val readerStarted = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val update = workers.submit {
                writeDownloaded(context, "native-arm64-abc1234-2", second, second) {
                    if (!Ocs2KernelStore.engineLibraryFile(context).exists() &&
                        Ocs2KernelStore.hasActiveMarker(context)
                    ) {
                        replacing.countDown()
                        check(resume.await(5, TimeUnit.SECONDS))
                    }
                    false
                }
            }
            assertTrue(replacing.await(5, TimeUnit.SECONDS))
            val read = workers.submit<String?> {
                readerStarted.countDown()
                Ocs2KernelStore.verifiedActive(context)?.release
            }
            assertTrue(readerStarted.await(5, TimeUnit.SECONDS))
            assertWaiting(read)
            resume.countDown()
            update.get(5, TimeUnit.SECONDS)
            assertEquals("native-arm64-abc1234-2", read.get(5, TimeUnit.SECONDS))
            assertTrue(Ocs2KernelStore.hasActiveMarker(context))
        } finally {
            resume.countDown()
            workers.shutdownNow()
        }
    }
}
