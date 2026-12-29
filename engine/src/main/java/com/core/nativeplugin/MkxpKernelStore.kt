package com.core.nativeplugin

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.json.JSONException
import org.json.JSONObject

/**
 * mkxp-z 独立内核存储：APK 内置的 `files/engine_runtime/mkxp/` 三库从不被改写，
 * 用户下载/导入的候选主库放在不可变的 `files/engine_runtime/mkxp_downloaded/versions/<tag>/`，
 * `active.json` 记录当前激活的版本身份（tag、主库 SHA-256、SDL2/libc++ 依赖摘要与兼容契约）。
 *
 * 一期只替换主库 `libmkxp-z.so`：`libSDL2_mkxp.so` 与 `libc++_shared.so` 默认使用 APK 内置版本；
 * 候选清单必须声明其配套依赖摘要，默认要求与随包一致，经真实联调确认的兼容组合由 [allowDependencyOverride]
 * 显式放行。激活前总是校验不可变目录里的实际文件摘要与兼容契约；损坏时安全回退内置并清除激活记录。
 *
 * 主进程准备（[NativeRuntimePack.ensure]）与 `:mkxp` 宿主加载（[NativeRuntimePack.libraryPath]）
 * 都经 [resolve] 取得同一份已确认身份，并在运行库锁内调用同步 dlopen 路径解析，避免检查 A 加载 B 的竞态。
 */
object MkxpKernelStore {
    private const val TAG = "MkxpKernelStore"
    private const val DIRECTORY = "mkxp_downloaded"
    private const val VERSIONS = "versions"
    private const val ACTIVE = "active.json"
    private const val LIBRARY = "libmkxp-z.so"
    private const val LOCK = "mkxp-runtime.lock"
    private const val MAX_TAG_LENGTH = 96
    private const val SCHEMA = 1

    private val TAG_PATTERN = Regex("(native|local)-arm64-[0-9a-f]{12}-[0-9]+")
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")

    /** 随包内置内核身份（来自 `libmkxp-z.provenance.json`）。 */
    data class Kernel(
        val tag: String,
        val name: String,
        val sha256: String,
        val sdl2Sha256: String,
        val cxxSha256: String,
        val hostApiVersion: Int,
        val runtimeDataVersion: Int,
        val overlayFormatVersion: Int,
        val downloaded: Boolean,
        /** 仅经显式放行的兼容依赖组合才为 true（记录在 active.json，回退校验沿用）。 */
        val dependencyOverride: Boolean = false,
        /** 本地测试导入（隔离调试包）标记。 */
        val local: Boolean = false,
    )

    /** 候选内核清单（下载 Release 的 manifest.json 或本地可信清单）。 */
    data class Candidate(
        val tag: String,
        val sha256: String,
        val sdl2Sha256: String,
        val cxxSha256: String,
        val hostApiVersion: Int,
        val runtimeDataVersion: Int,
        val overlayFormatVersion: Int,
        val name: String = "libmkxp-z.so",
    )

    private fun root(context: Context): File =
        File(File(context.applicationContext.filesDir, "engine_runtime"), DIRECTORY)

    private fun versionsDir(context: Context): File = File(root(context), VERSIONS)

    private fun activeFile(context: Context): File = File(root(context), ACTIVE)

    fun versionLibraryFile(context: Context, tag: String): File =
        File(File(versionsDir(context), tag), LIBRARY)

    /** 当前已校验激活的主库文件；无激活记录或损坏回退内置时指向内置运行库分片内的同名文件。 */
    fun libraryFile(context: Context): File = resolve(context).first

    private val runtimeMonitor = Any()

    /** 进程内排队 + 跨进程 FileChannel.lock，保护激活记录读写与宿主同步 dlopen 期间的身份稳定。 */
    internal fun <T> withRuntimeLock(context: Context, action: () -> T): T =
        synchronized(runtimeMonitor) {
            val app = context.applicationContext
            val lockFile = File(app.filesDir, LOCK)
            lockFile.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
            java.io.RandomAccessFile(lockFile, "rw").use { file ->
                file.channel.lock().use { action() }
            }
        }

