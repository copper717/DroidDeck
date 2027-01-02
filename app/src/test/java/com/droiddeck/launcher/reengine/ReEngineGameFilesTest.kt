package com.droiddeck.launcher.reengine

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReEngineGameFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun nestedFoldersCanBeOpenedAndNavigatedWithoutEscapingRoot() {
        val root = temp.newFolder()
        val mods = File(root, "mod").apply { mkdir() }
        val logs = File(mods, "logs").apply { mkdir() }
        val log = File(logs, "framework.log").apply { writeText("Exception") }
        assertEquals(listOf(mods), ReEngineGameFiles.list(root, root))
        assertEquals(listOf(logs), ReEngineGameFiles.list(root, mods))
        assertEquals(listOf(log), ReEngineGameFiles.list(root, logs))
        assertEquals(mods.canonicalFile, ReEngineGameFiles.parent(root, logs))
        assertEquals(root.canonicalFile, ReEngineGameFiles.parent(root, root))
        assertEquals("mod/logs/framework.log", ReEngineGameFiles.relativePath(root, log))
    }

    @Test fun anUnreadableOrMissingFolderIsNotReportedAsEmpty() {
        val root = temp.newFolder()
        assertTrue(runCatching { ReEngineGameFiles.list(root, File(root, "missing")) }.isFailure)
    }

    @Test fun exportCopiesFullBytesAndDoesNotModifySource() {
        val root = temp.newFolder()
        val bytes = ByteArray(300_000) { (it % 239).toByte() }
        val file = File(root, "framework.log").apply { writeBytes(bytes) }
        val output = ByteArrayOutputStream()
        ReEngineGameFiles.copyTo(root, file, output)
        assertArrayEquals(bytes, output.toByteArray())
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun exportsFolderAsZipWithoutFollowingLinks() {
        val root = temp.newFolder("game")
        val folder = File(root, "logs").apply { mkdir() }
        File(folder, "empty").mkdir()
        File(folder, "framework.log").writeText("log")
        val outside = temp.newFile("outside").apply { writeText("private") }
        Files.createSymbolicLink(File(folder, "outside").toPath(), outside.toPath())
        val output = ByteArrayOutputStream()
        ReEngineGameFiles.zipFolder(root, folder, output)
        val entries = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(mapOf("empty/" to "", "framework.log" to "log"), entries)
        assertEquals("log", File(folder, "framework.log").readText())
        assertTrue(runCatching { ReEngineGameFiles.zipFolder(root, root, ByteArrayOutputStream()) }.isFailure)
    }

    @Test fun siblingAndExternalSymbolicLinksCannotBeOpenedOrExported() {
        val root = temp.newFolder("game")
        val neighbor = temp.newFolder("game-other")
        val outside = File(neighbor, "private.txt").apply { writeText("private") }
        val link = File(root, "outside.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertTrue(ReEngineGameFiles.list(root, root).isEmpty())
        assertTrue(runCatching { ReEngineGameFiles.copyTo(root, link, ByteArrayOutputStream()) }.isFailure)
        assertTrue(runCatching { ReEngineGameFiles.list(root, neighbor) }.isFailure)
    }
}
