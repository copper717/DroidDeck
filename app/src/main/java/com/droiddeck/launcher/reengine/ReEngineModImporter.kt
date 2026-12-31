package com.droiddeck.launcher.reengine

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Imports a user-selected ZIP into DroidDeck's private RE Engine mod library.
 * The original game directory is never touched by this class.
 */
internal class ReEngineModImporter(context: Context, gameKey: String, private val gameName: String) {
    private val resolver: ContentResolver = context.contentResolver
    private val libraryDir = ReEngineModStorage.gameLibraryDir(context, gameKey)
    private val archiveDirectory = File(libraryDir, "archives")
    private val catalogGameKey = gameKey
    private val appContext = context

    data class ImportResult(
        val entry: ReEngineModEntry,
        val archive: File,
        val preview: ReEngineModArchive.Inspection,
    )

    fun import(uri: Uri, catalog: ReEngineModCatalog, frameworkOnly: Boolean = false): ImportResult =
        importArchive(queryDisplayName(uri), catalog, frameworkOnly) {
            resolver.openInputStream(uri) ?: error("Android could not open the selected file")
        }

    fun downloadOfficialFramework(catalog: ReEngineModCatalog): ImportResult {
        val connection = URL(ReEngineFrameworkSupport.PACKAGE_URL).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            return importArchive("REFramework.zip", catalog, true) {
                require(connection.responseCode == 200) { "REFramework download failed: HTTP ${connection.responseCode}" }
                connection.inputStream
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun importArchive(
        originalName: String, catalog: ReEngineModCatalog, frameworkOnly: Boolean, openSource: () -> InputStream,
    ): ImportResult {
        val extension = originalName.substringAfterLast('.', "").lowercase()
        require(extension in setOf("zip", "rar", "7z")) { "Choose a ZIP, RAR or 7z mod archive" }

        require(!frameworkOnly || extension == "zip") { "Choose the official REFramework.zip package." }

        archiveDirectory.mkdirs()
        val id = UUID.randomUUID().toString()
        val archive = ReEngineModStorage.archiveFile(appContext, catalogGameKey, id)
        val download = File(archiveDirectory, "$id.import")
        try {
            openSource().use { source ->
                FileOutputStream(download).use { destination ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        require(copied <= if (frameworkOnly) MAX_FRAMEWORK_BYTES else MAX_ARCHIVE_BYTES) {
                            "Archive exceeds the permitted import size"
                        }
                        destination.write(buffer, 0, read)
                    }
                    destination.fd.sync()
                }
            }

            if (frameworkOnly) {
                ReEngineFrameworkSupport.prepareNonVrPackage(download, archive)
                download.delete()
            } else if (extension == "zip") {
                require(download.renameTo(archive)) { "Could not store the mod archive" }
            } else {
                ReEngineModRepack.toZip(download, archive)
                download.delete()
            }
            val preview = ReEngineModArchive.inspect(archive)
            val thumbnail = extractThumbnail(archive, ReEngineModStorage.thumbnailFile(appContext, catalogGameKey, id))
            val installation = ReEngineModInstallEngine.analyze(archive, gameName)
            val compatibility = ReEngineModCompatibility.analyze(installation.files)
            val title = if (frameworkOnly) "REFramework (ARM64EC)" else originalName.substringBeforeLast('.').ifBlank { "RE Engine Mod" }
            val entry = ReEngineModEntry(
                id = id,
                title = title,
                archiveName = originalName,
                thumbnailPath = thumbnail?.absolutePath,
                sourceUrl = if (frameworkOnly) ReEngineFrameworkSupport.RELEASE_URL else null,
                enabled = false,
                fileCount = preview.files.size,
                compatibilityBlocked = compatibility.status == ReEngineModCompatibility.Status.BLOCKED,
                compatibilityReason = compatibility.reason,
                compatibilityFiles = compatibility.flaggedFiles,
                installationMethod = installation.method.name,
                installationExplanation = "${installation.gameProfile}: ${installation.explanation}",
                installableNow = installation.installableNow && compatibility.status != ReEngineModCompatibility.Status.BLOCKED,
            )
            catalog.put(entry)
            try {
                catalog.save()
            } catch (error: Exception) {
                catalog.remove(id)
                throw error
            }
            return ImportResult(entry, archive, preview)
        } catch (error: Exception) {
            download.delete()
            archive.delete()
            ReEngineModStorage.thumbnailFile(appContext, catalogGameKey, id).delete()
            throw error
        }
    }


    /** Extracts one bounded image preview; no arbitrary archive paths are written to disk. */
    private fun extractThumbnail(archive: File, destination: File): File? {
        val preferred = listOf("preview.jpg", "preview.jpeg", "preview.png", "preview.webp",
            "thumbnail.jpg", "thumbnail.png", "mod.jpg", "mod.png")
        ZipFile(archive).use { zip ->
            val entries = zip.entries()
            val candidates = mutableListOf<java.util.zip.ZipEntry>()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name.substringAfterLast('/').lowercase()
                if (!entry.isDirectory && entry.size in 1..(8L * 1024 * 1024) &&
                    (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp"))) {
                    candidates += entry
                }
            }
            val chosen = candidates.minByOrNull { entry ->
                val index = preferred.indexOf(entry.name.substringAfterLast('/').lowercase())
                if (index < 0) Int.MAX_VALUE else index
            } ?: return null
            destination.parentFile?.mkdirs()
            zip.getInputStream(chosen).use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 8 * 1024 * 1024) { destination.delete(); return null }
                        output.write(buffer, 0, count)
                    }
                }
            }
            return destination.takeIf { it.isFile && it.length() > 0 }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "mod.zip"
    }

    private companion object {
        const val MAX_FRAMEWORK_BYTES = 128L * 1024 * 1024
        const val MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024
    }
}
