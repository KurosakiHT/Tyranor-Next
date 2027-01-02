package com.tyranor.next.core.game.save.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Run explicitly with JUnitCore and a token on stdin. Never send credentials through Gradle. */
class GitHubPrivateRepositoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun publishReadRestoreAndPruneSyntheticSave() {
        val name = System.getenv("TYRANOR_PRIVATE_TEST_REPO").orEmpty()
        val id = System.getenv("TYRANOR_PRIVATE_TEST_ID")?.toLongOrNull() ?: 0L
        assumeTrue(name.isNotEmpty() && id > 0 && System.getenv("TYRANOR_TEST_WRITE") == "yes")
        val endpoint = GitHubEndpoint(GitHubClient.repository(name), checkNotNull(readLine()), id)
        val game = RemoteSaveGame("ONS", "Tyranor-323-synthetic")
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("slot.dat"))
            it.write(UUID.randomUUID().toString().toByteArray())
        }
        val hash = SaveContentHash.archive(zip)
        val now = System.currentTimeMillis()
        val original = SaveVersion(SaveVersionNames.createRemote(now, hash), hash, now, zip.length())
        val restored = original.copy(
            id = SaveVersionNames.createRemote(now + 1, hash, restored = true, previousCreatedAt = now),
            createdAt = now + 1, restored = true, previousCreatedAt = now,
        )
        runBlocking {
            val writer = GitHubClient(endpoint)
            assertEquals(id, writer.prepare(create = false).id)
            writer.prepare(create = true)
            GitHubSaveSyncTransport(writer, temp.root).use { first ->
                assertTrue(first.upload(game, original, zip).uploaded)
                assertTrue(first.verifyVersion(game, first.list(game).single { it.name == original.id }))
                GitHubSaveSyncTransport(GitHubClient(endpoint), temp.root).use { second ->
                    val source = second.list(game).single { it.name == original.id }
                    val downloaded = temp.newFile()
                    second.download(game, source, downloaded)
                    assertEquals(hash, SaveContentHash.archive(downloaded))
                    second.refresh(game, source, restored, downloaded)
                    val replacement = second.list(game).single { it.name == restored.id }
                    assertEquals(source.blobId, replacement.blobId)
                    assertTrue(second.verifyVersion(game, replacement))
                    // Only remove the exact object created during this test.
                    second.delete(game, source)
                }
                val final = first.list(game).single { it.contentHash == hash }
                assertEquals(restored.id, final.name)
                assertEquals(now, final.previousCreatedAt)
                assertTrue(first.verifyVersion(game, final))
            }
        }
    }
}
