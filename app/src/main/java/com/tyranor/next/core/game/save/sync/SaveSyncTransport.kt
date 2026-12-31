package com.tyranor.next.core.game.save.sync

import java.io.File

internal interface SaveSyncTransport : AutoCloseable {
    /** A transaction supplies its live admission check, including nested DAV requests. */
    fun setRequestAdmission(admit: suspend (() -> Unit) -> Unit) = Unit
    suspend fun list(game: RemoteSaveGame): List<RemoteSaveVersion>
    suspend fun download(game: RemoteSaveGame, remote: RemoteSaveVersion, destination: File)
    suspend fun upload(game: RemoteSaveGame, version: SaveVersion, source: File): SaveUploadResult
    suspend fun refresh(game: RemoteSaveGame, previous: RemoteSaveVersion, publication: SaveVersion, source: File): Long
    suspend fun verifyVersion(game: RemoteSaveGame, remote: RemoteSaveVersion): Boolean
    suspend fun discardCorruptPublication(
        game: RemoteSaveGame,
        remote: RemoteSaveVersion,
        beforeDelete: suspend () -> Unit = {},
    ): Boolean
    suspend fun delete(game: RemoteSaveGame, remote: RemoteSaveVersion)
    val batchDeletes: Boolean get() = false
    suspend fun deleteBatch(game: RemoteSaveGame, versions: List<RemoteSaveVersion>) {
        for (version in versions) delete(game, version)
    }
}

/** The same request-guard forwarding is used on Android and in service/HTTP regressions. */
internal class WebDavSaveSyncTransport(private val client: WebDavClient) : SaveSyncTransport {
    override fun setRequestAdmission(admit: suspend (() -> Unit) -> Unit) = client.setRequestAdmission(admit)
    override suspend fun list(game: RemoteSaveGame) = client.list(game)
    override suspend fun download(game: RemoteSaveGame, remote: RemoteSaveVersion, destination: File) = client.download(game, remote, destination)
    override suspend fun upload(game: RemoteSaveGame, version: SaveVersion, source: File) = client.upload(game, version, source)
    override suspend fun refresh(game: RemoteSaveGame, previous: RemoteSaveVersion, publication: SaveVersion, source: File) = client.refresh(game, previous, publication, source)
    override suspend fun verifyVersion(game: RemoteSaveGame, remote: RemoteSaveVersion) = client.verifyVersion(game, remote)
    override suspend fun discardCorruptPublication(game: RemoteSaveGame, remote: RemoteSaveVersion,
        beforeDelete: suspend () -> Unit) = client.discardCorruptPublication(game, remote, beforeDelete)
    override suspend fun delete(game: RemoteSaveGame, remote: RemoteSaveVersion) = client.delete(game, remote)
    override fun close() = client.close()
}
