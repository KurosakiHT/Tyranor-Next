package com.tyranor.next.core.engine.external

import androidx.annotation.StringRes
import com.tyranor.next.core.engine.EngineType

/**
 * 外置主机/模拟器跳转目标（PPSSPP / Eden / Winlator）。
 *
 * 与 [ExternalEngineModule] 不同：目标不是随 App 分发的引擎运行时，而是用户自行安装的独立
 * 模拟器 APK。主 App 只做识别、安装探测与显式组件跳转，不接管其存档与设置。
 */
data class EmulatorTarget(
    /** 该目标承载的引擎。 */
    val engines: List<EngineType>,
    @get:StringRes val displayNameRes: Int,
    val packageName: String,
    val activityName: String,
    // ACTION_VIEW 的 MIME：PPSSPP 用 */*，Eden 用 application/octet-stream
    val mime: String,
    // 是否附带 FLAG_GRANT_WRITE_URI_PERMISSION（PPSSPP 需要，Eden 只读）
    val grantWrite: Boolean,
    val installUrl: String,
) {
    /** 单个引擎目标的便捷构造（PPSSPP / Eden 等）。 */
    constructor(
        engine: EngineType,
        displayNameRes: Int,
        packageName: String,
        activityName: String,
        mime: String,
        grantWrite: Boolean,
        installUrl: String,
    ) : this(
        engines = listOf(engine),
        displayNameRes = displayNameRes,
        packageName = packageName,
        activityName = activityName,
        mime = mime,
        grantWrite = grantWrite,
        installUrl = installUrl,
    )

    fun supports(engine: EngineType): Boolean = engine in engines
}
