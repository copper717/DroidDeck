package com.droiddeck.launcher.reengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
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

    @Test
    fun installAndUninstallRestoresOriginalFile() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = Files.createTempDirectory("reengine-game").toFile()
        val target = File(gameDir, "natives/x64/mod.bin")
        target.parentFile?.mkdirs()
        target.writeText("original")
        try {
            ReEngineModInstallEngine.install(archive, gameDir, "test-mod")
            assertEquals(byteArrayOf(1, 2, 3).toList(), target.readBytes().toList())
            ReEngineModInstallEngine.uninstall(gameDir, "test-mod")
            assertEquals("original", target.readText())
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun conflictExplainsWhichInstalledModOwnsTheFile() {
        val archive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = Files.createTempDirectory("reengine-game").toFile()
        try {
            ReEngineModInstallEngine.install(archive, gameDir, "first-mod", "First Mod")
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(archive, gameDir, "second-mod", "Second Mod")
            }
            assertTrue(error.message.orEmpty().contains("First Mod"))
            assertTrue(error.message.orEmpty().contains("installed copy is still present"))
            assertTrue(error.message.orEmpty().contains("natives/x64/objectroot/scene/system/_masters.scn.19"))
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun overlappingModTransfersFileAndPreservesEmptyOriginalState() {
        val firstArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val secondArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = Files.createTempDirectory("reengine-game").toFile()
        val target = File(gameDir, "natives/x64/objectroot/scene/system/_masters.scn.19")
        try {
            ReEngineModInstallEngine.install(firstArchive, gameDir, "first-mod", "First Mod")
            ReEngineModInstallEngine.install(secondArchive, gameDir, "second-mod", "Second Mod")
            assertEquals(byteArrayOf(1, 2, 3).toList(), target.readBytes().toList())
            ReEngineModInstallEngine.uninstall(gameDir, "second-mod")
            assertFalse(target.exists())
            // The first mod's transferred file record is empty, so it can still be cleanly disabled.
            ReEngineModInstallEngine.uninstall(gameDir, "first-mod")
        } finally {
            firstArchive.delete()
            secondArchive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun overlappingModTransferRestoresAndRebacksUpOriginalGameFile() {
        val firstArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val secondArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = Files.createTempDirectory("reengine-game").toFile()
        val target = File(gameDir, "natives/x64/objectroot/scene/system/_masters.scn.19")
        target.parentFile?.mkdirs()
        target.writeText("original game file")
        try {
            ReEngineModInstallEngine.install(firstArchive, gameDir, "first-mod", "First Mod")
            ReEngineModInstallEngine.install(secondArchive, gameDir, "second-mod", "Second Mod")
            assertEquals(byteArrayOf(1, 2, 3).toList(), target.readBytes().toList())
            ReEngineModInstallEngine.uninstall(gameDir, "second-mod")
            assertEquals("original game file", target.readText())
            ReEngineModInstallEngine.uninstall(gameDir, "first-mod")
            assertEquals("original game file", target.readText())
        } finally {
            firstArchive.delete()
            secondArchive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun overlappingModDoesNotDeleteFileChangedOutsideItsOwnerManifest() {
        val firstArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val secondArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = Files.createTempDirectory("reengine-game").toFile()
        val target = File(gameDir, "natives/x64/objectroot/scene/system/_masters.scn.19")
        try {
            ReEngineModInstallEngine.install(firstArchive, gameDir, "first-mod", "First Mod")
            target.writeText("external change")
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(secondArchive, gameDir, "second-mod", "Second Mod")
            }
            assertTrue(error.message.orEmpty().contains("changed since installation"))
            assertEquals("external change", target.readText())
            assertTrue(File(gameDir, ".droiddeck-modmanager/first-mod.json").isFile)
        } finally {
            firstArchive.delete()
            secondArchive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun uninstallRefusesToOverwriteFileChangedAfterInstall() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = Files.createTempDirectory("reengine-game").toFile()
        val target = File(gameDir, "natives/x64/mod.bin")
        try {
            ReEngineModInstallEngine.install(archive, gameDir, "test-mod")
            target.writeText("changed by another process")
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.uninstall(gameDir, "test-mod")
            }
            assertTrue(error.message.orEmpty().contains("changed since this mod was enabled"))
            assertEquals("changed by another process", target.readText())
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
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
