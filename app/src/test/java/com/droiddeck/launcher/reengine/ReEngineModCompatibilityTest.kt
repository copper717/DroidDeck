package com.droiddeck.launcher.reengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReEngineModCompatibilityTest {
    @Test
    fun flagsWindowsExecutableAndExplainsWhy() {
        val result = ReEngineModCompatibility.analyze(
            listOf("re2/arc/character.arc", "tools/patch.exe", "readme.txt")
        )

        assertEquals(ReEngineModCompatibility.Status.BLOCKED, result.status)
        assertTrue(result.flaggedFiles.contains("tools/patch.exe"))
        assertTrue(result.reason.contains("Windows"))
        assertTrue(result.reason.contains("Android"))
    }

    @Test
    fun ordinaryArchiveFilesAreMarkedForReviewNotConfirmedCompatible() {
        val result = ReEngineModCompatibility.analyze(
            listOf("re2/arc/character.arc", "modinfo.ini")
        )

        assertEquals(ReEngineModCompatibility.Status.REVIEW, result.status)
        assertTrue(result.flaggedFiles.isEmpty())
        assertTrue(result.reason.contains("not proof"))
    }

    @Test
    fun recognizedFrameworkPluginRequiresReviewRatherThanBeingBlocked() {
        val result = ReEngineModCompatibility.analyze(listOf("reframework/plugins/Loader.DLL"))
        assertEquals(ReEngineModCompatibility.Status.REVIEW, result.status)
        assertTrue(result.reason.contains("unverified"))
    }

    @Test
    fun detectsWindowsExtensionsCaseInsensitively() {
        val result = ReEngineModCompatibility.analyze(listOf("plugins/Loader.DLL"))

        assertEquals(ReEngineModCompatibility.Status.BLOCKED, result.status)
    }
}
