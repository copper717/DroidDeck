package com.droiddeck.launcher.reengine

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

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

    fun import(uri: Uri, catalog: ReEngineModCatalog): ImportResult {
        val originalName = queryDisplayName(uri)
        val extension = originalName.substringAfterLast('.', "").lowercase()
        require(extension in setOf("zip", "rar", "7z")) { "Choose a ZIP, RAR or 7z mod archive" }

        archiveDirectory.mkdirs()
        val id = UUID.randomUUID().toString()
        val archive = ReEngineModStorage.archiveFile(appContext, catalogGameKey, id)
        val download = File(archiveDirectory, "$id.import")
        try {
            val input = resolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Android could not open the selected file")
            input.use { source ->
                FileOutputStream(download).use { destination ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        require(copied <= MAX_ARCHIVE_BYTES) {
                            "Mod archive is larger than the 2 GiB import limit"
                        }
                        destination.write(buffer, 0, read)
                    }
                    destination.fd.sync()
                }
            }

            if (extension == "zip") {
                require(download.renameTo(archive)) { "Could not store the mod archive" }
            } else {
                ReEngineModRepack.toZip(download, archive)
                download.delete()
            }
            val preview = ReEngineModArchive.inspect(archive)
            val compatibility = ReEngineModCompatibility.analyze(preview.files)
            val installation = ReEngineModInstallEngine.analyze(archive, gameName)
            val title = originalName.substringBeforeLast('.').ifBlank { "RE Engine Mod" }
            val entry = ReEngineModEntry(
                id = id,
                title = title,
                archiveName = originalName,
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
            throw error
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
        const val MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024
    }
}
