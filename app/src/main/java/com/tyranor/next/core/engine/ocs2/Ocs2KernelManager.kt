package com.tyranor.next.core.engine.ocs2

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.core.nativeplugin.KernelInUseException
import com.core.nativeplugin.Ocs2KernelStore
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.net.MAX_JSON_CHARS
import com.tyranor.next.core.net.readTextCapped
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Ocs2KernelRelease(
    val tag: String,
    val name: String,
    val engineSha256: String,
    val cxxSha256: String,
    val engineUrl: String,
    val cxxUrl: String,
    val engineSize: Long,
    val cxxSize: Long,
)

data class Ocs2KernelState(
    val release: String?,
    val engineSha256: String?,
    val cxxSha256: String?,
)

/** 当前内核与最新正式发布不一致时给出的更新提示；版本文案由 UI 映射。 */
data class Ocs2KernelUpdate(
    val current: Ocs2KernelState,
    val latestVersion: String,
)

enum class Ocs2KernelError {
    NETWORK,
    NO_RELEASES,
    DOWNLOAD_FAILED,
    CHECKSUM_MISMATCH,
    STORAGE,
    IN_USE,
}

sealed interface Ocs2ReleasesResult {
    data class Success(val releases: List<Ocs2KernelRelease>) : Ocs2ReleasesResult
    data class Failed(val error: Ocs2KernelError) : Ocs2ReleasesResult
}

sealed interface Ocs2SwitchResult {
    data class Success(val release: String) : Ocs2SwitchResult
    data class Failed(val error: Ocs2KernelError) : Ocs2SwitchResult
}

sealed interface Ocs2DownloadStatus {
    data object Idle : Ocs2DownloadStatus
    data class Downloading(
        val release: Ocs2KernelRelease,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : Ocs2DownloadStatus
    data class Completed(val release: String) : Ocs2DownloadStatus
    data class Failed(val release: String, val error: Ocs2KernelError) : Ocs2DownloadStatus
}

internal data class Ocs2Sha256Sums(
    val engineSha256: String,
    val cxxSha256: String,
)

/**
 * Lists the latest three ocs2 runtime releases and installs a user-selected pair of libraries
 * (`libcs2_player_android.so` + `libc++_shared.so`) into the downloaded-kernel directory.
 * The APK-bundled runtime pack is never deleted.
 */
object Ocs2KernelManager {
    private const val TAG = "Ocs2Kernel"
    private const val RELEASES_API =
        "https://api.github.com/repos/SIRENA-Core/RealCats2-Emberfall/releases?per_page=20"
    private const val ENGINE_ASSET = "libcs2_player_android.so"
    private const val CXX_ASSET = "libc++_shared.so"
    private const val CHECKSUM_ASSET = "SHA256SUMS"
    private const val RELEASE_CACHE_MS = 30 * 60_000L
    private const val RETRY_DELAY_MS = 60_000L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 8 * 1024
    private const val MIN_FREE_MARGIN_BYTES = 16L * 1024 * 1024
    internal const val MAX_DOWNLOAD_BYTES = 256L * 1024 * 1024
    private const val MAX_RELEASES = 3
    private const val MAX_REDIRECTS = 5
    private const val MAX_CHECKSUM_CHARS = 64 * 1024
    private val TAG_PATTERN = Regex("native-arm64-[0-9a-f]{7}-[0-9]+")
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    private val DIGEST_PATTERN = Regex("sha256:([0-9a-fA-F]{64})")
    private val CHECKSUM_LINE = Regex(
        "([0-9a-fA-F]{64}) [ *](libcs2_player_android\\.so|libc\\+\\+_shared\\.so)",
    )

    /** 面板和内核页共用一次请求和一份结果。内核页可在自动查更退避期间主动重试。 */
    internal class ReleaseCache(
        private val now: () -> Long = SystemClock::elapsedRealtime,
        private val request: suspend () -> Ocs2ReleasesResult,
    ) {
        private val lock = Mutex()
        private var cached: Ocs2ReleasesResult? = null
        private var refreshAfter = 0L

        suspend fun load(retryFailure: Boolean = false): Ocs2ReleasesResult = lock.withLock {
            val previous = cached
            if (previous != null && now() < refreshAfter &&
                !(retryFailure && previous is Ocs2ReleasesResult.Failed)
            ) {
                return@withLock previous
            }
            val result = request()
            cached = result
            refreshAfter = now() + if (result is Ocs2ReleasesResult.Success) RELEASE_CACHE_MS else RETRY_DELAY_MS
            result
        }
    }

