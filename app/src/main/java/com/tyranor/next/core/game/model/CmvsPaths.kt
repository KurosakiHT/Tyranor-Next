package com.tyranor.next.core.game.model

import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * CMVS private paths.  Kept in one object so the launcher, save manager and
 * cleanup code cannot drift: the engine's `user=` line and the save UI must
 * resolve to the exact same directory.
 */
object CmvsPaths {
    const val CVNS_START_SCRIPT = "start.pss"
    const val LOOSE_START_SCRIPT = "start.ps3"
    const val LOOSE_MAIN_SCRIPT = "main.ps3"
    const val PACK_SCRIPT_ARCHIVE = "script.cpz"
    val startScriptNames: Set<String> = setOf(LOOSE_START_SCRIPT, "start.ps2", CVNS_START_SCRIPT)

    enum class Layout { PACKED_CMVS, PACKED_CVNS, LOOSE_CMVS }

    fun resolveLayout(gameDirectory: File): Layout? {
        val pack = File(gameDirectory, "data/pack")
        val code = File(gameDirectory, "data/code")
        return resolveLayout(
            hasArchive = File(pack, PACK_SCRIPT_ARCHIVE).isFile,
            packedStarts = startScriptNames.filter { File(pack, it).isFile },
            looseStartCount = if (File(code, LOOSE_START_SCRIPT).isFile) 1 else 0,
            hasLooseMain = File(code, LOOSE_MAIN_SCRIPT).isFile,
        )
    }

    internal fun resolveLayout(
        hasArchive: Boolean,
        packedStarts: List<String>,
        looseStartCount: Int,
        hasLooseMain: Boolean,
    ): Layout? = when {
        packedStarts.size + looseStartCount != 1 -> null
        looseStartCount == 1 -> if (hasLooseMain) Layout.LOOSE_CMVS else null
        !hasArchive -> null
        packedStarts.single() == CVNS_START_SCRIPT -> Layout.PACKED_CVNS
        else -> Layout.PACKED_CMVS
    }

    fun userDataDir(filesDir: File, gameIdentity: String): File =
        File(File(filesDir, "cmvs/users"), hash(gameIdentity))

    fun launchConfig(filesDir: File): File = File(filesDir, "launch.cfg")

    fun fontDir(filesDir: File): File = File(filesDir, "fonts")

    fun validatedFont(filesDir: File, path: String): String? {
        if (path.isBlank()) return null
        val root = fontDir(filesDir.canonicalFile)
        if (root.canonicalFile != root) return null
        val font = File(path).canonicalFile
        return font.takeIf {
            it.parentFile == root && it.isFile && it.canRead() && it.length() > 0 &&
                it.extension.lowercase(Locale.ROOT) in setOf("ttf", "ttc", "otf", "otc")
        }?.absolutePath
    }

    private fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
