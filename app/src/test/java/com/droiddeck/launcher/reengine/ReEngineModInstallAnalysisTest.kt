package com.droiddeck.launcher.reengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReEngineModInstallAnalysisTest {
    @Test
    fun detectsNativeLooseFilesForSelectedResidentEvilProfile() {
        val archive = zip("natives/x64/objectroot/mod.bin")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertEquals(ReEngineModInstallEngine.Method.NATIVE_LOOSE_FILES, result.method)
            assertEquals("Resident Evil 2 profile", result.gameProfile)
            assertTrue(result.installableNow)
        } finally {
            archive.delete()
        }
    }

    @Test
    fun detectsPakArchivesButNeverClaimsTheyAreInstallable() {
        val archive = zip("pak_mods/example.pak")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertEquals(ReEngineModInstallEngine.Method.PAK_ARCHIVE, result.method)
            assertFalse(result.installableNow)
            assertTrue(result.detectedRequirements.any { it.contains("PAK") })
            assertTrue(result.explanation.contains("No PAK files are modified"))
        } finally {
            archive.delete()
        }
    }

    @Test
    fun detectsMixedPakAndNativePackagesWithoutPartialInstall() {
        val archive = zip("natives/x64/mod.bin", "example.pak")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertEquals(ReEngineModInstallEngine.Method.MIXED_PAK_AND_LOOSE, result.method)
            assertFalse(result.installableNow)
        } finally {
            archive.delete()
        }
    }

    @Test
    fun detectsFrameworkLoaderRequirements() {
        val archive = zip("My Mod/reframework/autorun/example.lua")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 4")
            assertEquals(ReEngineModInstallEngine.Method.FRAMEWORK_OR_PATCHER, result.method)
            assertFalse(result.installableNow)
            assertTrue(result.detectedRequirements.contains("REFramework / FirstNatives loader"))
            assertEquals("Resident Evil 4 profile", result.gameProfile)
        } finally {
            archive.delete()
        }
    }

    private fun zip(vararg paths: String): File {
        val file = Files.createTempFile("reengine-analysis", ".zip").toFile()
        ZipOutputStream(file.outputStream()).use { output ->
            paths.forEach { path ->
                output.putNextEntry(ZipEntry(path))
                output.write(byteArrayOf(1, 2, 3))
                output.closeEntry()
            }
        }
        return file
    }
}
