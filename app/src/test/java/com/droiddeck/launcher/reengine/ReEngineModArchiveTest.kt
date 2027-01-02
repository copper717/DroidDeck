package com.droiddeck.launcher.reengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    @Test
    fun inspectsNormalZipAndReturnsRelativeFilePaths() {
        val zip = createZip("natives/", "natives/x64/mod.bin")
        try {
            val inspection = ReEngineModArchive.inspect(zip)
            assertEquals(listOf("natives/x64/mod.bin"), inspection.files)
        } finally {
            zip.delete()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZipTraversalDuringInspection() {
        val zip = createZip("../escape.bin")
        try {
            ReEngineModArchive.inspect(zip)
        } finally {
            zip.delete()
        }
    }

    private fun createZip(vararg names: String): File {
        val file = Files.createTempFile("reengine-mod", ".zip").toFile()
        ZipOutputStream(file.outputStream()).use { out ->
            names.forEach { name ->
                out.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) out.write(byteArrayOf(1, 2, 3))
                out.closeEntry()
            }
        }
        return file
    }
}
