package com.tyranor.next.core.engine.mkxp

import android.content.Context
import android.os.Environment
import android.util.Log
import com.core.mkxp.MkxpErrorCode
import com.core.mkxp.MkxpLaunchSpec
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.settings.EngineSettingsStore
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Typed preparation failures for the built-in mkxp-z host launch. */
enum class MkxpPrepareFailure {
    GAME_DIR_UNRESOLVED,
    GAME_INI_MISSING,
    GAME_INI_UNREADABLE,
    RGSS_MODE_CONFLICT,
    RUNTIME_PACK_FAILED,
    RUNTIME_DATA_FAILED,
    OVERLAY_UNAVAILABLE,
    LAUNCH_SPEC_INVALID,
}

sealed interface MkxpPrepareResult {
    data class Ready(val prepared: MkxpPreparedLaunch) : MkxpPrepareResult
    data class Failure(val reason: MkxpPrepareFailure, val validationCode: Int? = null) : MkxpPrepareResult
}

/** Canonical inputs passed to com.core.mkxp.MkxpActivity via LaunchContract extras. */
data class MkxpPreparedLaunch(
    val sessionId: String,
    val gameRoot: File,
    val overlayRoot: File,
    val runtimeRoot: File,
    val rtpRoots: List<File>,
    val fontRoots: List<File>,
    val preloadScripts: List<File>,
    val rubyLoadpaths: List<File>,
    val rgssMode: Int,
    val managedConfigJson: String,
    val windowTitle: String,
    val sdlLibrary: File,
    val mainLibrary: File,
)

/**
 * Prepares all host-managed paths and resources for one mkxp-z launch.
 *
 * Runs in the app main process before dispatching the :mkxp host Activity.
 * The host validates the same paths again and never reads the game directory's
 * mkxp.json or user config for security-critical roots.
 */
object MkxpLaunchPreparation {
    private const val TAG = "MkxpPrepare"
    private const val OVERLAY_DIR = "mkxp_overlay"
    private const val FONT_ROOT_DIR = "mkxp_fonts"
    private const val MAX_FONT_BYTES = 64L * 1024L * 1024L

