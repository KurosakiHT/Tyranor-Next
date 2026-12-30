package com.tyranor.next.core.engine.ocs2

import android.content.Context
import android.content.ContextWrapper
import com.core.nativeplugin.Ocs2KernelStore
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Ocs2KernelManagerStateTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun context(): Context {
        val files = temporary.newFolder("files")
        return object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
    }

    @Test
    fun invalidActiveMarkerIsClearedAndBundledStateIsReported() = runBlocking {
        val context = context()
        val directory = File(File(context.filesDir, "engine_runtime"), "ocs2_downloaded").apply {
            check(mkdirs())
        }
        File(directory, "active").writeText("")
        File(directory, "kernel.properties").writeText(
            "release=native-arm64-abc1234-1\nsha256=${"0".repeat(64)}\ncxx_sha256=${"1".repeat(64)}\n",
        )
        File(directory, "libcs2_player_android.so").writeText("invalid")
        File(directory, "libc++_shared.so").writeText("invalid")

        val state = Ocs2KernelManager.currentState(context)
        val bundled = Ocs2KernelStore.bundled()
        assertNull(state.release)
        assertEquals(bundled.engineSha256, state.engineSha256)
        assertEquals(bundled.cxxSha256, state.cxxSha256)
        assertFalse(Ocs2KernelStore.hasActiveMarker(context))
        assertFalse(Ocs2KernelStore.engineLibraryFile(context).exists())
        assertFalse(Ocs2KernelStore.cxxLibraryFile(context).exists())
    }

    @Test
    fun installedDownloadedPairIsReportedAsCurrent() = runBlocking {
        val context = context()
        val engine = temporary.newFile("engine.so").apply { writeBytes(ByteArray(1024) { it.toByte() }) }
        val cxx = temporary.newFile("cxx.so").apply { writeBytes(ByteArray(512) { (it + 7).toByte() }) }
        val engineSha = Ocs2KernelStore.sha256Hex(engine)!!
        val cxxSha = Ocs2KernelStore.sha256Hex(cxx)!!
        Ocs2KernelStore.installDownloaded(
            context,
            "native-arm64-abc1234-1",
            engineSha,
            cxxSha,
            engine,
            cxx,
        )

        val state = Ocs2KernelManager.currentState(context)
        assertEquals("native-arm64-abc1234-1", state.release)
        assertEquals(engineSha, state.engineSha256)
        assertEquals(cxxSha, state.cxxSha256)
        assertTrue(Ocs2KernelStore.hasActiveMarker(context))
    }

    @Test
    fun cancellingDuringCachedLookupLeavesBundledActive() = runBlocking {
        val context = context()
        val engine = temporary.newFile("engine.so").apply { writeText("engine") }
        val cxx = temporary.newFile("cxx.so").apply { writeText("cxx") }
        val release = Ocs2KernelRelease(
            "native-arm64-abc1234-1",
            "v1.0.0",
            Ocs2KernelStore.sha256Hex(engine)!!,
            Ocs2KernelStore.sha256Hex(cxx)!!,
            "https://example.invalid/engine", "https://example.invalid/cxx",
            engine.length(), cxx.length(),
        )
        Ocs2KernelStore.installDownloaded(
            context, release.tag, release.engineSha256, release.cxxSha256, engine, cxx,
        )
        // Older versions left a complete, inactive pair on disk.
        assertTrue(File(context.filesDir, "engine_runtime/ocs2_downloaded/active").delete())
        val attempt = launch {
            val job = coroutineContext[Job]!!
            // Cancel after the initial cancellation check, when the cached files are first read.
            val cancelling = object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File {
                    job.cancel()
                    return context.filesDir
                }
            }
            Ocs2KernelManager.downloadAndSwitch(cancelling, release) { _, _ -> }
        }
        attempt.join()
        assertTrue(attempt.isCancelled)
        assertFalse(Ocs2KernelStore.hasActiveMarker(context))
        assertEquals(release.tag, Ocs2KernelStore.installed(context)?.release)
    }
}
