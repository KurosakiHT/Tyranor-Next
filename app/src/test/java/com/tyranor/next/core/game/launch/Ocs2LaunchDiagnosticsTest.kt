package com.tyranor.next.core.game.launch

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * JVM coverage for the pure OCS2 launch diagnostic reader and failure mapping.
 *
 * `attachBuiltinSharedExtras` writes Android `Intent` extras; local JVM tests use the mockable
 * android.jar stubs without Robolectric, so that contract stays in Android/device test scope.
 */
class Ocs2LaunchDiagnosticsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun tokenMatchReturnsHostReportedFailureAndIgnoresOtherTokens() {
        val files = temporary.newFolder()
        val ocs2 = File(files, "ocs2").apply { check(mkdirs()) }
        val error = File(ocs2, "launch-error.txt")
        error.writeText("code=entrypoint\ntoken=current\nreported=1\n")
        assertEquals(
            Ocs2DiagnosticFailure("entrypoint", associated = true, reported = true),
            readOcs2DiagnosticFailure(files, "current", 0L),
        )
        assertNull(readOcs2DiagnosticFailure(files, "other", 0L))

        error.writeText("code=preflight\ntoken=current\n")
        assertEquals(
            Ocs2DiagnosticFailure("preflight", associated = true, reported = false),
            readOcs2DiagnosticFailure(files, "current", 0L),
        )
    }

    @Test
    fun tokenlessFallbackNeedsFreshErrorAndActiveOcs2Config() {
        val files = temporary.newFolder()
        val ocs2 = File(files, "ocs2").apply { check(mkdirs()) }
        val error = File(ocs2, "launch-error.txt")
        error.writeText("code=library\nprivate detail\n")
        val config = File(ocs2, "launch.cfg")
        config.writeText("token=current\ngame_dir=/fictional/game\n")
        assertEquals(
            Ocs2DiagnosticFailure("library", associated = false, reported = false),
            readOcs2DiagnosticFailure(files, "current", error.lastModified()),
        )
        assertNull(readOcs2DiagnosticFailure(files, "current", error.lastModified() + 1_000L))
        assertNull(readOcs2DiagnosticFailure(files, "other", 0L))

        config.writeText("token=other\n")
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))
        config.delete()
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))
    }

    @Test
    fun ocs2ReaderIgnoresCmvsTopLevelFiles() {
        val files = temporary.newFolder()
        File(files, "launch-error.txt").writeText("code=preflight\ntoken=current\nreported=1\n")
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))

        val ocs2 = File(files, "ocs2").apply { check(mkdirs()) }
        File(ocs2, "launch-error.txt").writeText("code=library\n")
        File(files, "launch.cfg").writeText("token=current\n")
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))
    }

    @Test
    fun oversizedOcs2FilesAreIgnored() {
        val files = temporary.newFolder()
        val ocs2 = File(files, "ocs2").apply { check(mkdirs()) }
        val error = File(ocs2, "launch-error.txt")
        error.writeText("code=library\n" + "x".repeat(4096))
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))

        error.writeText("code=library\n")
        File(ocs2, "launch.cfg").writeText("token=current\n" + "x".repeat(4096))
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))
    }

    @Test
    fun missingCodeOrMissingErrorReturnsNull() {
        val files = temporary.newFolder()
        val ocs2 = File(files, "ocs2").apply { check(mkdirs()) }
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))
        File(ocs2, "launch-error.txt").writeText("token=current\nreported=1\n")
        assertNull(readOcs2DiagnosticFailure(files, "current", 0L))
    }

    @Test
    fun ocs2CodesAreMappedAndNotExpectedBlocks() {
        assertEquals(
            "OCS2_LAUNCH_CONFIG_UNAVAILABLE",
            LaunchResult.Failure.Ocs2LaunchConfigUnavailable.diagnosticCode(),
        )
        for (code in listOf("preflight", "library", "entrypoint")) {
            val failure = LaunchResult.Failure.Ocs2InitFailed(code)
            assertEquals("OCS2_NATIVE_STARTUP_FAILED", failure.diagnosticCode())
            assertFalse(failure.isExpectedBlock())
        }
        assertFalse(LaunchResult.Failure.Ocs2LaunchConfigUnavailable.isExpectedBlock())
    }
}
