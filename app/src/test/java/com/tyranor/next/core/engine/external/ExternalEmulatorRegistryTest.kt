package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalEmulatorRegistryTest {

    @Test
    fun mapsEnginesToTargets() {
        val psp = ExternalEmulatorRegistry.forEngine(EngineType.PSP)
        assertEquals("org.ppsspp.ppsspp", psp?.packageName)
        assertEquals("org.ppsspp.ppsspp.PpssppActivity", psp?.activityName)
        assertEquals("*/*", psp?.mime)
        assertTrue(psp?.grantWrite == true)

        val switch = ExternalEmulatorRegistry.forEngine(EngineType.NINTENDO_SWITCH)
        assertEquals("dev.eden.eden_emulator", switch?.packageName)
        // Eden 为 yuzu 派生：Activity 沿用 yuzu 命名空间
        assertEquals("org.yuzu.yuzu_emu.activities.EmulationActivity", switch?.activityName)
        assertEquals("application/octet-stream", switch?.mime)
        assertFalse(switch?.grantWrite == true)
    }

    @Test
    fun onlyPcUsesWinlator() {
        val pc = checkNotNull(ExternalEmulatorRegistry.forEngine(EngineType.PC))
        assertEquals("com.winlator", pc.packageName)
        assertEquals("com.winlator.ExternalLaunchActivity", pc.activityName)
        assertEquals(listOf(EngineType.PC), pc.engines)
        assertFalse(pc.grantWrite)
        assertNull(ExternalEmulatorRegistry.forEngine(EngineType.YURIS))
    }

    @Test
    fun noTargetForBuiltInEngines() {
        assertNull(ExternalEmulatorRegistry.forEngine(EngineType.KIRIKIRI))
        assertNull(ExternalEmulatorRegistry.forEngine(EngineType.RENPY))
        assertNull(ExternalEmulatorRegistry.forEngine(EngineType.UNKNOWN))
        // D1: CatSystem2 改由内置 OCS2 宿主承载，不再登记 Winlator 外置目标。
        assertNull(ExternalEmulatorRegistry.forEngine(EngineType.CATSYSTEM2))
    }

    @Test
    fun targetsHaveInstallUrlAndDisplayName() {
        ExternalEmulatorRegistry.targets.forEach { target ->
            assertTrue(target.installUrl.startsWith("http"))
            assertTrue(target.displayNameRes != 0)
        }
    }
}
