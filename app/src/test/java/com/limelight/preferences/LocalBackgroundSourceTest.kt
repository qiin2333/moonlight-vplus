package com.limelight.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalBackgroundSourceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun noSelectionKeepsLocalActiveAcrossReloads() {
        for (path in listOf(null, "", "  ")) {
            repeat(2) {
                assertNull(BackgroundSource.Local.resolvePath(path) { error("Unexpected reset to Auto") })
            }
        }
    }

    @Test
    fun onlyLosingASavedFileResetsTheSource() {
        val file = folder.newFile("background.png")
        var resets = 0
        fun resolve() = BackgroundSource.Local.resolvePath(file.path) { resets++ }

        assertEquals(file.path, resolve())
        assertEquals(0, resets)
        check(file.delete())
        assertNull(resolve())
        assertEquals(1, resets)
    }
}
