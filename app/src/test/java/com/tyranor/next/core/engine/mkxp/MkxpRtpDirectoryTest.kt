package com.tyranor.next.core.engine.mkxp

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RTP 子类型目录归一：内置 mkxp-z 设置页/启动准备用子类型名（`rpgmxp` / `rpgmvx` /
 * `rpgmvxace`），目录名沿用历史共享存储布局（`RPGXP` / `RPGVX` / `RPGVXACE`）。
 */
class MkxpRtpDirectoryTest {

    @Test
    fun mapsRtpSubtypesToLegacyDirectoryNames() {
        assertEquals("RPGXP", MkxpRuntimeEnvironment.rtpDirName("rpgmxp"))
        assertEquals("RPGVX", MkxpRuntimeEnvironment.rtpDirName("rpgmvx"))
        assertEquals("RPGVXACE", MkxpRuntimeEnvironment.rtpDirName("rpgmvxace"))
        assertEquals("mkxp-z", MkxpRuntimeEnvironment.rtpDirName("mkxp-z"))
        assertEquals("mkxp-z", MkxpRuntimeEnvironment.rtpDirName("mkxpz"))
        assertEquals("RPGXP", MkxpRuntimeEnvironment.rtpDirName(" RPGMXP "))
        // 直接传入目录名也必须命中同一目录（避免写入另一份重复 RTP）。
        assertEquals("RPGXP", MkxpRuntimeEnvironment.rtpDirName("RPGXP"))
        assertEquals("RPGVX", MkxpRuntimeEnvironment.rtpDirName("RPGVX"))
        assertEquals("RPGVXACE", MkxpRuntimeEnvironment.rtpDirName("RPGVXACE"))
        assertEquals("mkxp-z", MkxpRuntimeEnvironment.rtpDirName("mkxp-z"))
    }

    @Test
    fun launchPreparationUsesTheSameSubtypeNamesAsTheSettingsPage() {
        assertEquals("rpgmxp", MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS1))
        assertEquals("rpgmvx", MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS2))
        assertEquals("rpgmvxace", MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS3))
        assertEquals(
            "RPGVXACE",
            MkxpRuntimeEnvironment.rtpDirName(MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS3)),
        )
    }
}
