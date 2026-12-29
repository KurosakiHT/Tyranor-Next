package com.tyranor.next.core.game.launch

import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.isScannedPc
import java.io.File
import java.io.IOException

/** 指定的程序丢失时不擅自改启其他程序（如卸载工具）。自动项使用最近扫描得到的文件名。 */
internal fun resolvePcExecutable(directory: File, game: ScanGame): String? {
    if (!game.isScannedPc) return null
    val name = game.launchFile?.takeIf { it.isNotBlank() } ?: game.launchTarget
    if (!LaunchFileCandidates.isPcExecutable(name)) return null
    return try {
        val file = File(directory, name)
        name.takeIf { file.isFile && file.canRead() && file.canonicalFile.parentFile == directory.canonicalFile }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
