package com.tyranor.next.core.game.save.sync

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One instance per sync operation. Only immutable Git trees are cached between games. */
internal class GitHubSaveSyncTransport(
    private val api: GitHubClient,
    private val cache: File,
) : SaveSyncTransport {
    private data class Snapshot(val head: String, val root: String, val versions: List<RemoteSaveVersion>)

    private var listed: Snapshot? = null
    private var rootCommit: Pair<String, String>? = null
    private val trees = linkedMapOf<String, Map<String, JSONObject>>()

    override fun setRequestAdmission(admit: suspend (() -> Unit) -> Unit) {
        api.admit = admit
    }

    private suspend fun tree(id: String): Map<String, JSONObject> {
        trees[id]?.let { return it }
        val response = api.get("/git/trees/$id")
        if (response.optBoolean("truncated", true) || response.sha() != id) invalid()
        val entries = response.getJSONArray("tree")
        val files = mutableMapOf<String, JSONObject>()
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            if (files.put(entry.getString("path"), entry) != null) invalid()
        }
        if (trees.size >= 8) trees.remove(trees.keys.first())
        trees[id] = files
        return files
    }

    private fun folder(game: RemoteSaveGame) = listOf("TYN-saves", game.engine, game.folderName)

    private suspend fun snapshot(game: RemoteSaveGame): Snapshot {
        api.inspect()
        val head = api.head()
        val root = rootCommit?.takeIf { it.first == head }?.second
            ?: api.get("/git/commits/$head").getJSONObject("tree").sha().also { rootCommit = head to it }
        var id = root
        for (part in folder(game)) {
            val entry = tree(id)[part] ?: return Snapshot(head, root, emptyList())
            if (entry.getString("type") != "tree") invalid()
            id = entry.sha()
        }
        val latest = System.currentTimeMillis() + 86_400_000L
        val versions = tree(id).mapNotNull { (name, entry) ->
            val parsed = SaveVersionNames.parse(name) ?: return@mapNotNull null
            if (entry.getString("mode") != "100644" || entry.getString("type") != "blob" ||
                parsed.createdAt !in 0..latest
            ) invalid()
            val size = entry.getLong("size")
            if (size < 0) invalid()
            val blob = entry.sha()
            parsed.copy(size = size, blobId = blob, etag = "\"$blob\"")
        }
        return Snapshot(head, root, versions)
    }

    override suspend fun list(game: RemoteSaveGame): List<RemoteSaveVersion> =
        snapshot(game).also { listed = it }.versions

    override suspend fun download(game: RemoteSaveGame, remote: RemoteSaveVersion, destination: File) {
        api.download(remote.blobId ?: invalid(), remote.size, destination)
    }

    override suspend fun verifyVersion(game: RemoteSaveGame, remote: RemoteSaveVersion): Boolean {
        val file = SaveSyncTemporaryFiles.create("github_verify_", ".zip", cache)
        try {
            download(game, remote, file)
            val job = currentCoroutineContext()
            return SaveContentHash.archive(file) { job.ensureActive() } == remote.contentHash
        } catch (failure: SaveSyncException) {
            if (failure.code == SaveSyncError.CORRUPT_ARCHIVE) return false
            throw failure
        } finally {
            SaveSyncTemporaryFiles.release(file)
        }
    }

    private fun change(game: RemoteSaveGame, name: String, blob: String?): JSONObject {
        if (SaveVersionNames.parse(name) == null) invalid()
        return JSONObject().put("path", (folder(game) + name).joinToString("/"))
            .put("mode", "100644").put("type", "blob").put("sha", blob ?: JSONObject.NULL)
    }

    private suspend fun commit(base: Snapshot, changes: JSONArray): String {
        val tree = api.post("/git/trees", JSONObject().put("base_tree", base.root).put("tree", changes)).sha()
        val commit = api.post("/git/commits", JSONObject().put("message", "Sync Tyranor saves")
            .put("tree", tree).put("parents", JSONArray().put(base.head))).sha()
        api.inspect()
        api.post("/git/refs/heads/$SAVE_BRANCH", JSONObject().put("sha", commit).put("force", false), "PATCH")
        return commit
    }

    override suspend fun upload(game: RemoteSaveGame, version: SaveVersion, source: File) =
        publish(game, version, source, null)

    override suspend fun refresh(
        game: RemoteSaveGame,
        previous: RemoteSaveVersion,
        publication: SaveVersion,
        source: File,
    ): Long {
        val reusable = previous.takeIf { it.contentHash == publication.contentHash && verifyVersion(game, it) }
        return publish(game, publication, source, reusable).size
    }

    private suspend fun publish(
        game: RemoteSaveGame,
        version: SaveVersion,
        source: File,
        reusable: RemoteSaveVersion?,
    ): SaveUploadResult = writes.withLock {
        val parsed = SaveVersionNames.parse(version.id) ?: invalid()
        if (parsed.contentHash != version.contentHash || parsed.createdAt != version.createdAt) invalid()
        var blob = reusable?.blobId
        repeat(4) {
            val base = snapshot(game)
            val existing = base.versions.firstOrNull { it.name == version.id }
            if (existing != null) {
                if (!verifyVersion(game, existing)) throw SaveSyncException(SaveSyncError.CORRUPT_ARCHIVE)
                return@withLock SaveUploadResult(false, existing.size)
            }
            if (!version.restored) {
                val concurrent = base.versions.filter { it.contentHash == version.contentHash }.maxByOrNull { it.createdAt }
                if (concurrent != null && verifyVersion(game, concurrent)) {
                    return@withLock SaveUploadResult(false, concurrent.size, concurrent.name)
                }
            }
            val id = blob ?: api.blob(source).also { blob = it }
            try {
                commit(base, JSONArray().put(change(game, version.id, id)))
                return@withLock SaveUploadResult(true, reusable?.size ?: source.length())
            } catch (failure: SaveSyncException) {
                if (failure.status !in listOf(409, 422) || api.head() == base.head) throw failure
            }
        }
        throw SaveSyncException(SaveSyncError.GITHUB_CONFLICT)
    }

    override suspend fun discardCorruptPublication(
        game: RemoteSaveGame,
        remote: RemoteSaveVersion,
        beforeDelete: suspend () -> Unit,
    ): Boolean {
        if (verifyVersion(game, remote)) return false
        beforeDelete()
        delete(game, remote)
        return true
    }

    override suspend fun delete(game: RemoteSaveGame, remote: RemoteSaveVersion) = deleteBatch(game, listOf(remote))

    override val batchDeletes = true

    override suspend fun deleteBatch(game: RemoteSaveGame, versions: List<RemoteSaveVersion>) {
        if (versions.isEmpty()) return
        writes.withLock {
            // A changed head invalidates the entire prune plan, including the verified replacement.
            val base = listed ?: invalid()
            api.inspect()
            if (api.head() != base.head) throw SaveSyncException(SaveSyncError.LOCAL_STATE_CHANGED)
            val changes = JSONArray()
            for (version in versions) {
                if (version.blobId == null || version !in base.versions) invalid()
                changes.put(change(game, version.name, null))
            }
            try {
                commit(base, changes)
            } catch (failure: SaveSyncException) {
                if (failure.status !in listOf(409, 422) || api.head() == base.head) throw failure
                // Restart the entire synchronization to recompute retention against the newer tree.
                throw SaveSyncException(SaveSyncError.LOCAL_STATE_CHANGED)
            }
            val updated = snapshot(game)
            if (updated.versions != base.versions - versions.toSet()) throw SaveSyncException(SaveSyncError.LOCAL_STATE_CHANGED)
            listed = updated
        }
    }

    override fun close() {
        trees.clear()
    }

    companion object {
        private val writes = Mutex()
        private fun invalid(): Nothing = throw SaveSyncException(SaveSyncError.INVALID_RESPONSE)
    }
}
