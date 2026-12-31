package com.core.nativeplugin

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption

class KernelInUseException : IOException()

/** One fixed download slot per engine. All writers and host selection take the runtime lock. */
internal class DownloadedKernelFiles(private val pack: String, vararg libraries: String) {
    private val owned = libraries.toSet() + "kernel.properties"
    private val monitor = Any()
    private var hostLock: FileLock? = null

    fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "engine_runtime/${pack}_downloaded")

    // The monitor prevents overlapping FileChannel locks within this JVM.
    fun <T> locked(context: Context, action: () -> T): T = synchronized(monitor) {
        val root = context.applicationContext.filesDir
        RandomAccessFile(File(root, "$pack-runtime.lock"), "rw").use { file ->
            file.channel.lock().use { action() }
        }
    }

    private fun usageFile(context: Context) = File(context.applicationContext.filesDir, "$pack-in-use.lock")

    /** The dedicated host retains this lock from selection through native teardown or process death. */
    fun pinLocked(context: Context) {
        check(Thread.holdsLock(monitor))
        if (hostLock != null) return
        val file = RandomAccessFile(usageFile(context), "rw")
        try {
            hostLock = file.channel.tryLock() ?: throw KernelInUseException()
        } catch (_: OverlappingFileLockException) {
            throw KernelInUseException()
        } finally {
            if (hostLock == null) file.close()
        }
    }

    fun releaseHost(context: Context) = synchronized(monitor) {
        val lock = hostLock ?: return@synchronized
        hostLock = null
        try {
            lock.channel().close()
            // The launcher may have resumed before native teardown. Never wait for a writer here.
            if (File(dir(context), "active").exists()) return@synchronized
            RandomAccessFile(File(context.applicationContext.filesDir, "$pack-runtime.lock"), "rw").use { file ->
                file.channel.tryLock()?.use { cleanupLocked(context) }
            }
        } catch (_: IOException) {
            // Process exit releases the pin; the launcher retries cleanup on foreground.
        } catch (_: OverlappingFileLockException) {
            // A caller in this process already holds the runtime lock.
        }
    }

    // Advisory only. Installation checks again under the runtime lock before any replacement.
    fun inUse(context: Context): Boolean = try {
        dir(context).isDirectory && locked(context) { !idleLocked(context) }
    } catch (_: IOException) {
        false
    }

    // No host can acquire a new pin until the enclosing runtime lock is released.
    fun idleLocked(context: Context): Boolean {
        check(Thread.holdsLock(monitor))
        if (hostLock != null) return false
        return RandomAccessFile(usageFile(context), "rw").use { file ->
            try {
                file.channel.tryLock()?.use { true } ?: false
            } catch (_: OverlappingFileLockException) {
                false
            }
        }
    }

    fun restoreLocked(context: Context) {
        check(Thread.holdsLock(monitor))
        val directory = dir(context)
        if (!safeDirectory(directory)) throw IOException("Unexpected kernel directory")
        Files.deleteIfExists(File(directory, "active").toPath())
        cleanupLocked(context)
    }

    private fun safeDirectory(directory: File): Boolean =
        !Files.isSymbolicLink(directory.parentFile!!.toPath()) && !Files.isSymbolicLink(directory.toPath())

    /** Legacy versions left the installed files behind after removing only the marker. */
    fun cleanup(context: Context) {
        val directory = dir(context)
        if (!directory.isDirectory || File(directory, "active").exists() ||
            owned.none { File(directory, it).isFile }
        ) return
        try {
            locked(context) { cleanupLocked(context) }
        } catch (_: IOException) {
            // Retry on the next foreground transition.
        }
    }

    private fun cleanupLocked(context: Context) {
        val directory = dir(context)
        try {
            if (!safeDirectory(directory) ||
                !Files.notExists(File(directory, "active").toPath(), LinkOption.NOFOLLOW_LINKS) ||
                !idleLocked(context)
            ) return
            for (name in owned) {
                val path = File(directory, name).toPath()
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(path)
            }
        } catch (_: IOException) {
            // The marker is already gone. A busy or partially cleaned slot can be retried safely.
        }
    }
}