    private val releaseCache = ReleaseCache { fetchReleases() }
    private val _stateRevision = MutableStateFlow(0)
    val stateRevision: StateFlow<Int> = _stateRevision.asStateFlow()
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadLock = Any()
    @Volatile
    private var downloadJob: Job? = null
    private var committing = false
    @Volatile
    private var activeDownloadConnection: HttpURLConnection? = null
    private val _downloadStatus = MutableStateFlow<Ocs2DownloadStatus>(Ocs2DownloadStatus.Idle)
    val downloadStatus: StateFlow<Ocs2DownloadStatus> = _downloadStatus.asStateFlow()

    /**
     * 恢复前台后比较当前内核与最新正式发布。
     * 成功结果缓存 30 分钟，失败后 60 秒再试；失败不宣称已是最新。
     */
    suspend fun checkUpdate(context: Context): Ocs2KernelUpdate? = withContext(Dispatchers.IO) {
        val result = releaseCache.load()
        if (result !is Ocs2ReleasesResult.Success) return@withContext null
        val latest = result.releases.firstOrNull() ?: return@withContext null
        updateFrom(currentState(context), latest)
    }

    /** 与启动准备一致，下载库缺失或摘要不符时以内置运行库比较。 */
    suspend fun currentState(context: Context): Ocs2KernelState = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val kernel = Ocs2KernelStore.verifiedActive(app)
        if (kernel != null) {
            Ocs2KernelState(kernel.release, kernel.engineSha256, kernel.cxxSha256)
        } else {
            val bundled = Ocs2KernelStore.bundled()
            Ocs2KernelState(null, bundled.engineSha256, bundled.cxxSha256)
        }
    }

    internal fun updateFrom(
        current: Ocs2KernelState,
        latest: Ocs2KernelRelease,
    ): Ocs2KernelUpdate? {
        if (current.engineSha256.isNullOrBlank() || current.cxxSha256.isNullOrBlank()) return null
        if (current.engineSha256.equals(latest.engineSha256, ignoreCase = true) &&
            current.cxxSha256.equals(latest.cxxSha256, ignoreCase = true)
        ) {
            return null
        }
        return Ocs2KernelUpdate(current, latest.name)
    }

    private fun bumpStateRevision() {
        _stateRevision.update { it + 1 }
    }

