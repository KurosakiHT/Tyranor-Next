package com.tyranor.next.core.engine.mkxp

import java.io.File
import java.io.IOException

/** The three RGSS interface modes served by the single bundled MRI runtime. */
enum class MkxpRgssVersion(val mode: Int) {
    RGSS1(1),
    RGSS2(2),
    RGSS3(3),
    ;

    companion object {
        fun fromMode(mode: Int): MkxpRgssVersion? = entries.firstOrNull { it.mode == mode }
    }
}

/**
 * Evidence-based RGSS mode resolution for the built-in mkxp-z host.
 *
 * The upstream engine guesses the mode from the last extension of
 * `[Game] Scripts=` in `Game.ini` (`.rvdata2` -> 3, `.rvdata` -> 2, anything
 * else including a missing value -> 1). The host keeps that rule as the
 * project evidence source, then cross-checks any scanner metadata hint.
 * Conflicts or unreadable evidence stay typed and never silently pick a mode.
 */
sealed interface MkxpRgssDetection {
    data class Resolved(
        val version: MkxpRgssVersion,
        val evidence: MkxpRgssEvidence,
    ) : MkxpRgssDetection

    data class Conflict(
        val detected: MkxpRgssVersion,
        val metadata: MkxpRgssVersion,
    ) : MkxpRgssDetection

    data object MissingGameIni : MkxpRgssDetection
    data object Unreadable : MkxpRgssDetection
}

enum class MkxpRgssEvidence {
    SCRIPTS_RVDATA2,
    SCRIPTS_RVDATA,
    SCRIPTS_OTHER_EXTENSION,
    SCRIPTS_MISSING,
}

object MkxpRgssMode {
    fun detect(gameDir: File, metadataHint: MkxpRgssVersion? = null): MkxpRgssDetection {
        val ini = File(gameDir, "Game.ini")
        if (!ini.isFile) return MkxpRgssDetection.MissingGameIni
        val text = try {
            // Scripts paths are ASCII in practice; ISO-8859-1 never throws on
            // legacy Shift-JIS titles while preserving every byte of the path.
            ini.readText(Charsets.ISO_8859_1)
        } catch (_: IOException) {
            return MkxpRgssDetection.Unreadable
        }
        val scripts = parseGameScripts(text)
        val (detected, evidence) = when {
            scripts.isNullOrEmpty() -> MkxpRgssVersion.RGSS1 to MkxpRgssEvidence.SCRIPTS_MISSING
            scripts.endsWith(".rvdata2") -> MkxpRgssVersion.RGSS3 to MkxpRgssEvidence.SCRIPTS_RVDATA2
            scripts.endsWith(".rvdata") -> MkxpRgssVersion.RGSS2 to MkxpRgssEvidence.SCRIPTS_RVDATA
            else -> MkxpRgssVersion.RGSS1 to MkxpRgssEvidence.SCRIPTS_OTHER_EXTENSION
        }
        if (metadataHint != null && metadataHint != detected) {
            return MkxpRgssDetection.Conflict(detected, metadataHint)
        }
        return MkxpRgssDetection.Resolved(detected, evidence)
    }

    /** Parses only the upstream `[Game] Scripts` key; backslashes become `/`. */
    internal fun parseGameScripts(text: String): String? {
        var section = ""
        var scripts: String? = null
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim()
                continue
            }
            if (section != "Game") continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            if (key != "Scripts") continue
            scripts = line.substring(eq + 1).trim().replace('\\', '/')
        }
        return scripts
    }
}
