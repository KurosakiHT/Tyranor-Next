package com.tyranor.next.core.game.save.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val SAVE_BRANCH = "tyranor-saves"
internal const val GITHUB_MAX_ZIP = 90L * 1024 * 1024
private val JSON_TYPE = "application/json".toMediaType()

internal class GitHubClient(
    private val endpoint: GitHubEndpoint,
    private val http: OkHttpClient = sharedHttp,
) {
    var admit: suspend (() -> Unit) -> Unit = { it() }
    private val cooldowns = if (http === sharedHttp) sharedCooldowns else java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val base = "https://api.github.com/repos/" + repository(endpoint.repository)

    init {
        if (endpoint.token.isBlank() || endpoint.token.any { it.code !in 33..126 }) {
            throw SaveSyncException(SaveSyncError.INVALID_CONFIG)
        }
    }

    suspend fun inspect(): JSONObject {
        val info = get("")
        if (!info.getBoolean("private") || info.optString("visibility", "private") != "private") {
            throw SaveSyncException(SaveSyncError.GITHUB_PRIVATE)
        }
        if (info.optString("default_branch") == SAVE_BRANCH) throw SaveSyncException(SaveSyncError.GITHUB_BRANCH)
        if (info.getBoolean("archived") || info.optBoolean("disabled") ||
            info.getLong("id") <= 0 || (endpoint.id != 0L && info.getLong("id") != endpoint.id)
        ) throw SaveSyncException(SaveSyncError.GITHUB_ACCESS)
        return info
    }

    suspend fun head(): String = get("/git/ref/heads/$SAVE_BRANCH").getJSONObject("object").sha()

    suspend fun prepare(create: Boolean): GitHubEndpoint {
        val info = inspect()
        try {
            head()
        } catch (failure: SaveSyncException) {
            if (failure.status != 404 && failure.status != 409) throw failure
            val branch = info.getString("default_branch")
            val encoded = okhttp3.HttpUrl.Builder().scheme("https").host("api.github.com")
                .addPathSegments(branch).build().encodedPath
            val initial = try {
                get("/git/ref/heads$encoded").getJSONObject("object").sha()
            } catch (empty: SaveSyncException) {
                if (empty.status != 404 && empty.status != 409) throw empty
                throw SaveSyncException(SaveSyncError.GITHUB_BRANCH)
            }
            if (create) {
                inspect()
                try {
                    post("/git/refs", JSONObject().put("ref", "refs/heads/$SAVE_BRANCH").put("sha", initial))
                } catch (conflict: SaveSyncException) {
                    if (conflict.status != 422 && conflict.status != 409) throw conflict
                }
                head()
            }
        }
        return endpoint.copy(id = info.getLong("id"), sizeKiB = info.optLong("size", -1).takeIf { it >= 0 })
    }

    suspend fun get(path: String) = json(path, "GET", null)

    suspend fun post(path: String, data: JSONObject, method: String = "POST") =
        json(path, method, data.toString().toRequestBody(JSON_TYPE))

    suspend fun blob(file: File): String {
        val length = file.length()
        if (length !in 1..GITHUB_MAX_ZIP) throw SaveSyncException(SaveSyncError.GITHUB_LIMIT)
        val prefix = "{\"encoding\":\"base64\",\"content\":\""
        val body = object : RequestBody() {
            override fun contentType() = JSON_TYPE
            override fun contentLength() = prefix.length + 4 * ((length + 2) / 3) + 2
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(prefix)
                val output = object : FilterOutputStream(sink.outputStream()) {
                    override fun write(bytes: ByteArray, offset: Int, count: Int) = out.write(bytes, offset, count)
                    override fun close() = flush()
                }
                Base64.getEncoder().wrap(output).use { encoded ->
                    file.inputStream().use { input ->
                        if (input.copyTo(encoded) != length) throw SaveSyncException(SaveSyncError.LOCAL_STATE_CHANGED)
                    }
                }
                sink.writeUtf8("\"}")
            }
        }
        return json("/git/blobs", "POST", body).sha()
    }

    private suspend fun json(path: String, method: String, body: RequestBody?): JSONObject =
        exchange(path, method, body) { response ->
            val source = response.body.source()
            if (source.request(8L * 1024 * 1024 + 1)) throw SaveSyncException(SaveSyncError.INVALID_RESPONSE)
            JSONObject(source.readUtf8())
        }

    suspend fun download(sha: String, length: Long, file: File) {
        if (length !in 0..GITHUB_MAX_ZIP) throw SaveSyncException(SaveSyncError.GITHUB_LIMIT)
        val directory = checkNotNull(file.parentFile)
        requireSaveSyncTransientSpace(length, directory)
        exchange("/git/blobs/$sha", "GET", null, raw = true) { response ->
            val input = response.body.byteStream()
            val buffer = ByteArray(32768)
            val digest = java.security.MessageDigest.getInstance("SHA-1")
            digest.update("blob $length\u0000".toByteArray())
            var total = 0L
            runSaveSyncStorageOperation(directory, length) { file.outputStream() }.use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > length) throw SaveSyncException(SaveSyncError.INVALID_RESPONSE)
                    digest.update(buffer, 0, read)
                    runSaveSyncStorageOperation(directory, length - total) { output.write(buffer, 0, read) }
                }
            }
            if (total != length || digest.digest().joinToString("") { "%02x".format(it) } != sha) {
                throw SaveSyncException(SaveSyncError.INVALID_RESPONSE)
            }
        }
    }

    // Dispatch under the transaction guard, then release it before waiting for network I/O.
    private suspend fun <T> exchange(
        path: String,
        method: String,
        body: RequestBody?,
        raw: Boolean = false,
        consume: (Response) -> T,
    ): T {
        if (System.currentTimeMillis() < (cooldowns[endpoint.id] ?: 0L)) throw SaveSyncException(SaveSyncError.GITHUB_RATE)
        val request = Request.Builder().url(base + path).method(method, body)
            .header("Authorization", "Bearer ${endpoint.token}")
            .header("Accept", if (raw) "application/vnd.github.raw+json" else "application/vnd.github+json")
            .build()
        val call = http.newCall(request)
        val result = CompletableDeferred<T>()
        val context = currentCoroutineContext()
        var dispatched = false
        val callback = object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.completeExceptionally(e as? SaveSyncException ?: SaveSyncException(SaveSyncError.NETWORK))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) {
                            val error = when {
                                it.code == 401 -> SaveSyncError.AUTHENTICATION
                                it.code == 429 || it.code == 403 && (it.header("Retry-After") != null ||
                                    it.header("X-RateLimit-Remaining") == "0") -> SaveSyncError.GITHUB_RATE
                                it.code == 403 || it.code == 404 -> SaveSyncError.GITHUB_ACCESS
                                it.code == 409 || it.code == 422 -> SaveSyncError.GITHUB_BRANCH
                                it.code >= 500 -> SaveSyncError.SERVER
                                else -> SaveSyncError.INVALID_RESPONSE
                            }
                            if (error == SaveSyncError.GITHUB_RATE) {
                                val now = System.currentTimeMillis()
                                val retry = it.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 86400L)
                                val reset = it.header("X-RateLimit-Reset")?.toLongOrNull()
                                cooldowns[endpoint.id] = retry?.let { seconds -> now + seconds * 1000 }
                                    ?: reset?.let { seconds -> seconds * 1000 } ?: now + 60_000
                            }
                            throw SaveSyncException(error, it.code)
                        }
                        result.complete(consume(it))
                    }
                } catch (e: Exception) {
                    result.completeExceptionally(when (e) {
                        is SaveSyncException -> e
                        is IOException -> SaveSyncException(SaveSyncError.NETWORK)
                        else -> SaveSyncException(SaveSyncError.INVALID_RESPONSE)
                    })
                }
            }
        }
        try {
            admit {
                context.ensureActive()
                call.enqueue(callback)
                dispatched = true
            }
            return result.await()
        } finally {
            if (dispatched && !result.isCompleted) {
                call.cancel()
                // The temporary destination must outlive the response consumer.
                withContext(NonCancellable) { result.join() }
            }
        }
    }

    companion object {
        private val sharedCooldowns = java.util.concurrent.ConcurrentHashMap<Long, Long>()

        fun remainingCooldown(id: Long): Long =
            ((sharedCooldowns[id] ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0L)

        private val sharedHttp by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(10, TimeUnit.MINUTES)
                .readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
        }

        fun repository(input: String): String {
            val value = input.trim().removePrefix("https://github.com/").removeSuffix("/").removeSuffix(".git")
            if (!Regex("[A-Za-z0-9-]{1,39}/[A-Za-z0-9_.-]{1,100}").matches(value) ||
                value.substringAfter('/') in setOf(".", "..")
            ) throw SaveSyncException(SaveSyncError.INVALID_CONFIG)
            return value
        }
    }
}

internal fun JSONObject.sha(): String = optString("sha").takeIf { it.matches(Regex("[0-9a-f]{40}")) }
    ?: throw SaveSyncException(SaveSyncError.INVALID_RESPONSE)
