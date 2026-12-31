package com.droiddeck.launcher.reengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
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
    fun installUsesSelectedGameProfileAndReturnsThatAnalysis() {
        val archive = zip("natives/x64/objectroot/mod.bin")
        val gameDir = gameWithBasePak()
        try {
            val result = ReEngineModInstallEngine.install(
                archive, gameDir, "profile-mod", "Profile Mod", "Resident Evil 2",
            )
            assertEquals("Resident Evil 2 profile", result.gameProfile)
            assertEquals(ReEngineModInstallEngine.Method.NATIVE_LOOSE_FILES, result.method)
            assertTrue(result.installableNow)
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun detectsPakArchivesAsInstallablePatches() {
        val archive = zip("pak_mods/example.pak")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertEquals(ReEngineModInstallEngine.Method.PAK_ARCHIVE, result.method)
            assertTrue(result.installableNow)
            assertTrue(result.detectedRequirements.any { it.contains("PAK") })
        } finally {
            archive.delete()
        }
    }

    @Test
    fun detectsMixedPakAndNativePackages() {
        val archive = zip("natives/x64/mod.bin", "example.pak")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertEquals(ReEngineModInstallEngine.Method.MIXED_PAK_AND_LOOSE, result.method)
            assertTrue(result.installableNow)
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
            assertTrue(result.installableNow)
            assertTrue(result.detectedRequirements.contains("REFramework (dinput8.dll) under Proton"))
            assertEquals("Resident Evil 4 profile", result.gameProfile)
        } finally {
            archive.delete()
        }
    }

    @Test
    fun installAndUninstallRestoresOriginalFile() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = gameWithBasePak()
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
    fun frameworkPluginRequiresProxyAndCanBeRemoved() {
        val archive = zip("Mod/reframework/plugins/example.dll", "Mod/reframework/autorun/example.lua")
        val gameDir = gameWithBasePak()
        val plugin = File(gameDir, "reframework/plugins/example.dll")
        try {
            assertTrue(ReEngineModInstallEngine.analyze(archive).installableNow)
            assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(archive, gameDir, "plugin")
            }
            assertFalse(plugin.exists())
            File(gameDir, "dinput8.dll").writeText("proxy fixture")
            ReEngineModInstallEngine.install(archive, gameDir, "plugin")
            assertTrue(plugin.isFile)
            ReEngineModInstallEngine.uninstall(gameDir, "plugin")
            assertFalse(plugin.exists())
            assertTrue(File(gameDir, "dinput8.dll").isFile)
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun corruptBackupIsNeverRestored() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = gameWithBasePak()
        val target = File(gameDir, "natives/x64/mod.bin")
        target.parentFile?.mkdirs()
        target.writeText("original")
        try {
            ReEngineModInstallEngine.install(archive, gameDir, "test-mod")
            val backup = File(gameDir, ".droiddeck-modmanager/backups/test-mod/natives/x64/mod.bin")
            backup.writeText("damaged")
            assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.uninstall(gameDir, "test-mod")
            }
            assertEquals(listOf<Byte>(1, 2, 3), target.readBytes().toList())
            assertEquals("damaged", backup.readText())
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun conflictExplainsWhichInstalledModOwnsTheFile() {
        val archive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = gameWithBasePak()
        try {
            ReEngineModInstallEngine.install(archive, gameDir, "first-mod", "First Mod")
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(archive, gameDir, "second-mod", "Second Mod")
            }
            assertTrue(error.message.orEmpty().contains("First Mod"))
            assertTrue(error.message.orEmpty().contains("already owned by First Mod"))
            assertTrue(error.message.orEmpty().contains("natives/x64/objectroot/scene/system/_masters.scn.19"))
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun overlappingModIsRejectedWithoutChangingFirstOwnersFiles() {
        val firstArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val secondArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = gameWithBasePak()
        val target = File(gameDir, "natives/x64/objectroot/scene/system/_masters.scn.19")
        try {
            ReEngineModInstallEngine.install(firstArchive, gameDir, "first-mod", "First Mod")
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(secondArchive, gameDir, "second-mod", "Second Mod")
            }
            assertTrue(error.message.orEmpty().contains("First Mod"))
            assertEquals(byteArrayOf(1, 2, 3).toList(), target.readBytes().toList())
            assertTrue(File(gameDir, ".droiddeck-modmanager/first-mod.json").isFile)
            assertFalse(File(gameDir, ".droiddeck-modmanager/second-mod.json").exists())
            ReEngineModInstallEngine.uninstall(gameDir, "first-mod")
            assertFalse(target.exists())
        } finally {
            firstArchive.delete()
            secondArchive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun overlappingModConflictPreservesOriginalGameFile() {
        val firstArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val secondArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = gameWithBasePak()
        val target = File(gameDir, "natives/x64/objectroot/scene/system/_masters.scn.19")
        target.parentFile?.mkdirs()
        target.writeText("original game file")
        try {
            ReEngineModInstallEngine.install(firstArchive, gameDir, "first-mod", "First Mod")
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(secondArchive, gameDir, "second-mod", "Second Mod")
            }
            assertTrue(error.message.orEmpty().contains("First Mod"))
            assertEquals(byteArrayOf(1, 2, 3).toList(), target.readBytes().toList())
            ReEngineModInstallEngine.uninstall(gameDir, "first-mod")
            assertEquals("original game file", target.readText())
        } finally {
            firstArchive.delete()
            secondArchive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun overlappingModDoesNotOverwriteFileChangedOutsideItsOwnerManifest() {
        val firstArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val secondArchive = zip("natives/x64/objectroot/scene/system/_masters.scn.19")
        val gameDir = gameWithBasePak()
        val target = File(gameDir, "natives/x64/objectroot/scene/system/_masters.scn.19")
        try {
            ReEngineModInstallEngine.install(firstArchive, gameDir, "first-mod", "First Mod")
            target.writeText("external change")
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(secondArchive, gameDir, "second-mod", "Second Mod")
            }
            assertTrue(error.message.orEmpty().contains("First Mod"))
            assertEquals("external change", target.readText())
            assertTrue(File(gameDir, ".droiddeck-modmanager/first-mod.json").isFile)
        } finally {
            firstArchive.delete()
            secondArchive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun normalizesRepeatedNativeRoot() {
        val archive = zip("natives/natives/x64/mod.bin")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertEquals(listOf("natives/x64/mod.bin"), result.files)
            assertTrue(result.installableNow)
        } finally {
            archive.delete()
        }
    }

    @Test
    fun detectsNativeModWhenReadmeSharesWrapperFolder() {
        val archive = zip("ModFolder/natives/x64/mod.bin", "ModFolder/readme.txt", "extra.txt")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertEquals(ReEngineModInstallEngine.Method.NATIVE_LOOSE_FILES, result.method)
            assertTrue(result.files.contains("natives/x64/mod.bin"))
            assertTrue(result.installableNow)
        } finally {
            archive.delete()
        }
    }

    @Test
    fun normalizesRepeatedNativeRootWhenReadmeIsPresent() {
        val archive = zip("natives/natives/x64/mod.bin", "readme.txt")
        try {
            val result = ReEngineModInstallEngine.analyze(archive, "Resident Evil 2")
            assertTrue(result.files.contains("natives/x64/mod.bin"))
            assertTrue(result.installableNow)
        } finally {
            archive.delete()
        }
    }

    @Test
    fun installsIntoExistingPathUsingItsActualCase() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = gameWithBasePak()
        val target = File(gameDir, "Natives/X64/Mod.bin")
        target.parentFile?.mkdirs()
        target.writeText("original")
        try {
            ReEngineModInstallEngine.install(archive, gameDir, "case-mod")
            assertEquals(byteArrayOf(1, 2, 3).toList(), target.readBytes().toList())
            assertFalse(File(gameDir, "natives/x64/mod.bin").exists())
            ReEngineModInstallEngine.uninstall(gameDir, "case-mod")
            assertEquals("original", target.readText())
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun recoversInterruptedInstallAndAllowsRetry() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = gameWithBasePak()
        val stateDir = File(gameDir, ".droiddeck-modmanager")
        val target = File(gameDir, "natives/x64/mod.bin")
        val backup = File(stateDir, "backups/retry-mod/natives/x64/mod.bin")
        val journal = File(stateDir, "retry-mod.install-transaction.json")
        val stage = File(stateDir, "stage-retry-mod")
        try {
            target.parentFile?.mkdirs()
            target.writeBytes(byteArrayOf(1, 2, 3))
            backup.parentFile?.mkdirs()
            backup.writeText("original")
            stage.mkdirs()
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(byteArrayOf(1, 2, 3))
                .joinToString("") { "%02x".format(it) }
            val records = JSONArray().put(
                JSONObject()
                    .put("path", "natives/x64/mod.bin")
                    .put("archivePath", "natives/x64/mod.bin")
                    .put("hadOriginal", true)
                    .put("installedSha256", digest)
            )
            stateDir.mkdirs()
            journal.writeText(
                JSONObject().put("version", 1).put("modId", "retry-mod").put("files", records).toString()
            )

            ReEngineModInstallEngine.install(archive, gameDir, "retry-mod")
            assertEquals(byteArrayOf(1, 2, 3).toList(), target.readBytes().toList())
            assertTrue(File(stateDir, "retry-mod.json").isFile)
            ReEngineModInstallEngine.uninstall(gameDir, "retry-mod")
            assertEquals("original", target.readText())
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun recoversInterruptedUninstallAndAllowsRetry() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = gameWithBasePak()
        val stateDir = File(gameDir, ".droiddeck-modmanager")
        val target = File(gameDir, "natives/x64/mod.bin")
        val stage = File(stateDir, "uninstall-stage-test-mod/natives/x64/mod.bin")
        val journal = File(stateDir, "test-mod.uninstall-transaction.json")
        fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        try {
            target.parentFile?.mkdirs()
            target.writeText("original")
            ReEngineModInstallEngine.install(archive, gameDir, "test-mod")
            val installedBytes = target.readBytes()
            stage.parentFile?.mkdirs()
            stage.writeBytes(installedBytes)
            target.writeText("original")
            val records = JSONArray().put(
                JSONObject()
                    .put("path", "natives/x64/mod.bin")
                    .put("hadOriginal", true)
                    .put("installedSha256", hash(installedBytes))
                    .put("backupSha256", hash("original".toByteArray()))
            )
            journal.writeText(
                JSONObject().put("version", 1).put("modId", "test-mod").put("files", records).toString()
            )

            ReEngineModInstallEngine.uninstall(gameDir, "test-mod")
            assertEquals("original", target.readText())
            assertFalse(File(stateDir, "test-mod.json").exists())
            assertFalse(journal.exists())
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun uninstallRefusesToOverwriteFileChangedAfterInstall() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = gameWithBasePak()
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

    @Test
    fun refusesNativeModWhenGameBasePakIsMissing() {
        val archive = zip("natives/x64/mod.bin")
        val gameDir = Files.createTempDirectory("reengine-game").toFile()
        try {
            val error = assertThrows(IllegalArgumentException::class.java) {
                ReEngineModInstallEngine.install(archive, gameDir, "missing-base")
            }
            assertTrue(error.message.orEmpty().contains(ReEngineModPak.BASE))
            assertFalse(File(gameDir, "natives/x64/mod.bin").exists())
        } finally {
            archive.delete()
            gameDir.deleteRecursively()
        }
    }

    private fun gameWithBasePak(): File {
        val dir = Files.createTempDirectory("reengine-game").toFile()
        val resource = File.createTempFile("reengine-base", ".bin")
        try {
            resource.writeText("base resource")
            ReEngineModPak.write(File(dir, ReEngineModPak.BASE), listOf("natives/x64/base-fixture.bin" to resource))
            return dir
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        } finally {
            resource.delete()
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
