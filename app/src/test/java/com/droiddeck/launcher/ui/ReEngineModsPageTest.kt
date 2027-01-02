package com.droiddeck.launcher.ui

import com.droiddeck.launcher.reengine.ReEngineModEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReEngineModsPageTest {
    private val entry = ReEngineModEntry(id = "1", title = "Infinite Ammo", archiveName = "ammo-1627.zip", installedGameKey = "re2")

    @Test fun searchMatchesTitleAndArchiveIgnoringCaseAndSpaces() {
        assertTrue(reEngineModMatches(entry, "re2", 0, " INFINITE "))
        assertTrue(reEngineModMatches(entry, "re2", 0, "1627"))
        assertFalse(reEngineModMatches(entry, "re2", 0, "claire"))
    }

    @Test fun installedFilterUsesSelectedGameNotLegacyEnabledFlag() {
        assertTrue(reEngineModMatches(entry, "re2", 1, ""))
        assertFalse(reEngineModMatches(entry, "re8", 1, ""))
        assertFalse(reEngineModMatches(entry, "re2", 2, ""))
        assertTrue(reEngineModMatches(entry.copy(installedGameKey = null), "re2", 2, ""))
        assertFalse(reEngineModMatches(entry.copy(installedGameKey = null), null, 1, ""))
    }
}
