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
internal class ReEngineModImporter(context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val libraryDir = File(context.filesDir, "re-engine-mods")

    data class ImportResult(
        val entry: ReEngineModEntry,
        val archive: File,
        val preview: ReEngineModArchive.Inspection,
    )

    fun import(uri: Uri, catalog: ReEngineModCatalog): ImportResult {
        val originalName = queryDisplayName(uri)
        require(originalName.endsWith(".zip", ignoreCase = true)) {
            "Choose a ZIP mod archive"
        }

        libraryDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val archive = File(libraryDir, "$id.zip")
        try {
            val input = resolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Android could not open the selected file")
            input.use { source ->
                FileOutputStream(archive).use { destination ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        require(copied <= MAX_ARCHIVE_BYTES) {
                            "Mod ZIP is larger than the 2 GiB import limit"
                        }
                        destination.write(buffer, 0, read)
                    }
                    destination.fd.sync()
                }
            }

            val preview = ReEngineModArchive.inspect(archive)
            val compatibility = ReEngineModCompatibility.analyze(preview.files)
            val title = originalName.removeSuffix(".zip").removeSuffix(".ZIP").ifBlank { "RE Engine Mod" }
            val entry = ReEngineModEntry(
                id = id,
                title = title,
                archiveName = originalName,
                enabled = false,
                fileCount = preview.files.size,
                compatibilityBlocked = compatibility.status == ReEngineModCompatibility.Status.BLOCKED,
                compatibilityReason = compatibility.reason,
                compatibilityFiles = compatibility.flaggedFiles,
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
