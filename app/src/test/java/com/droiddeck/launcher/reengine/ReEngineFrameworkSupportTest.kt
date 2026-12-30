package com.droiddeck.launcher.reengine

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReEngineFrameworkSupportTest {
    @get:Rule val temp = TemporaryFolder()

    private fun archive(vararg names: String): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            names.forEach {
                zip.putNextEntry(ZipEntry(it))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }
        return file
    }

    @Test fun candidateImportKeepsOnlyTheRootProxy() {
        val source = archive("dinput8.dll", "openvr_api.dll", "reframework/autorun/example.lua")
        val output = File(temp.root, "prepared.zip")
        ReEngineFrameworkSupport.prepareNonVrPackage(source, output, ReEngineFrameworkSupport.sha256(source))
        ZipFile(output).use { zip ->
            assertEquals(listOf("dinput8.dll"), zip.entries().asSequence().map { it.name }.toList())
            assertArrayEquals(byteArrayOf(1, 2, 3), zip.getInputStream(zip.getEntry("dinput8.dll")).readBytes())
        }
    }

    @Test fun packageWithWrongDigestOrAmbiguousProxyIsRejectedWithoutOutput() {
        val source = archive("dinput8.dll", "DINPUT8.DLL")
        val output = File(temp.root, "prepared.zip")
        assertTrue(runCatching { ReEngineFrameworkSupport.prepareNonVrPackage(source, output, "0".repeat(64)) }.isFailure)
        assertFalse(output.exists())
        assertTrue(runCatching { ReEngineFrameworkSupport.prepareNonVrPackage(source, output, ReEngineFrameworkSupport.sha256(source)) }.isFailure)
        assertFalse(output.exists())
    }

    @Test fun rootLogIsDetectedWithoutAFrameworkSubfolder() {
        val root = temp.newFolder()
        File(root, "DINPUT8.DLL").writeText("proxy")
        File(root, "re2_framework_log.txt").writeText("Commit hash: 186a3435\nREFramework initialized\nException occurred: c000001d")
        File(root, "re2_framework_log.prev.txt").writeText("REFramework initialized")
        val report = ReEngineFrameworkSupport.inspect(root)
        assertTrue(report.proxyPresent)
        assertEquals(2, report.logs.size)
        assertEquals("186a3435", report.commit)
        assertEquals(ReEngineFrameworkSupport.Evidence.ILLEGAL_INSTRUCTION, report.evidence)
    }

    @Test fun previousLogDoesNotProveCurrentInitialization() {
        val root = temp.newFolder()
        File(root, "re2_framework_log.prev.txt").writeText("REFramework initialized")
        assertEquals(ReEngineFrameworkSupport.Evidence.NO_LOG, ReEngineFrameworkSupport.inspect(root).evidence)
        assertEquals(ReEngineFrameworkSupport.Evidence.INITIALIZED, ReEngineFrameworkSupport.classify("REFramework initialized"))
    }

    @Test fun runtimeExceptionTakesPrecedenceOverInitialization() {
        assertEquals(ReEngineFrameworkSupport.Evidence.RUNTIME_EXCEPTION,
            ReEngineFrameworkSupport.classify("REFramework initialized\nException occurred: c0000005"))
        assertEquals(ReEngineFrameworkSupport.Evidence.RUNTIME_EXCEPTION,
            ReEngineFrameworkSupport.classify("REFramework initialized\nSTATUS_ACCESS_VIOLATION"))
    }

    @Test fun logTailRejectsFilesOutsideSelectedGame() {
        val root = temp.newFolder()
        val file = temp.newFile()
        assertTrue(runCatching { ReEngineFrameworkSupport.readTail(root, file) }.isFailure)
    }
}
