package com.droiddeck.launcher.reengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReEngineModArchiveTest {
    @Test
    fun acceptsNormalModPaths() {
        assertEquals(
            "natives/x64/objectroot/scene/system/_masters.scn.19",
            ReEngineModArchive.normalizeEntryPath(
                "natives/x64/objectroot/scene/system/_masters.scn.19"
            )
        )
    }

    @Test
    fun acceptsZipDirectoryEntries() {
        assertEquals("natives", ReEngineModArchive.normalizeEntryPath("natives/"))
    }

    @Test
    fun normalizesWindowsSeparators() {
        assertEquals(
            "natives/x64/file.bin",
            ReEngineModArchive.normalizeEntryPath("natives\\x64\\file.bin")
        )
    }

    @Test
    fun rejectsAbsoluteAndDrivePaths() {
        assertNull(ReEngineModArchive.normalizeEntryPath("/etc/config"))
        assertNull(ReEngineModArchive.normalizeEntryPath("C:\\mods\\file.bin"))
    }

    @Test
    fun rejectsParentTraversalAndEmptySegments() {
        assertNull(ReEngineModArchive.normalizeEntryPath("../outside.bin"))
        assertNull(ReEngineModArchive.normalizeEntryPath("mods/../../outside.bin"))
        assertNull(ReEngineModArchive.normalizeEntryPath("mods//file.bin"))
    }

    @Test
    fun rejectsBlankAndNullBytePaths() {
        assertNull(ReEngineModArchive.normalizeEntryPath(""))
        assertNull(ReEngineModArchive.normalizeEntryPath("mods/\u0000file.bin"))
    }
}
