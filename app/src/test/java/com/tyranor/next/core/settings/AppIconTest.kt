package com.tyranor.next.core.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppIconTest {
    @Test
    fun oldSwitchIsUsedOnlyWhenNewChoiceIsMissing() {
        assertEquals(AppIcon.DEFAULT, AppIcon.resolve(null, false))
        assertEquals(AppIcon.CLASSIC, AppIcon.resolve(null, true))
        assertEquals(AppIcon.DEFAULT, AppIcon.resolve("default", true))
        assertEquals(AppIcon.CLASSIC, AppIcon.resolve("classic", false))
        assertEquals(AppIcon.CHRISTMAS, AppIcon.resolve("christmas", true))
        assertEquals(AppIcon.DEFAULT, AppIcon.resolve("unknown", true))
    }
}
