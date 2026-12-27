package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.mkxp.MkxpRuntimeEnvironment
import java.io.File

/** 过渡期兼容别名：RTP 导入拒绝原因已迁移到 [com.tyranor.next.core.engine.mkxp.RtpImportRejection]。 */
@Deprecated("Use MkxpRuntimeEnvironment; removed after JoiPlay RPGM chain deletion")
typealias RtpImportRejection = com.tyranor.next.core.engine.mkxp.RtpImportRejection

/**
 * 过渡期兼容包装：RTP / 自定义字体环境已迁移至 [MkxpRuntimeEnvironment]。
 *
 * 仅保留旧外置 RPGM 模块仍使用的入口；第 7 项删除外置模块后移除此对象。
 */
@Deprecated("Use MkxpRuntimeEnvironment; removed after JoiPlay RPGM chain deletion")
object RpgMakerRuntimeEnvironment {
    fun rtpAppDirIfReady(gameType: String): File? = MkxpRuntimeEnvironment.rtpAppDirIfReady(gameType)
}
