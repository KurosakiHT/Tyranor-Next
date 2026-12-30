package com.tyranor.next.core.engine.ocs2

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ENGINE_ASSET = "libcs2_player_android.so"
private const val CXX_ASSET = "libc++_shared.so"
private val ENGINE_SHA = "a".repeat(64)
private val CXX_SHA = "b".repeat(64)

private fun assetJson(
    name: String,
    url: String,
    size: Long = 100L,
    digest: String? = "sha256:$ENGINE_SHA",
    includeDigest: Boolean = true,
): String {
    val digestPart = if (includeDigest) {
        val value = digest?.let { "\"$it\"" } ?: "null"
        ""","digest":$value"""
    } else {
        ""
    }
    return """{"name":"$name","browser_download_url":"$url","size":$size$digestPart}"""
}

private fun releaseJson(
    tag: String = "native-arm64-aaaaaaa-1",
    publishedAt: String = "2026-12-25T00:00:00Z",
    name: String? = null,
    draft: Boolean = false,
    prerelease: Boolean = false,
    engineDigest: String? = "sha256:$ENGINE_SHA",
    cxxDigest: String? = "sha256:$CXX_SHA",
    engineUrl: String = "https://example.test/$tag/$ENGINE_ASSET",
    cxxUrl: String = "https://example.test/$tag/$CXX_ASSET",
    checksumUrl: String = "https://example.test/$tag/SHA256SUMS",
    engineAsset: String = assetJson(ENGINE_ASSET, engineUrl, 100L, engineDigest),
    cxxAsset: String = assetJson(CXX_ASSET, cxxUrl, 50L, cxxDigest),
    checksumAsset: String = assetJson("SHA256SUMS", checksumUrl, 10L, digest = null),
    includeEngineAsset: Boolean = true,
    includeCxxAsset: Boolean = true,
    includeChecksumAsset: Boolean = true,
): String {
    val assets = listOfNotNull(
        engineAsset.takeIf { includeEngineAsset },
        cxxAsset.takeIf { includeCxxAsset },
        checksumAsset.takeIf { includeChecksumAsset },
    ).joinToString(",")
    val namePart = name?.let { ""","name":"$it"""" } ?: ""
    return """{"tag_name":"$tag"$namePart,"published_at":"$publishedAt","draft":$draft,"prerelease":$prerelease,"assets":[$assets]}"""
}

private fun sumsText(
    engineSha: String = ENGINE_SHA,
    cxxSha: String = CXX_SHA,
    separator: String = "  ",
): String = "$engineSha$separator$ENGINE_ASSET\n$cxxSha$separator$CXX_ASSET\n"

private fun checksumUrl(tag: String): String = "https://example.test/$tag/SHA256SUMS"

private fun kernelRelease(
    tag: String = "native-arm64-aaaaaaa-1",
    name: String = tag,
    engineSha256: String = ENGINE_SHA,
    cxxSha256: String = CXX_SHA,
    engineUrl: String = "https://example.test/$tag/$ENGINE_ASSET",
    cxxUrl: String = "https://example.test/$tag/$CXX_ASSET",
    engineSize: Long = 100L,
    cxxSize: Long = 50L,
): Ocs2KernelRelease = Ocs2KernelRelease(
    tag = tag,
    name = name,
    engineSha256 = engineSha256,
    cxxSha256 = cxxSha256,
    engineUrl = engineUrl,
    cxxUrl = cxxUrl,
    engineSize = engineSize,
    cxxSize = cxxSize,
)

class Ocs2KernelManagerTest {
    @Test
    fun acceptsStableVersionsAlongsideLegacyTags() {
        val raw = listOf("v1.0.10", "v01.0.1", "v1.2", "v1.2.3-beta", "v1.0.1/..", "native-arm64-aaaaaaa-1")
            .joinToString(",", "[", "]") { releaseJson(tag = it) }
        val releases = Ocs2KernelManager.parseKernelReleases(raw) { sumsText() }
        assertEquals(setOf("v1.0.10", "native-arm64-aaaaaaa-1"), releases.map { it.tag }.toSet())
        releases.forEach { assertEquals(null, Ocs2KernelManager.validateRelease(it)) }
    }

    @Test
    fun keepsLatestThreeValidReleasesSortedByPublishedAt() {
        val raw = listOf(
            releaseJson(tag = "native-arm64-aaaaaaa-1", publishedAt = "2026-12-20T00:00:00Z"),
            releaseJson(tag = "native-arm64-bbbbbbb-2", publishedAt = "2026-12-24T00:00:00Z"),
            releaseJson(tag = "native-arm64-ccccccc-3", publishedAt = "2026-12-22T00:00:00Z"),
            releaseJson(tag = "native-arm64-ddddddd-4", publishedAt = "2026-12-23T00:00:00Z"),
            releaseJson(tag = "native-arm64-eeeeeee-5", publishedAt = "2026-12-21T00:00:00Z"),
            releaseJson(tag = "native-arm64-fffffff-6", publishedAt = "not-a-date"),
        ).joinToString(",", "[", "]")

        val releases = Ocs2KernelManager.parseKernelReleases(raw) { sumsText() }

        assertEquals(
            listOf(
                "native-arm64-bbbbbbb-2",
                "native-arm64-ddddddd-4",
                "native-arm64-ccccccc-3",
            ),
            releases.map { it.tag },
        )
        val newest = releases.first()
        assertEquals(ENGINE_SHA, newest.engineSha256)
        assertEquals(CXX_SHA, newest.cxxSha256)
        assertEquals(
            "https://example.test/native-arm64-bbbbbbb-2/$ENGINE_ASSET",
            newest.engineUrl,
        )
        assertEquals(
            "https://example.test/native-arm64-bbbbbbb-2/$CXX_ASSET",
            newest.cxxUrl,
        )
        assertEquals(100L, newest.engineSize)
        assertEquals(50L, newest.cxxSize)
    }

    @Test
    fun usesReleaseTitleAsDisplayNameAndFallsBackToTag() {
        val raw = listOf(
            releaseJson(
                tag = "native-arm64-aaaaaaa-1",
                name = "  v1.0.1  ",
                publishedAt = "2026-12-24T00:00:00Z",
            ),
            releaseJson(
                tag = "native-arm64-bbbbbbb-2",
                name = "   ",
                publishedAt = "2026-12-23T00:00:00Z",
            ),
            releaseJson(
                tag = "native-arm64-ccccccc-3",
                publishedAt = "2026-12-22T00:00:00Z",
            ),
        ).joinToString(",", "[", "]")

        val releases = Ocs2KernelManager.parseKernelReleases(raw) { sumsText() }

        assertEquals(
            listOf("v1.0.1", "native-arm64-bbbbbbb-2", "native-arm64-ccccccc-3"),
            releases.map { it.name },
        )
    }

    @Test
    fun skipsDraftsPrereleasesBadTagsAndInvalidAssets() {
        val raw = listOf(
            releaseJson(tag = "native-arm64-aaaaaaa-1", draft = true),
            releaseJson(tag = "native-arm64-bbbbbbb-2", prerelease = true),
            releaseJson(tag = "native-arm64-CCCCCCC-3"),
            releaseJson(tag = "native-arm64-ccccccc-4", includeEngineAsset = false),
            releaseJson(tag = "native-arm64-ddddddd-5", includeCxxAsset = false),
            releaseJson(tag = "native-arm64-eeeeeee-6", includeChecksumAsset = false),
            releaseJson(tag = "native-arm64-fffffff-7", engineUrl = "http://example.test/engine.so"),
            releaseJson(tag = "native-arm64-aaaaaaa-8", cxxUrl = "http://example.test/cxx.so"),
            releaseJson(tag = "native-arm64-bbbbbbb-9", checksumUrl = "http://example.test/SHA256SUMS"),
            releaseJson(
                tag = "native-arm64-ccccccc-10",
                engineDigest = "sha256:" + "c".repeat(64),
            ),
            releaseJson(
                tag = "native-arm64-ddddddd-11",
                cxxDigest = "sha256:" + "d".repeat(64),
            ),
            releaseJson(
                tag = "native-arm64-eeeeeee-12",
                engineDigest = "md5:" + "a".repeat(32),
            ),
            releaseJson(
                tag = "native-arm64-fffffff-13",
                cxxDigest = "sha256:not-a-digest",
            ),
            releaseJson(tag = "native-arm64-aaaaaaa-14", publishedAt = "invalid-date"),
            releaseJson(tag = "native-arm64-bbbbbbb-15"),
        ).joinToString(",", "[", "]")

        val releases = Ocs2KernelManager.parseKernelReleases(raw) { sumsText() }

        assertEquals(listOf("native-arm64-bbbbbbb-15"), releases.map { it.tag })
    }

    @Test
    fun skipsReleasesWhenChecksumAssetIsUnavailableOrMalformed() {
        val missingFetchTag = "native-arm64-aaaaaaa-1"
        val missingLineTag = "native-arm64-bbbbbbb-2"
        val duplicateLineTag = "native-arm64-ccccccc-3"
        val unknownLineTag = "native-arm64-ddddddd-4"
        val malformedLineTag = "native-arm64-eeeeeee-5"
        val validTag = "native-arm64-fffffff-6"
        val raw = listOf(
            releaseJson(tag = missingFetchTag),
            releaseJson(tag = missingLineTag),
            releaseJson(tag = duplicateLineTag),
            releaseJson(tag = unknownLineTag),
            releaseJson(tag = malformedLineTag),
            releaseJson(tag = validTag),
        ).joinToString(",", "[", "]")

        val releases = Ocs2KernelManager.parseKernelReleases(raw) { url ->
            when (url) {
                checksumUrl(missingFetchTag) -> null
                checksumUrl(missingLineTag) -> "$ENGINE_SHA  $ENGINE_ASSET\n"
                checksumUrl(duplicateLineTag) ->
                    "$ENGINE_SHA  $ENGINE_ASSET\n$ENGINE_SHA  $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n"
                checksumUrl(unknownLineTag) ->
                    "$ENGINE_SHA  $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n${"c".repeat(64)}  extra.so\n"
                checksumUrl(malformedLineTag) ->
                    "$ENGINE_SHA $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n"
                else -> sumsText()
            }
        }

        assertEquals(listOf(validTag), releases.map { it.tag })
    }

    @Test
    fun acceptsOptionalDigestFieldsAndNormalizesDigestCase() {
        val tag = "native-arm64-aaaaaaa-1"
        val missingDigestAsset = assetJson(
            ENGINE_ASSET,
            "https://example.test/$tag/$ENGINE_ASSET",
            digest = null,
            includeDigest = false,
        )
        val raw = listOf(
            releaseJson(
                tag = tag,
                engineDigest = "sha256:${ENGINE_SHA.uppercase()}",
                cxxDigest = null,
            ),
            releaseJson(
                tag = "native-arm64-bbbbbbb-2",
                engineAsset = missingDigestAsset,
                cxxDigest = null,
            ),
        ).joinToString(",", "[", "]")

        val releases = Ocs2KernelManager.parseKernelReleases(raw) {
            sumsText(ENGINE_SHA.uppercase(), CXX_SHA.uppercase())
        }

        assertEquals(2, releases.size)
        assertTrue(releases.all { it.engineSha256 == ENGINE_SHA && it.cxxSha256 == CXX_SHA })
    }

    @Test
    fun clampsAssetSizesToNonNegativeAndCap() {
        val tag = "native-arm64-aaaaaaa-1"
        val engineAsset = assetJson(
            ENGINE_ASSET,
            "https://example.test/$tag/$ENGINE_ASSET",
            size = Ocs2KernelManager.MAX_DOWNLOAD_BYTES * 2L,
            digest = "sha256:$ENGINE_SHA",
        )
        val cxxAsset = assetJson(
            CXX_ASSET,
            "https://example.test/$tag/$CXX_ASSET",
            size = -5L,
            digest = "sha256:$CXX_SHA",
        )
        val raw = "[" + releaseJson(tag = tag, engineAsset = engineAsset, cxxAsset = cxxAsset) + "]"

        val release = Ocs2KernelManager.parseKernelReleases(raw) { sumsText() }.single()

        assertEquals(Ocs2KernelManager.MAX_DOWNLOAD_BYTES, release.engineSize)
        assertEquals(0L, release.cxxSize)
    }

    @Test
    fun parsesSha256SumsInBothFormatsAndRejectsInvalidFiles() {
        val expected = Ocs2Sha256Sums(ENGINE_SHA, CXX_SHA)
        assertEquals(expected, Ocs2KernelManager.parseSha256Sums(sumsText(separator = "  ")))
        assertEquals(expected, Ocs2KernelManager.parseSha256Sums(sumsText(separator = " *")))
        assertEquals(
            expected,
            Ocs2KernelManager.parseSha256Sums(
                sumsText(
                    engineSha = ENGINE_SHA.uppercase(),
                    cxxSha = CXX_SHA.uppercase(),
                    separator = "  ",
                ).replace("\n", "\r\n"),
            ),
        )
        assertNull(Ocs2KernelManager.parseSha256Sums(""))
        assertNull(Ocs2KernelManager.parseSha256Sums("$ENGINE_SHA  $ENGINE_ASSET\n"))
        assertNull(Ocs2KernelManager.parseSha256Sums("$CXX_SHA  $CXX_ASSET\n"))
        assertNull(
            Ocs2KernelManager.parseSha256Sums(
                "$ENGINE_SHA  $ENGINE_ASSET\n$ENGINE_SHA  $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n",
            ),
        )
        assertNull(
            Ocs2KernelManager.parseSha256Sums(
                "$ENGINE_SHA  $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n${"c".repeat(64)}  other.so\n",
            ),
        )
        assertNull(
            Ocs2KernelManager.parseSha256Sums(
                "$ENGINE_SHA $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n",
            ),
        )
        assertNull(
            Ocs2KernelManager.parseSha256Sums(
                "${"a".repeat(63)}  $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n",
            ),
        )
        assertNull(
            Ocs2KernelManager.parseSha256Sums(
                "${"g".repeat(64)}  $ENGINE_ASSET\n$CXX_SHA  $CXX_ASSET\n",
            ),
        )
    }

    @Test
    fun releaseResultMapsTransportParseAndEmptyLists() {
        assertEquals(
            Ocs2ReleasesResult.Failed(Ocs2KernelError.NETWORK),
            Ocs2KernelManager.parseReleasesResult(null, { null }),
        )
        assertEquals(
            Ocs2ReleasesResult.Failed(Ocs2KernelError.NETWORK),
            Ocs2KernelManager.parseReleasesResult("not-json", { null }),
        )
        assertEquals(
            Ocs2ReleasesResult.Failed(Ocs2KernelError.NETWORK),
            Ocs2KernelManager.parseReleasesResult("{}", { null }),
        )
        assertEquals(
            Ocs2ReleasesResult.Failed(Ocs2KernelError.NO_RELEASES),
            Ocs2KernelManager.parseReleasesResult("[]", { null }),
        )
        assertEquals(
            Ocs2ReleasesResult.Failed(Ocs2KernelError.NO_RELEASES),
            Ocs2KernelManager.parseReleasesResult(
                "[" + releaseJson(tag = "not-valid") + "]",
                { sumsText() },
            ),
        )
        val valid = Ocs2KernelManager.parseReleasesResult(
            "[" + releaseJson(tag = "native-arm64-aaaaaaa-1") + "]",
            { sumsText() },
        )
        assertTrue(valid is Ocs2ReleasesResult.Success)
        assertEquals(
            "native-arm64-aaaaaaa-1",
            (valid as Ocs2ReleasesResult.Success).releases.single().tag,
        )
    }

    @Test
    fun updateFromRequiresBothDigestsToMatch() {
        val latest = kernelRelease(
            tag = "native-arm64-bbbbbbb-12",
            engineSha256 = "1".repeat(64),
            cxxSha256 = "2".repeat(64),
        )
        val current = Ocs2KernelState(
            "native-arm64-bbbbbbb-12",
            "1".repeat(64),
            "2".repeat(64),
        )

        assertNull(Ocs2KernelManager.updateFrom(current, latest))
        assertNull(
            Ocs2KernelManager.updateFrom(
                current.copy(
                    engineSha256 = "1".repeat(64).uppercase(),
                    cxxSha256 = "2".repeat(64).uppercase(),
                ),
                latest,
            ),
        )
        assertNull(Ocs2KernelManager.updateFrom(current.copy(release = null), latest))
        assertNull(Ocs2KernelManager.updateFrom(current.copy(release = "native-arm64-ccccccc-1"), latest))
        val changedEngine = current.copy(engineSha256 = "3".repeat(64))
        assertEquals(
            Ocs2KernelUpdate(changedEngine, latest.tag),
            Ocs2KernelManager.updateFrom(changedEngine, latest),
        )
        assertEquals(
            Ocs2KernelUpdate(changedEngine, "v1.0.12"),
            Ocs2KernelManager.updateFrom(changedEngine, latest.copy(name = "v1.0.12")),
        )
        val changedCxx = current.copy(cxxSha256 = "4".repeat(64))
        assertEquals(
            Ocs2KernelUpdate(changedCxx, latest.tag),
            Ocs2KernelManager.updateFrom(changedCxx, latest),
        )
        assertNull(Ocs2KernelManager.updateFrom(current.copy(engineSha256 = null), latest))
        assertNull(Ocs2KernelManager.updateFrom(current.copy(engineSha256 = ""), latest))
        assertNull(Ocs2KernelManager.updateFrom(current.copy(cxxSha256 = null), latest))
        assertNull(Ocs2KernelManager.updateFrom(current.copy(cxxSha256 = " "), latest))
    }

    @Test
    fun manualRetryReplacesFailedPanelCheckAndEarlierReleaseImmediately() = runBlocking {
        var now = 0L
        val first = cacheSuccess(1)
        val next = cacheSuccess(2)
        val failure = Ocs2ReleasesResult.Failed(Ocs2KernelError.NETWORK)
        val responses = ArrayDeque(listOf(first, failure, next))
        val cache = Ocs2KernelManager.ReleaseCache({ now }) { responses.removeFirst() }

        assertEquals(first, cache.load())
        now = 30 * 60_000L
        assertEquals(failure, cache.load())
        now += 5_000L
        assertEquals(failure, cache.load())
        assertEquals(next, cache.load(retryFailure = true))
        val latest = (cache.load() as Ocs2ReleasesResult.Success).releases.single()
        val installed = next.releases.single()
        val current = Ocs2KernelState(installed.tag, installed.engineSha256, installed.cxxSha256)
        assertNull(Ocs2KernelManager.updateFrom(current, latest))
    }

    @Test
    fun automaticChecksRespectFailureAndSuccessExpiryFromRequestCompletion() = runBlocking {
        var now = 0L
        val failure = Ocs2ReleasesResult.Failed(Ocs2KernelError.NO_RELEASES)
        val first = cacheSuccess(1)
        val next = cacheSuccess(2)
        val responses = ArrayDeque(listOf(failure, first, next))
        val cache = Ocs2KernelManager.ReleaseCache({ now }) {
            now += 2_000L
            responses.removeFirst()
        }

        assertEquals(failure, cache.load())
        now += 59_999L
        assertEquals(failure, cache.load())
        now++
        assertEquals(first, cache.load())
        now += 30 * 60_000L - 1
        assertEquals(first, cache.load(retryFailure = true))
        now++
        assertEquals(next, cache.load())
    }

    @Test
    fun overlappingPanelAndKernelPageShareOneRequest() = runBlocking {
        val response = CompletableDeferred<Ocs2ReleasesResult>()
        var requests = 0
        val cache = Ocs2KernelManager.ReleaseCache({ 0L }) {
            requests++
            response.await()
        }
        val panel = async(start = CoroutineStart.UNDISPATCHED) { cache.load() }
        val page = async(start = CoroutineStart.UNDISPATCHED) { cache.load(retryFailure = true) }
        val published = cacheSuccess(1)
        response.complete(published)

        assertEquals(published, panel.await())
        assertEquals(published, page.await())
        assertEquals(1, requests)
    }

    @Test
    fun validateReleaseRejectsMalformedInputsAndOversizedLibraries() {
        val valid = kernelRelease(tag = "native-arm64-aaaaaaa-1")
        assertNull(Ocs2KernelManager.validateRelease(valid))
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(valid.copy(tag = "bad-tag")),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(valid.copy(engineSha256 = "A".repeat(64))),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(valid.copy(cxxSha256 = "short")),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(
                valid.copy(engineUrl = "http://example.test/engine.so"),
            ),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(
                valid.copy(cxxUrl = "http://example.test/cxx.so"),
            ),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(valid.copy(engineSize = -1L)),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(valid.copy(cxxSize = -1L)),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(
                valid.copy(engineSize = Ocs2KernelManager.MAX_DOWNLOAD_BYTES + 1L),
            ),
        )
        assertEquals(
            Ocs2KernelError.DOWNLOAD_FAILED,
            Ocs2KernelManager.validateRelease(
                valid.copy(cxxSize = Ocs2KernelManager.MAX_DOWNLOAD_BYTES + 1L),
            ),
        )
    }

    @Test
    fun installedReleaseMatchesRequiresBothDigestsAndRelease() {
        val release = kernelRelease(
            tag = "native-arm64-aaaaaaa-1",
            engineSha256 = "1".repeat(64),
            cxxSha256 = "2".repeat(64),
        )
        assertTrue(
            Ocs2KernelManager.installedReleaseMatches(
                release.tag,
                "1".repeat(64),
                "2".repeat(64),
                release,
            ),
        )
        assertTrue(
            Ocs2KernelManager.installedReleaseMatches(
                release.tag,
                "1".repeat(64).uppercase(),
                "2".repeat(64).uppercase(),
                release,
            ),
        )
        assertFalse(
            Ocs2KernelManager.installedReleaseMatches(
                "native-arm64-bbbbbbb-2",
                "1".repeat(64),
                "2".repeat(64),
                release,
            ),
        )
        assertFalse(
            Ocs2KernelManager.installedReleaseMatches(
                release.tag,
                "3".repeat(64),
                "2".repeat(64),
                release,
            ),
        )
        assertFalse(
            Ocs2KernelManager.installedReleaseMatches(
                release.tag,
                "1".repeat(64),
                "4".repeat(64),
                release,
            ),
        )
    }

    @Test
    fun freeSpaceCheckHonorsMarginAndSkipsWhenUnknownOrUndeclared() {
        val margin = 16L * 1024 * 1024
        assertTrue(Ocs2KernelManager.freeSpaceSufficient(null, 100L, 50L))
        assertTrue(Ocs2KernelManager.freeSpaceSufficient(0L, 0L, 0L))
        assertTrue(Ocs2KernelManager.freeSpaceSufficient(150L + margin, 100L, 50L))
        assertFalse(Ocs2KernelManager.freeSpaceSufficient(150L + margin - 1L, 100L, 50L))
    }

    @Test
    fun byteLimitUsesDeclaredSizeAndCapsUnknownFiles() {
        assertEquals(Ocs2KernelManager.MAX_DOWNLOAD_BYTES, Ocs2KernelManager.byteLimitFor(0L))
        assertEquals(Ocs2KernelManager.MAX_DOWNLOAD_BYTES, Ocs2KernelManager.byteLimitFor(-1L))
        assertEquals(123L, Ocs2KernelManager.byteLimitFor(123L))
        assertEquals(
            Ocs2KernelManager.MAX_DOWNLOAD_BYTES,
            Ocs2KernelManager.byteLimitFor(Ocs2KernelManager.MAX_DOWNLOAD_BYTES + 1L),
        )
    }

    private fun cacheSuccess(build: Int): Ocs2ReleasesResult.Success = Ocs2ReleasesResult.Success(
        listOf(
            Ocs2KernelRelease(
                tag = "native-arm64-aaaaaaa-$build",
                name = "v1.0.$build",
                engineSha256 = build.toString().repeat(64),
                cxxSha256 = "c".repeat(64),
                engineUrl = "https://example.test/$build/$ENGINE_ASSET",
                cxxUrl = "https://example.test/$build/$CXX_ASSET",
                engineSize = 100L,
                cxxSize = 50L,
            ),
        ),
    )
}
