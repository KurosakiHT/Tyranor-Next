package com.tyranor.next.ui.settings

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Test

class YurisSettingsKindTest {
    @Test
    fun yurisEngineHasItsOwnGlobalSettingsPage() {
        assertEquals(EngineSettingsKind.YURIS, engineSettingsKindOf(EngineType.YURIS))
    }

    @Test
    fun onlyPcUsesWinlator() {
        assertEquals(
            listOf(EngineType.PC),
            EngineType.entries.filter { engineSettingsKindOf(it) == EngineSettingsKind.WINLATOR },
        )
    }

    @Test
    fun onlyCatSystem2UsesTheOcs2SettingsPage() {
        assertEquals(EngineSettingsKind.OCS2, engineSettingsKindOf(EngineType.CATSYSTEM2))
        assertEquals(
            listOf(EngineType.CATSYSTEM2),
            EngineType.entries.filter { engineSettingsKindOf(it) == EngineSettingsKind.OCS2 },
        )
    }
}