    /** Starts a background download; leaving the page does not cancel it. */
    fun startDownload(context: Context, release: Ocs2KernelRelease) {
        val app = context.applicationContext
        synchronized(downloadLock) {
            if (downloadJob != null) return
            committing = false
            _downloadStatus.value = Ocs2DownloadStatus.Downloading(
                release,
                0L,
                declaredTotalBytes(release.engineSize, release.cxxSize),
            )
            val job = downloadScope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    val result = try {
                        downloadAndSwitch(app, release) { downloaded, total ->
                            synchronized(downloadLock) {
                                if (downloadJob === self && _downloadStatus.value.let {
                                        it is Ocs2DownloadStatus.Downloading &&
                                            it.release.tag == release.tag
                                    }
                                ) {
                                    _downloadStatus.value =
                                        Ocs2DownloadStatus.Downloading(release, downloaded, total)
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Unexpected ocs2 kernel download failure: ${error.javaClass.name}")
                        AppDiagnostics.record(
                            AppDiagnosticOperation.UPDATE,
                            "OCS2_KERNEL_DOWNLOAD",
                            error = error,
                        )
                        Ocs2SwitchResult.Failed(Ocs2KernelError.DOWNLOAD_FAILED)
                    }
                    coroutineContext.ensureActive()
                    synchronized(downloadLock) {
                        if (downloadJob === self) {
                            _downloadStatus.value = when (result) {
                                is Ocs2SwitchResult.Success ->
                                    if (self?.isActive == true) {
                                        Ocs2DownloadStatus.Completed(result.release)
                                    } else {
                                        _downloadStatus.value
                                    }
                                is Ocs2SwitchResult.Failed ->
                                    if (self?.isActive == true) {
                                        Ocs2DownloadStatus.Failed(release.tag, result.error)
                                    } else {
                                        _downloadStatus.value
                                    }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    synchronized(downloadLock) {
                        if (downloadJob === self) {
                            _downloadStatus.value = Ocs2DownloadStatus.Idle
                        }
                    }
                    throw cancelled
                } finally {
                    synchronized(downloadLock) {
                        if (downloadJob === self) downloadJob = null
                    }
                }
            }
            downloadJob = job
            job.start()
        }
    }

    fun cancelDownload() {
        var connection: HttpURLConnection? = null
        synchronized(downloadLock) {
            val job = downloadJob ?: return
            if (committing) return
            // Release the download slot immediately so the page can retry after cancellation;
            // the old coroutine checks job identity before publishing any further status.
            downloadJob = null
            _downloadStatus.value = Ocs2DownloadStatus.Idle
            connection = activeDownloadConnection
            job.cancel()
        }
        // Disconnect outside the lock so a stalled read unblocks immediately and temp cleanup runs.
        connection?.disconnect()
    }

    fun clearFinishedStatus() {
        synchronized(downloadLock) {
            if (downloadJob?.isActive != true) {
                _downloadStatus.value = Ocs2DownloadStatus.Idle
            }
        }
    }

    suspend fun loadReleases(): Ocs2ReleasesResult = withContext(Dispatchers.IO) {
        releaseCache.load(retryFailure = true)
    }

    private fun fetchReleases(): Ocs2ReleasesResult {
        val raw = try {
            fetchReleasesJson()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Cannot fetch ocs2 releases: ${error.javaClass.name}")
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "OCS2_KERNEL_RELEASES", error = error)
            return Ocs2ReleasesResult.Failed(Ocs2KernelError.NETWORK)
        }
        return parseReleasesResult(raw, { url -> fetchChecksumText(url) }) { error ->
            Log.w(TAG, "Cannot parse ocs2 releases: ${error.javaClass.name}")
            AppDiagnostics.record(
                AppDiagnosticOperation.UPDATE,
                "OCS2_KERNEL_RELEASES",
                reason = "PARSE",
                error = error,
            )
        }
    }

    /**
     * 将列表响应映射为结果：整包请求失败或顶层解析失败按网络错误处理，
     * 没有有效正式发布时返回 [Ocs2KernelError.NO_RELEASES]。
     */
    internal fun parseReleasesResult(
        raw: String?,
        checksumFetcher: (checksumUrl: String) -> String?,
        onParseError: (Exception) -> Unit = {},
    ): Ocs2ReleasesResult {
        if (raw == null) return Ocs2ReleasesResult.Failed(Ocs2KernelError.NETWORK)
        val releases = try {
            parseKernelReleases(raw, checksumFetcher)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onParseError(error)
            return Ocs2ReleasesResult.Failed(Ocs2KernelError.NETWORK)
        }
        if (releases.isEmpty()) {
            return Ocs2ReleasesResult.Failed(Ocs2KernelError.NO_RELEASES)
        }
        return Ocs2ReleasesResult.Success(releases)
    }

    internal suspend fun downloadAndSwitch(
        context: Context,
        release: Ocs2KernelRelease,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Ocs2SwitchResult = withContext(Dispatchers.IO) {
        if (validateRelease(release) != null) {
            return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.DOWNLOAD_FAILED)
        }
        coroutineContext.ensureActive()
        val app = context.applicationContext
        // Cancellation and the final activation claim share a lock. Never hold it during I/O.
        val beginCommit = {
            synchronized(downloadLock) {
                coroutineContext.ensureActive()
                committing = true
            }
        }
        val installed = Ocs2KernelStore.installed(app)
        if (installed != null &&
            installedReleaseMatches(
                installed.release,
                installed.engineSha256,
                installed.cxxSha256,
                release,
            ) &&
            Ocs2KernelStore.engineLibraryFile(app).isFile &&
            Ocs2KernelStore.cxxLibraryFile(app).isFile &&
            Ocs2KernelStore.isIntact(app, installed)
        ) {
            return@withContext if (
                Ocs2KernelStore.activate(app, release.tag, release.engineSha256, release.cxxSha256, beginCommit)
            ) {
                bumpStateRevision()
                Ocs2SwitchResult.Success(release.tag)
            } else {
                Ocs2SwitchResult.Failed(Ocs2KernelError.STORAGE)
            }
        }

        if (Ocs2KernelStore.inUse(app)) {
            return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.IN_USE)
        }
        val downloadDir = File(app.cacheDir, "ocs2-kernel")
        if (!downloadDir.isDirectory && !downloadDir.mkdirs()) {
            AppDiagnostics.record(
                AppDiagnosticOperation.UPDATE,
                "OCS2_KERNEL_DOWNLOAD",
                reason = "STORAGE",
            )
            return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.STORAGE)
        }
        val availableBytes = runCatching {
            StatFs(downloadDir.absolutePath).availableBytes
        }.getOrNull()
        if (!freeSpaceSufficient(availableBytes, release.engineSize, release.cxxSize)) {
            return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.STORAGE)
        }
        val stale = downloadDir.listFiles { file -> file.name.endsWith(".part") }
        coroutineContext.ensureActive()
        stale?.forEach { it.delete() }
        val engineFile = try {
            File.createTempFile("ocs2_engine_", ".part", downloadDir)
        } catch (error: Exception) {
            Log.w(TAG, "Cannot create ocs2 temp file: ${error.javaClass.name}")
            AppDiagnostics.record(
                AppDiagnosticOperation.UPDATE,
                "OCS2_KERNEL_DOWNLOAD",
                reason = "TEMP_FILE",
                error = error,
            )
            return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.STORAGE)
        }
        val cxxFile = try {
            File.createTempFile("ocs2_cxx_", ".part", downloadDir)
        } catch (error: Exception) {
            engineFile.delete()
            Log.w(TAG, "Cannot create ocs2 temp file: ${error.javaClass.name}")
            AppDiagnostics.record(
                AppDiagnosticOperation.UPDATE,
                "OCS2_KERNEL_DOWNLOAD",
                reason = "TEMP_FILE",
                error = error,
            )
            return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.STORAGE)
        }
        try {
            var engineDownloaded = 0L
            var engineContentLength = 0L
            engineDownloaded = downloadLibrary(
                engineFile,
                release.engineUrl,
                release.engineSize,
            ) { downloaded, contentLength ->
                engineContentLength = contentLength
                val engineTotal = resolvedLibraryTotal(
                    release.engineSize,
                    contentLength,
                    downloaded,
                )
                val cxxTotal = resolvedLibraryTotal(release.cxxSize, 0L, 0L)
                onProgress(downloaded, declaredTotalBytes(engineTotal, cxxTotal))
            }
            var cxxDownloaded = 0L
            var cxxContentLength = 0L
            cxxDownloaded = downloadLibrary(
                cxxFile,
                release.cxxUrl,
                release.cxxSize,
            ) { downloaded, contentLength ->
                cxxContentLength = contentLength
                val engineTotal = resolvedLibraryTotal(
                    release.engineSize,
                    engineContentLength,
                    engineDownloaded,
                )
                val cxxTotal = resolvedLibraryTotal(
                    release.cxxSize,
                    contentLength,
                    downloaded,
                )
                onProgress(
                    declaredTotalBytes(engineDownloaded, downloaded),
                    declaredTotalBytes(engineTotal, cxxTotal),
                )
            }
            val engineTotal = resolvedLibraryTotal(
                release.engineSize,
                engineContentLength,
                engineDownloaded,
            )
            val cxxTotal = resolvedLibraryTotal(
                release.cxxSize,
                cxxContentLength,
                cxxDownloaded,
            )
            onProgress(
                declaredTotalBytes(engineDownloaded, cxxDownloaded),
                declaredTotalBytes(engineTotal, cxxTotal),
            )
            coroutineContext.ensureActive()
            val engineSha256 = Ocs2KernelStore.sha256Hex(engineFile)
            val cxxSha256 = Ocs2KernelStore.sha256Hex(cxxFile)
            coroutineContext.ensureActive()
            if (engineSha256 == null || cxxSha256 == null ||
                !engineSha256.equals(release.engineSha256, ignoreCase = true) ||
                !cxxSha256.equals(release.cxxSha256, ignoreCase = true)
            ) {
                AppDiagnostics.record(
                    AppDiagnosticOperation.UPDATE,
                    "OCS2_KERNEL_DOWNLOAD",
                    reason = "CHECKSUM_MISMATCH",
                )
                return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.CHECKSUM_MISMATCH)
            }
            coroutineContext.ensureActive()
            try {
                Ocs2KernelStore.installDownloaded(
                    app,
                    release.tag,
                    release.engineSha256,
                    release.cxxSha256,
                    engineFile,
                    cxxFile,
                    beginCommit = beginCommit,
                ) { !coroutineContext.isActive }
            } catch (_: KernelInUseException) {
                return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.IN_USE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                coroutineContext.ensureActive()
                Log.w(TAG, "Cannot install downloaded ocs2 kernel: ${error.javaClass.name}")
                AppDiagnostics.record(
                    AppDiagnosticOperation.UPDATE,
                    "OCS2_KERNEL_INSTALL",
                    error = error,
                )
                bumpStateRevision()
                return@withContext Ocs2SwitchResult.Failed(Ocs2KernelError.STORAGE)
            }
            coroutineContext.ensureActive()
            bumpStateRevision()
            Ocs2SwitchResult.Success(release.tag)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A disconnected read caused by cancelDownload must unwind as cancellation, not failure.
            coroutineContext.ensureActive()
            Log.w(TAG, "Cannot download ocs2 kernel ${release.tag}: ${error.javaClass.name}")
            AppDiagnostics.record(
                AppDiagnosticOperation.UPDATE,
                "OCS2_KERNEL_DOWNLOAD",
                error = error,
            )
            Ocs2SwitchResult.Failed(Ocs2KernelError.DOWNLOAD_FAILED)
        } finally {
            engineFile.delete()
            cxxFile.delete()
        }
    }

    suspend fun useBundled(context: Context): Boolean = withContext(Dispatchers.IO) {
        val restored = Ocs2KernelStore.useBundled(context.applicationContext)
        if (restored) bumpStateRevision()
        restored
    }

    /** Validates the release inputs before any network or storage access. */
    internal fun validateRelease(release: Ocs2KernelRelease): Ocs2KernelError? {
        if (!TAG_PATTERN.matches(release.tag) ||
            !SHA256_PATTERN.matches(release.engineSha256) ||
            !SHA256_PATTERN.matches(release.cxxSha256) ||
            !release.engineUrl.startsWith("https://") ||
            !release.cxxUrl.startsWith("https://") ||
            release.engineSize < 0L ||
            release.cxxSize < 0L ||
            release.engineSize > MAX_DOWNLOAD_BYTES ||
            release.cxxSize > MAX_DOWNLOAD_BYTES
        ) {
            return Ocs2KernelError.DOWNLOAD_FAILED
        }
        return null
    }

    internal fun installedReleaseMatches(
        installedRelease: String,
        installedEngineSha256: String,
        installedCxxSha256: String,
        release: Ocs2KernelRelease,
    ): Boolean = installedRelease == release.tag &&
        installedEngineSha256.equals(release.engineSha256, ignoreCase = true) &&
        installedCxxSha256.equals(release.cxxSha256, ignoreCase = true)

    internal fun byteLimitFor(declaredSize: Long): Long =
        if (declaredSize > 0L) minOf(declaredSize, MAX_DOWNLOAD_BYTES) else MAX_DOWNLOAD_BYTES

    internal fun freeSpaceSufficient(
        availableBytes: Long?,
        engineSize: Long,
        cxxSize: Long,
    ): Boolean {
        if (availableBytes == null) return true
        val total = declaredTotalBytes(engineSize, cxxSize)
        if (total <= 0L) return true
        return availableBytes >= safeAdd(total, MIN_FREE_MARGIN_BYTES)
    }

    private fun declaredTotalBytes(engineSize: Long, cxxSize: Long): Long =
        safeAdd(engineSize.coerceAtLeast(0L), cxxSize.coerceAtLeast(0L))

    private fun safeAdd(first: Long, second: Long): Long =
        if (first > Long.MAX_VALUE - second) Long.MAX_VALUE else first + second

    private fun resolvedLibraryTotal(
        declaredSize: Long,
        contentLength: Long,
        downloadedBytes: Long,
    ): Long = when {
        declaredSize > 0L -> declaredSize
        contentLength > 0L -> contentLength
        else -> downloadedBytes.coerceAtLeast(0L)
    }

    private fun fetchReleasesJson(): String? {
        val connection = openHttps(
            RELEASES_API,
            mapOf(
                "Accept" to "application/vnd.github+json",
                "Cache-Control" to "no-cache",
            ),
        )
        try {
            val code = connection.responseCode
            if (code !in 200..299) return null
            return connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                reader.readTextCapped(MAX_JSON_CHARS)
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchChecksumText(url: String): String? {
        return try {
            val connection = openHttps(url)
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    null
                } else {
                    connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                        reader.readTextCapped(MAX_CHECKSUM_CHARS)
                    }
                }
            } finally {
                connection.disconnect()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Cannot fetch ocs2 checksum asset: ${error.javaClass.name}")
            null
        }
    }

    private suspend fun downloadLibrary(
        target: File,
        url: String,
        declaredSize: Long,
        onProgress: (downloadedBytes: Long, contentLength: Long) -> Unit,
    ): Long {
        val connection = openHttps(url) { activeDownloadConnection = it }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            val contentLength = connection.contentLengthLong
            if (contentLength > MAX_DOWNLOAD_BYTES) {
                throw IOException("ocs2 library content length exceeds cap")
            }
            if (declaredSize > 0L && contentLength > declaredSize) {
                throw IOException("ocs2 library content length exceeds declared size")
            }
            val byteLimit = byteLimitFor(declaredSize)
            var downloaded = 0L
            var lastReportAt = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > byteLimit || downloaded > MAX_DOWNLOAD_BYTES) {
                            throw IOException("ocs2 library exceeds allowed size")
                        }
                        output.write(buffer, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastReportAt >= 100 ||
                            (contentLength > 0L && downloaded >= contentLength)
                        ) {
                            lastReportAt = now
                            onProgress(downloaded, contentLength)
                        }
                    }
                }
            }
            if (declaredSize > 0L && downloaded != declaredSize) {
                throw IOException("Unexpected ocs2 library size: $downloaded != $declaredSize")
            }
            onProgress(downloaded, contentLength)
            return downloaded
        } finally {
            if (activeDownloadConnection === connection) activeDownloadConnection = null
            connection.disconnect()
        }
    }

    private fun openHttps(
        location: String,
        headers: Map<String, String> = emptyMap(),
        onConnection: ((HttpURLConnection?) -> Unit)? = null,
    ): HttpURLConnection {
        var current = location
        for (redirects in 0..MAX_REDIRECTS) {
            val uri = try {
                URI.create(current)
            } catch (error: IllegalArgumentException) {
                throw IOException("Invalid URL", error)
            }
            if (!"https".equals(uri.scheme, ignoreCase = true)) {
                throw IOException("Refusing non-HTTPS URL")
            }
            val connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", "TyranorNext/1.0")
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            onConnection?.invoke(connection)
            val code = try {
                connection.responseCode
            } catch (error: IOException) {
                connection.disconnect()
                onConnection?.invoke(null)
                throw error
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val next = connection.getHeaderField("Location")
                connection.disconnect()
                onConnection?.invoke(null)
                if (next.isNullOrBlank()) throw IOException("Redirect has no Location")
                current = uri.resolve(next.trim()).toString()
                continue
            }
            if (code !in 200..299) {
                connection.disconnect()
                onConnection?.invoke(null)
                throw IOException("HTTP $code")
            }
            return connection
        }
        throw IOException("Too many redirects")
    }

    /**
     * 按发布时间倒序校验正式发布，只保留最近三个有效版本；SHA256SUMS 解析或两库摘要
     * 校验失败时跳过该发布。顶层 JSON 解析失败抛异常，由 [parseReleasesResult] 映射为网络错误。
     */
    internal fun parseKernelReleases(
        raw: String,
        checksumFetcher: (checksumUrl: String) -> String?,
    ): List<Ocs2KernelRelease> {
        val array = JSONArray(raw)
        val candidates = mutableListOf<ReleaseCandidate>()
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index) ?: continue
            val candidate = parseCandidate(entry) ?: continue
            candidates += candidate
        }
        val result = mutableListOf<Ocs2KernelRelease>()
        val seenTags = mutableSetOf<String>()
        for (candidate in candidates.sortedByDescending { it.publishedAt }) {
            if (candidate.tag in seenTags) continue
            val checksumRaw = try {
                checksumFetcher(candidate.checksumUrl)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val sums = checksumRaw?.let { parseSha256Sums(it) } ?: continue
            if (candidate.engineDigest != null &&
                !candidate.engineDigest.equals(sums.engineSha256, ignoreCase = true)
            ) {
                continue
            }
            if (candidate.cxxDigest != null &&
                !candidate.cxxDigest.equals(sums.cxxSha256, ignoreCase = true)
            ) {
                continue
            }
            seenTags += candidate.tag
            result += Ocs2KernelRelease(
                tag = candidate.tag,
                name = candidate.name,
                engineSha256 = sums.engineSha256,
                cxxSha256 = sums.cxxSha256,
                engineUrl = candidate.engineUrl,
                cxxUrl = candidate.cxxUrl,
                engineSize = candidate.engineSize,
                cxxSize = candidate.cxxSize,
            )
            if (result.size >= MAX_RELEASES) break
        }
        return result
    }

    internal fun parseSha256Sums(raw: String): Ocs2Sha256Sums? {
        val values = HashMap<String, String>()
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val match = CHECKSUM_LINE.matchEntire(line) ?: return null
            val digest = match.groupValues[1].lowercase()
            val name = match.groupValues[2]
            if (values.put(name, digest) != null) return null
        }
        if (values.size != 2) return null
        val engine = values[ENGINE_ASSET] ?: return null
        val cxx = values[CXX_ASSET] ?: return null
        return Ocs2Sha256Sums(engine, cxx)
    }

    private fun parseCandidate(entry: JSONObject): ReleaseCandidate? {
        if (entry.optBoolean("draft", false) || entry.optBoolean("prerelease", false)) return null
        val tag = entry.optString("tag_name", "").trim()
        if (!TAG_PATTERN.matches(tag)) return null
        val rawName = if (entry.isNull("name")) "" else entry.optString("name", "").trim()
        val name = rawName.ifEmpty { tag }
        val assets = entry.optJSONArray("assets") ?: return null
        val engine = findAsset(assets, ENGINE_ASSET) ?: return null
        val cxx = findAsset(assets, CXX_ASSET) ?: return null
        val checksum = findAsset(assets, CHECKSUM_ASSET) ?: return null
        val engineUrl = engine.optString("browser_download_url", "").trim()
        val cxxUrl = cxx.optString("browser_download_url", "").trim()
        val checksumUrl = checksum.optString("browser_download_url", "").trim()
        if (!engineUrl.startsWith("https://") ||
            !cxxUrl.startsWith("https://") ||
            !checksumUrl.startsWith("https://")
        ) {
            return null
        }
        val engineDigest = when (val digest = parseAssetDigest(engine)) {
            AssetDigest.Absent -> null
            is AssetDigest.Sha256 -> digest.value
            AssetDigest.Invalid -> return null
        }
        val cxxDigest = when (val digest = parseAssetDigest(cxx)) {
            AssetDigest.Absent -> null
            is AssetDigest.Sha256 -> digest.value
            AssetDigest.Invalid -> return null
        }
        val publishedRaw = entry.optString("published_at", "").trim()
        val publishedAt = try {
            Instant.parse(publishedRaw)
        } catch (_: DateTimeParseException) {
            return null
        }
        return ReleaseCandidate(
            tag = tag,
            name = name,
            engineUrl = engineUrl,
            cxxUrl = cxxUrl,
            engineSize = assetSize(engine),
            cxxSize = assetSize(cxx),
            engineDigest = engineDigest,
            cxxDigest = cxxDigest,
            checksumUrl = checksumUrl,
            publishedAt = publishedAt,
        )
    }

    private fun findAsset(assets: JSONArray, name: String): JSONObject? {
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            if (asset.optString("name", "") == name) return asset
        }
        return null
    }

    private fun assetSize(asset: JSONObject): Long {
        if (!asset.has("size") || asset.isNull("size")) return 0L
        return asset.optLong("size", 0L).coerceIn(0L, MAX_DOWNLOAD_BYTES)
    }

    private fun parseAssetDigest(asset: JSONObject): AssetDigest {
        if (!asset.has("digest") || asset.isNull("digest")) return AssetDigest.Absent
        val raw = asset.optString("digest", "").trim()
        if (raw.isEmpty()) return AssetDigest.Absent
        val match = DIGEST_PATTERN.matchEntire(raw) ?: return AssetDigest.Invalid
        return AssetDigest.Sha256(match.groupValues[1].lowercase())
    }

    private data class ReleaseCandidate(
        val tag: String,
        val name: String,
        val engineUrl: String,
        val cxxUrl: String,
        val engineSize: Long,
        val cxxSize: Long,
        val engineDigest: String?,
        val cxxDigest: String?,
        val checksumUrl: String,
        val publishedAt: Instant,
    )

    private sealed interface AssetDigest {
        data object Absent : AssetDigest
        data class Sha256(val value: String) : AssetDigest
        data object Invalid : AssetDigest
    }
}
