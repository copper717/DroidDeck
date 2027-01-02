package com.droiddeck.launcher.reengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ReEngineModCatalogTest {
    @Test
    fun savesLoadsAndTogglesMods() {
        val dir = Files.createTempDirectory("reengine-catalog-test").toFile()
        try {
            val file = File(dir, "mods.json")
            val catalog = ReEngineModCatalog(file)
            val mod = ReEngineModEntry(
                id = "infinite-ammo",
                title = "Infinite Ammo",
                archiveName = "infinite-ammo.zip",
                sourceUrl = "https://www.nexusmods.com/",
                enabled = true,
                importedAt = 1234L,
                fileCount = 1,
            )
            catalog.put(mod)
            assertTrue(catalog.setInstalledGame(mod.id, "re2-steam", "Resident Evil 2"))
            catalog.save()

            val loaded = ReEngineModCatalog(file)
            loaded.load()
            assertEquals(1, loaded.all().size)
            assertEquals("Infinite Ammo", loaded.get(mod.id)?.title)
            assertTrue(loaded.get(mod.id)!!.enabled)
            assertEquals("re2-steam", loaded.get(mod.id)?.installedGameKey)
            assertEquals("Resident Evil 2", loaded.get(mod.id)?.installedGameName)
            assertFalse(loaded.get(mod.id)!!.installationVerified)
            assertEquals(1234L, loaded.get(mod.id)?.importedAt)
            assertEquals(1, loaded.get(mod.id)?.fileCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingIdDoesNotChangeCatalog() {
        val dir = Files.createTempDirectory("reengine-catalog-test").toFile()
        try {
            val catalog = ReEngineModCatalog(File(dir, "mods.json"))
            assertFalse(catalog.setEnabled("missing", false))
            assertFalse(catalog.setInstalledGame("missing", "re2", "Resident Evil 2"))
            assertNull(catalog.remove("missing"))
            assertTrue(catalog.all().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
