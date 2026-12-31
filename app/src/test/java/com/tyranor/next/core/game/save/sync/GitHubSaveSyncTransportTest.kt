package com.tyranor.next.core.game.save.sync

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GitHubSaveSyncTransportTest {
    @get:Rule val temp = TemporaryFolder()
    private val endpoint = GitHubEndpoint("owner/saves", "secret-token", 123)
    private val game = RemoteSaveGame("ONS", "game")

    @Test fun legacyAndModernConfigurationsKeepIndependentCredentials() {
        val old = JSONObject().put("url", "https://example.org/dav").put("username", "player")
            .put("password", "password").put("limit", 11).put("mode", "BIDIRECTIONAL")
        val dav = SaveSyncSettingsStore.decode(old, true, 4, 0)
        assertEquals(SaveSyncProvider.WEBDAV, dav.provider)
        assertEquals(20, dav.remoteLimit)
        assertTrue(dav.owns(JSONObject()))
        val github = dav.copy(github = endpoint, provider = SaveSyncProvider.GITHUB, targetGeneration = 1)
        assertFalse(github.owns(JSONObject()))
        assertEquals(github, SaveSyncSettingsStore.decode(SaveSyncSettingsStore.encode(github), true, 4, 1))
        assertEquals(github.target, github.copy(github = endpoint.copy(token = "changed")).target)
        assertFalse(github.target == github.copy(github = endpoint.copy(id = 456)).target)
        assertFalse(github.toString().contains("secret-token"))
        assertFalse(endpoint.toString().contains("secret-token"))
        assertThrows(SaveSyncException::class.java) {
            SaveSyncSettingsStore.decode(old.put("format", 99), true, 0, 0)
        }
    }

    @Test fun repositoryNamesAreNotArbitraryUrls() {
        assertEquals("user/repo", GitHubClient.repository("https://github.com/user/repo.git/"))
        listOf("evil.example/user/repo", "https://github.com@evil.org/user/repo", "user/..",
            "user/name?token=1", "user/name%2fextra", "user/name#main", "user/repo/extra").forEach {
            assertThrows(SaveSyncException::class.java) { GitHubClient.repository(it) }
        }
    }

    // Opt-in live check. No credentials, writes, redirects or test repository in the app.
    @Test fun publicRepositoryIsRejectedBeforeAnyWrite() {
        val name = System.getenv("TYRANOR_PUBLIC_REPO").orEmpty()
        assumeTrue(name.isNotEmpty())
        val http = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            check(request.method == "GET" && request.url.encodedPath == "/repos/$name")
            chain.proceed(request.newBuilder().removeHeader("Authorization").build())
        }.build()
        val client = GitHubClient(GitHubEndpoint(name, "unused", 0), http)
        assertError(SaveSyncError.GITHUB_PRIVATE) { client.prepare(true) }
    }

    @Test fun onlyConfirmationMayCreateTheDedicatedBranch() = runBlocking {
        val repo = Repository()
        repo.branchExists = false
        assertEquals(endpoint.id, repo.client.prepare(false).id)
        assertTrue(repo.writes.isEmpty())
        repo.client.prepare(true)
        assertEquals(listOf("POST /git/refs"), repo.writes)
        repo.client.prepare(true)
        assertEquals(1, repo.writes.size)
    }

    @Test fun emptyRepositoryAndProtectedDefaultBranchAreNotModified() {
        val repo = Repository()
        repo.branchExists = false
        repo.empty = true
        assertError(SaveSyncError.GITHUB_BRANCH) { repo.client.prepare(true) }
        repo.empty = false
        repo.defaultBranch = SAVE_BRANCH
        assertError(SaveSyncError.GITHUB_BRANCH) { repo.client.prepare(true) }
        assertTrue(repo.writes.isEmpty())
    }

    @Test fun publicOrRecreatedRepositoryAndTruncatedTreeFailClosed() {
        val repo = Repository()
        repo.isPrivate = false
        assertError(SaveSyncError.GITHUB_PRIVATE) { repo.client.prepare(true) }
        repo.isPrivate = true
        repo.repositoryId++
        assertError(SaveSyncError.GITHUB_ACCESS) { repo.transport.list(game) }
        repo.repositoryId--
        repo.truncated = true
        assertError(SaveSyncError.INVALID_RESPONSE) { repo.transport.list(game) }
        assertTrue(repo.writes.isEmpty())
    }

    @Test fun rateAndPermissionErrorsAreDistinct() {
        val repo = Repository()
        repo.status = 403
        assertError(SaveSyncError.GITHUB_ACCESS) { repo.client.inspect() }
        repo.status = 401
        assertError(SaveSyncError.AUTHENTICATION) { repo.client.inspect() }
        repo.status = 429
        assertError(SaveSyncError.GITHUB_RATE) { repo.client.inspect() }
        repo.status = 200
        assertError(SaveSyncError.GITHUB_RATE) { repo.client.inspect() }
        assertEquals(3, repo.requests)
    }

    @Test fun uploadRetriesFromNewHeadAndRestoredVersionReusesVerifiedBlob() = runBlocking {
        val repo = Repository()
        repo.conflicts = 1
        val zip = archive()
        val hash = SaveContentHash.archive(zip)
        val version = SaveVersion(SaveVersionNames.createRemote(1000, hash), hash, 1000, zip.length())
        val transport = repo.transport
        var admissions = 0
        transport.setRequestAdmission { admissions++; it() }
        assertTrue(transport.upload(game, version, zip).uploaded)
        assertEquals(2, repo.patches)
        assertArrayEquals(zip.readBytes(), repo.content)
        assertFalse(transport.upload(game, version, zip).uploaded)
        val concurrent = version.copy(createdAt = 1100, id = SaveVersionNames.createRemote(1100, hash))
        val duplicate = transport.upload(game, concurrent, zip)
        assertFalse(duplicate.uploaded)
        assertEquals(version.id, duplicate.existingName)
        assertEquals(2, repo.patches)
        val remote = transport.list(game).single()
        assertTrue(transport.verifyVersion(game, remote))
        val restored = version.copy(id = SaveVersionNames.createRemote(2000, hash, restored = true, previousCreatedAt = 1000),
            createdAt = 2000, restored = true, previousCreatedAt = 1000)
        transport.refresh(game, remote, restored, zip)
        assertEquals(1, repo.writes.count { it == "POST /git/blobs" })
        assertEquals(2, transport.list(game).size)
        transport.delete(game, remote)
        assertEquals(restored.id, transport.list(game).single().name)
        assertEquals(admissions, repo.requests)
    }

    @Test fun truncatedOrAlteredResponseNeverAuthorizesDeletingTheSource() = runBlocking {
        val repo = Repository()
        val zip = archive()
        val hash = SaveContentHash.archive(zip)
        repo.transport.upload(game, SaveVersion(SaveVersionNames.createRemote(1000, hash), hash, 1000, zip.length()), zip)
        val remote = repo.transport.list(game).single()
        val original = repo.content
        for (bytes in listOf(original.copyOf(2), ByteArray(original.size))) {
            repo.content = bytes
            assertError(SaveSyncError.INVALID_RESPONSE) { repo.transport.discardCorruptPublication(game, remote) }
        }
        repo.content = original
        repo.head++
        assertError(SaveSyncError.LOCAL_STATE_CHANGED) { repo.transport.delete(game, remote) }
        assertEquals(1, repo.patches)
    }

    @Test fun overLimitAndPersistentContentionHaveBoundedCost() {
        val repo = Repository()
        val zip = archive()
        val hash = SaveContentHash.archive(zip)
        val version = SaveVersion(SaveVersionNames.createRemote(1000, hash), hash, 1000, zip.length())
        repo.conflicts = 10
        assertError(SaveSyncError.GITHUB_CONFLICT) { repo.transport.upload(game, version, zip) }
        assertEquals(4, repo.patches)
        java.io.RandomAccessFile(zip, "rw").use { it.setLength(GITHUB_MAX_ZIP + 1) }
        assertError(SaveSyncError.GITHUB_LIMIT) { repo.client.blob(zip) }
        assertEquals(1, repo.writes.count { it == "POST /git/blobs" })
    }

    private fun archive() = temp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("save.dat"))
            it.write("progress".toByteArray())
        }
    }

    private fun assertError(expected: SaveSyncError, action: suspend () -> Unit) {
        val failure = assertThrows(SaveSyncException::class.java) { runBlocking { action() } }
        assertEquals(expected, failure.code)
    }

    private inner class Repository {
        var isPrivate = true
        var branchExists = true
        var empty = false
        var defaultBranch = "main"
        var repositoryId = endpoint.id
        var truncated = false
        var head = 1
        var status = 200
        var requests = 0
        var conflicts = 0
        var patches = 0
        var content = byteArrayOf()
        val writes = mutableListOf<String>()
        private val files = linkedMapOf<String, String>()
        private var changes = JSONArray()
        private fun id(value: Int) = value.toString().padStart(40, '0')
        private fun treeId(level: Int) = id(head * 10 + level)
        val client = GitHubClient(endpoint, OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build())
        val transport = GitHubSaveSyncTransport(client, temp.root)

        private fun reply(request: Request): Response {
            requests++
            val path = request.url.encodedPath.removePrefix("/repos/owner/saves")
            val key = "${request.method} $path"
            val body = request.body?.let { body ->
                writes.add(key)
                val buffer = Buffer()
                body.writeTo(buffer)
                check(buffer.size == body.contentLength())
                JSONObject(buffer.readUtf8())
            } ?: JSONObject()
            fun response(value: Any, code: Int = status): Response {
                val bytes = if (value is ByteArray) value else value.toString().toByteArray()
                return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                    .message("test").body(bytes.toResponseBody()).build()
            }
            val data = JSONObject()
            when (key) {
                "GET " -> data.put("id", repositoryId).put("private", isPrivate).put("archived", false)
                    .put("default_branch", defaultBranch)
                "GET /git/ref/heads/$SAVE_BRANCH" -> {
                    if (!branchExists) return response(data, 404)
                    data.put("object", JSONObject().put("sha", id(head)))
                }
                "GET /git/ref/heads/main" -> {
                    if (empty) return response(data, 409)
                    data.put("object", JSONObject().put("sha", id(head)))
                }
                "POST /git/refs" -> {
                    check(body.getString("ref") == "refs/heads/$SAVE_BRANCH")
                    check(body.getString("sha") == id(head))
                    branchExists = true
                }
                "GET /git/commits/${id(head)}" -> data.put("tree", JSONObject().put("sha", treeId(0)))
                "POST /git/blobs" -> {
                    content = Base64.getDecoder().decode(body.getString("content"))
                    val sha = MessageDigest.getInstance("SHA-1").digest("blob ${content.size}\u0000".toByteArray() + content)
                    data.put("sha", sha.joinToString("") { "%02x".format(it) })
                }
                "POST /git/trees" -> {
                    check(body.getString("base_tree") == treeId(0))
                    changes = body.getJSONArray("tree")
                    data.put("sha", treeId(5))
                }
                "POST /git/commits" -> {
                    check(body.getJSONArray("parents").getString(0) == id(head))
                    data.put("sha", id(head + 1))
                }
                "PATCH /git/refs/heads/$SAVE_BRANCH" -> {
                    check(!body.getBoolean("force"))
                    patches++
                    head++
                    if (conflicts-- > 0) return response(data, 422)
                    for (i in 0 until changes.length()) {
                        val change = changes.getJSONObject(i)
                        val name = change.getString("path").substringAfterLast('/')
                        if (change.isNull("sha")) files.remove(name) else files[name] = change.getString("sha")
                    }
                }
                else -> {
                    if (path.startsWith("/git/blobs/")) return response(content)
                    val level = (0..3).single { path == "/git/trees/${treeId(it)}" }
                    val entries = JSONArray()
                    if (level == 3) {
                        files.forEach { (name, sha) ->
                            entries.put(JSONObject().put("path", name).put("sha", sha).put("type", "blob")
                                .put("size", content.size).put("mode", "100644"))
                        }
                    } else {
                        entries.put(JSONObject().put("path", listOf("TYN-saves", game.engine, game.folderName)[level])
                            .put("type", "tree").put("sha", treeId(level + 1)))
                    }
                    data.put("tree", entries).put("sha", treeId(level)).put("truncated", truncated)
                }
            }
            return response(data)
        }
    }
}