    fun prepare(
        context: Context,
        gameDir: File,
        gameKey: String,
        title: String,
        metadataHint: MkxpRgssVersion?,
        settings: EngineSettingsStore.RpgMaker,
        extraFontRoots: List<File> = emptyList(),
    ): MkxpPrepareResult {
        if (!gameDir.isDirectory) return MkxpPrepareResult.Failure(MkxpPrepareFailure.GAME_DIR_UNRESOLVED)
        val detection = MkxpRgssMode.detect(gameDir, metadataHint)
        val version = when (detection) {
            is MkxpRgssDetection.Resolved -> detection.version
            MkxpRgssDetection.MissingGameIni -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.GAME_INI_MISSING)
            MkxpRgssDetection.Unreadable -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.GAME_INI_UNREADABLE)
            is MkxpRgssDetection.Conflict -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.RGSS_MODE_CONFLICT)
        }

        if (!NativeRuntimePack.ensure(context, NativeRuntimePack.PACK_MKXP)) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.RUNTIME_PACK_FAILED)
        }
        val mainLibrary = NativeRuntimePack.libraryPath(
            context, NativeRuntimePack.PACK_MKXP, "libmkxp-z.so",
        )?.let(::File)
        val sdlLibrary = NativeRuntimePack.libraryPath(
            context, NativeRuntimePack.PACK_MKXP, "libSDL2_mkxp.so",
        )?.let(::File)
        if (mainLibrary == null || sdlLibrary == null || !mainLibrary.isFile || !sdlLibrary.isFile) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.RUNTIME_PACK_FAILED)
        }
        val runtime = when (val result = MkxpRuntimeData.ensure(context, mainLibrary)) {
            is MkxpRuntimeDataResult.Ready -> result
            is MkxpRuntimeDataResult.Failure -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.RUNTIME_DATA_FAILED)
        }

        val overlayRoot = File(context.filesDir, "$OVERLAY_DIR/${sha256Hex(gameKey)}")
        if (!overlayRoot.isDirectory && !overlayRoot.mkdirs()) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.OVERLAY_UNAVAILABLE)
        }
        if (!overlayRoot.canWrite()) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.OVERLAY_UNAVAILABLE)
        }

        val rtpRoots = mutableListOf<File>()
        MkxpRuntimeEnvironment.rtpAppDirIfReady(rtpType(version))?.let { dir ->
            if (dir.isDirectory && dir.listFiles()?.isNotEmpty() == true) rtpRoots.add(dir)
        }
        val fontRoots = prepareFontRoots(context, settings.customFont, extraFontRoots)

        val spec = MkxpLaunchSpec()
        spec.sessionId = UUID.randomUUID().toString()
        spec.gameRoot = gameDir.absolutePath
        spec.overlayRoot = overlayRoot.absolutePath
        spec.runtimeRoot = runtime.root.absolutePath
        spec.rtpRoots.addAll(rtpRoots.map { it.absolutePath })
        spec.fontRoots.addAll(fontRoots.map { it.absolutePath })
        spec.preloadScripts.addAll(runtime.preloadScripts.map { it.absolutePath })
        spec.rubyLoadpaths.addAll(runtime.rubyLoadpaths.map { it.absolutePath })
        spec.rgssMode = version.mode
        spec.managedConfigJson = MkxpManagedConfig.from(settings)
        spec.windowTitle = title.trim().ifEmpty { "mkxp-z" }
        spec.width = 0
        spec.height = 0
        val validation = spec.validate()
        if (validation != MkxpErrorCode.OK) {
            Log.w(TAG, "mkxp launch spec rejected code=${MkxpErrorCode.nameOf(validation)}")
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.LAUNCH_SPEC_INVALID, validation)
        }
        return MkxpPrepareResult.Ready(
            MkxpPreparedLaunch(
                sessionId = spec.sessionId,
                gameRoot = File(spec.gameRoot),
                overlayRoot = File(spec.overlayRoot),
                runtimeRoot = File(spec.runtimeRoot),
                rtpRoots = spec.rtpRoots.map(::File),
                fontRoots = spec.fontRoots.map(::File),
                preloadScripts = spec.preloadScripts.map(::File),
                rubyLoadpaths = spec.rubyLoadpaths.map(::File),
                rgssMode = spec.rgssMode,
                managedConfigJson = spec.managedConfigJson,
                windowTitle = spec.windowTitle,
                sdlLibrary = sdlLibrary,
                mainLibrary = mainLibrary,
            ),
        )
    }

    internal fun rtpType(version: MkxpRgssVersion): String = when (version) {
        MkxpRgssVersion.RGSS1 -> "rpgmxp"
        MkxpRgssVersion.RGSS2 -> "rpgmvx"
        MkxpRgssVersion.RGSS3 -> "rpgmvxace"
    }

    /**
     * The engine scans `<fontRoot>/Fonts/` through PhysFS. Legacy imports live
     * directly under `JoiPlay/fonts`; copy the selected font into an app-private
     * managed `Fonts` folder without deleting the legacy file.
     */
    private fun prepareFontRoots(
        context: Context,
        customFontSetting: String,
        extraFontRoots: List<File>,
    ): List<File> {
        val roots = mutableListOf<File>()
        extraFontRoots.filter { it.isDirectory && it.canRead() }.forEach { roots.add(it) }
        val source = resolveLegacyFont(customFontSetting) ?: return roots
        val fileName = MkxpRuntimeEnvironment.customFontFileName(source.absolutePath)
        if (fileName.isEmpty() || fileName.contains('/') || fileName.contains('\\')) return roots
        val managedRoot = File(context.filesDir, FONT_ROOT_DIR)
        val managedFonts = File(managedRoot, "Fonts")
        if (!managedFonts.isDirectory && !managedFonts.mkdirs()) return roots
        val destination = File(managedFonts, fileName)
        try {
            if (source.length() in 1..MAX_FONT_BYTES &&
                (!destination.isFile || destination.length() != source.length())
            ) {
                val temp = File(managedFonts, ".$fileName.tmp-${System.nanoTime()}")
                try {
                    source.inputStream().use { input ->
                        temp.outputStream().use { output ->
                            val copied = input.copyTo(output, 64 * 1024)
                            if (copied <= 0L || copied > MAX_FONT_BYTES) throw IOException("invalid font size")
                        }
                    }
                    if (destination.exists() && !destination.delete()) throw IOException("cannot replace font")
                    if (!temp.renameTo(destination)) throw IOException("cannot publish font")
                } finally {
                    if (temp.exists()) temp.delete()
                }
            }
            if (destination.isFile) roots.add(managedRoot)
        } catch (_: IOException) {
            // Font import is optional; never block launch because a legacy font is unreadable.
        }
        return roots
    }

    private fun resolveLegacyFont(setting: String): File? {
        val value = setting.trim()
        if (value.isEmpty()) return null
        val direct = File(value)
        if (direct.isFile) return direct
        val external = File(Environment.getExternalStorageDirectory(), "JoiPlay/fonts/$value")
        return external.takeIf { it.isFile }
    }

    internal fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