    fun bundled(): Kernel = Kernel(
        tag = "bundled",
        name = LIBRARY,
        sha256 = MkxpRuntimeInfo.KERNEL_SHA256,
        sdl2Sha256 = MkxpRuntimeInfo.SDL2_SHA256,
        cxxSha256 = MkxpRuntimeInfo.CXX_SHA256,
        hostApiVersion = MkxpRuntimeInfo.HOST_API_VERSION,
        runtimeDataVersion = MkxpRuntimeInfo.RUNTIME_DATA_VERSION,
        overlayFormatVersion = MkxpRuntimeInfo.OVERLAY_FORMAT_VERSION,
        downloaded = false,
    )

    fun sha256Hex(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: IOException) {
        null
    }

    fun digestMatches(file: File, expected: String): Boolean = sha256Hex(file) == expected

    /** 当前激活记录（不校验磁盘文件）；JSON 缺失、损坏或字段非法返回 null。 */
    fun activeRecord(context: Context): Kernel? {
        val file = activeFile(context)
        if (!file.isFile) return null
        return try {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            if (json.optInt("schema", -1) != SCHEMA) return null
            val tag = json.optString("tag", "")
            val name = json.optString("name", "")
            val sha = json.optString("sha256", "")
            val sdl = json.optString("sdl2Sha256", "")
            val cxx = json.optString("cxxSha256", "")
            val host = json.opt("hostApiVersion")
            val runtime = json.opt("runtimeDataVersion")
            val overlay = json.opt("overlayFormatVersion")
            val override = json.optBoolean("dependencyOverride", false)
            val local = json.optBoolean("local", false)
            if (host !is Int || runtime !is Int || overlay !is Int) return null
            if (!validTag(tag) || name != LIBRARY || !SHA256_PATTERN.matches(sha) ||
                !SHA256_PATTERN.matches(sdl) || !SHA256_PATTERN.matches(cxx) ||
                host < 1 || runtime < 1 || overlay < 1
            ) return null
            Kernel(tag, name, sha, sdl, cxx, host, runtime, overlay, downloaded = true, dependencyOverride = override, local = local)
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    /** 校验后的当前激活内核；损坏、缺失或契约不匹配时清除激活记录并返回 null（调用方回退内置）。 */
    fun verifiedActive(context: Context): Kernel? = try {
        withRuntimeLock(context) { verifiedActiveLocked(context) }
    } catch (_: IOException) {
        null
    }

    internal fun verifiedActiveLocked(context: Context): Kernel? {
        check(Thread.holdsLock(runtimeMonitor))
        val record = activeRecord(context) ?: return null
        if (!intact(context, record)) {
            Log.w(TAG, "Downloaded mkxp-z kernel invalid, falling back to bundled")
            runCatching { Files.deleteIfExists(activeFile(context).toPath()) }
            return null
        }
        return record
    }

    /** 激活记录中的主库文件与依赖/契约是否仍满足要求。 */
    fun intact(context: Context, kernel: Kernel): Boolean {
        val file = versionLibraryFile(context, kernel.tag)
        if (!file.isFile || !digestMatches(file, kernel.sha256)) return false
        if (!compatibleContract(kernel.hostApiVersion, kernel.runtimeDataVersion, kernel.overlayFormatVersion)) return false
        if (!kernel.dependencyOverride &&
            (kernel.sdl2Sha256 != bundled().sdl2Sha256 || kernel.cxxSha256 != bundled().cxxSha256)
        ) return false
        return true
    }

    fun compatibleContract(hostApi: Int, runtimeData: Int, overlayFormat: Int): Boolean {
        val bundled = bundled()
        return hostApi == bundled.hostApiVersion &&
            runtimeData == bundled.runtimeDataVersion &&
            overlayFormat == bundled.overlayFormatVersion
    }

    /** 当前生效内核：已校验的下载版本，否则内置身份。 */
    fun verifiedActiveOrBundled(context: Context): Kernel = verifiedActive(context) ?: bundled()

    /**
     * 解析宿主与主进程共同使用的身份：返回主库绝对路径与该次身份（bundled 或下载版本）。
     * 损坏的下载版本会回退到内置运行库分片内的主库（若分片已解压）。
     */
    fun resolve(context: Context): Pair<File, Kernel> {
        val active = verifiedActive(context)
        if (active != null) {
            return versionLibraryFile(context, active.tag) to active
        }
        val app = context.applicationContext
        val bundledFile = File(File(File(app.filesDir, "engine_runtime"), NativeRuntimePack.PACK_MKXP), LIBRARY)
        return bundledFile to bundled()
    }

    /** 内置三库摘要之一是否与给定依赖一致。 */
    fun dependencyMatchesBundled(sdl2Sha256: String, cxxSha256: String): Boolean {
        val bundled = bundled()
        return sdl2Sha256.equals(bundled.sdl2Sha256, ignoreCase = true) &&
            cxxSha256.equals(bundled.cxxSha256, ignoreCase = true)
    }

    /**
     * 安装候选主库并激活；版本目录不可变，`active.json` 原子替换。
     * 依赖摘要默认必须与内置 SDL2 / libc++ 一致；仅 [allowDependencyOverride] 显式放行时接受其他组合。
     * 校验失败、取消或写盘失败不会改变原有激活状态。
     */
    fun installDownloaded(
        context: Context,
        candidate: Candidate,
        source: File,
        allowDependencyOverride: Boolean = false,
        local: Boolean = false,
        isCancelled: () -> Boolean = { false },
        beginCommit: () -> Unit = {},
    ) {
        val app = context.applicationContext
        validateCandidate(candidate, allowDependencyOverride)
        if (!source.isFile) throw IOException("Missing mkxp-z kernel source")
        checkCancelled(isCancelled)
        val targetDir = File(versionsDir(app), candidate.tag)
        if (!targetDir.mkdirs() && !targetDir.isDirectory) {
            throw IOException("Cannot create mkxp-z kernel directory: $targetDir")
        }
        val target = File(targetDir, LIBRARY)
        var temp: File? = null
        var replaced: File? = null
        var moved = false
        try {
            temp = File.createTempFile("libmkxp-z.", ".tmp", targetDir)
            copyFile(source, temp, isCancelled)
            setReadOnly(temp)
            checkCancelled(isCancelled)
            if (!digestMatches(temp, candidate.sha256)) {
                throw IOException("Downloaded mkxp-z kernel SHA-256 mismatch")
            }
            checkCancelled(isCancelled)
            if (target.isFile) {
                // 同一 tag 重新安装：先备份再替换，失败回滚。
                replaced = File(targetDir, "$LIBRARY.bak-${System.currentTimeMillis()}")
                Files.move(target.toPath(), replaced.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            moveReplacing(temp, target)
            moved = true
            temp = null
            checkCancelled(isCancelled)
            withRuntimeLock(app) {
                checkCancelled(isCancelled)
                beginCommit()
                writeActive(context, candidate, allowDependencyOverride, local)
            }
            if (replaced != null) runCatching { Files.deleteIfExists(replaced.toPath()) }
        } catch (error: Throwable) {
            if (moved) runCatching { Files.deleteIfExists(target.toPath()) }
            if (replaced != null) runCatching {
                if (!target.exists()) Files.move(replaced!!.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            throw error
        } finally {
            runCatching { temp?.let { Files.deleteIfExists(it.toPath()) } }
        }
    }

    /** 切换到已安装且摘要完整的版本目录；仅校验摘要与契约，依赖不一致的候选不会被选中。 */
    fun activate(
        context: Context,
        candidate: Candidate,
        allowDependencyOverride: Boolean = false,
        local: Boolean = false,
    ): Boolean = try {
        withRuntimeLock(context) {
            if (validateCandidateOrNull(candidate, allowDependencyOverride) != null) {
                false
            } else {
                val file = versionLibraryFile(context, candidate.tag)
                if (!file.isFile || !digestMatches(file, candidate.sha256)) {
                    false
                } else {
                    writeActive(context, candidate, allowDependencyOverride, local)
                    true
                }
            }
        }
    } catch (_: IOException) {
        false
    }

    /** 还原 APK 内置内核：不联网、不动存档；无激活记录时返回 false。 */
    fun useBundled(context: Context): Boolean = try {
        withRuntimeLock(context) {
            val file = activeFile(context)
            if (!file.isFile) {
                false
            } else {
                Files.deleteIfExists(file.toPath())
                true
            }
        }
    } catch (_: IOException) {
        false
    }

    private fun validateCandidate(candidate: Candidate, allowDependencyOverride: Boolean) {
        validateCandidateOrNull(candidate, allowDependencyOverride)?.let { throw IOException(it) }
    }

    private fun validateCandidateOrNull(candidate: Candidate, allowDependencyOverride: Boolean): String? {
        if (!validTag(candidate.tag)) return "Invalid mkxp-z kernel tag"
        if (candidate.name != LIBRARY) return "Invalid mkxp-z kernel name"
        if (!SHA256_PATTERN.matches(candidate.sha256)) return "Invalid mkxp-z kernel SHA-256"
        if (!SHA256_PATTERN.matches(candidate.sdl2Sha256) || !SHA256_PATTERN.matches(candidate.cxxSha256)) {
            return "Invalid mkxp-z dependency SHA-256"
        }
        if (!compatibleContract(candidate.hostApiVersion, candidate.runtimeDataVersion, candidate.overlayFormatVersion)) {
            return "Incompatible mkxp-z kernel contract"
        }
        if (!allowDependencyOverride && !dependencyMatchesBundled(candidate.sdl2Sha256, candidate.cxxSha256)) {
            return "mkxp-z kernel dependency combination is not verified"
        }
        return null
    }

    private fun writeActive(
        context: Context,
        candidate: Candidate,
        allowDependencyOverride: Boolean,
        local: Boolean,
    ) {
        val directory = root(context)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create mkxp-z kernel directory")
        val json = JSONObject().apply {
            put("schema", SCHEMA)
            put("tag", candidate.tag)
            put("name", candidate.name)
            put("sha256", candidate.sha256)
            put("sdl2Sha256", candidate.sdl2Sha256)
            put("cxxSha256", candidate.cxxSha256)
            put("hostApiVersion", candidate.hostApiVersion)
            put("runtimeDataVersion", candidate.runtimeDataVersion)
            put("overlayFormatVersion", candidate.overlayFormatVersion)
            if (allowDependencyOverride) put("dependencyOverride", true)
            if (local) put("local", true)
        }.toString()
        val temp = File.createTempFile("active.", ".tmp", directory)
        try {
            temp.writeText(json, Charsets.UTF_8)
            moveReplacing(temp, activeFile(context))
        } finally {
            runCatching { Files.deleteIfExists(temp.toPath()) }
        }
    }

    private fun validTag(tag: String): Boolean =
        tag.length in 1..MAX_TAG_LENGTH && TAG_PATTERN.matches(tag) && !tag.contains("..")

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw IOException("Download cancelled")
    }

    private fun copyFile(source: File, target: File, isCancelled: () -> Boolean) {
        source.inputStream().use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled(isCancelled)
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun setReadOnly(file: File) {
        file.setReadable(true, true)
        file.setExecutable(false, false)
        file.setWritable(false, false)
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
