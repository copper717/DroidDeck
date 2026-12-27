package com.droiddeck.launcher.reengine

import java.io.File
import java.util.zip.ZipFile

/** Validates and previews archive entry paths before a mod ZIP is extracted. */
internal object ReEngineModArchive {
    data class Inspection(
        val files: List<String>,
        val totalUncompressedBytes: Long,
    )

    fun normalizeEntryPath(rawPath: String): String? {
        if (rawPath.isBlank() || rawPath.indexOf('\u0000') >= 0) return null

        val path = rawPath.replace('\\', '/')
        if (path.startsWith('/')) return null
        if (Regex("^[A-Za-z]:").containsMatchIn(path)) return null

        // ZIP directory entries commonly end in '/'; remove only that final marker.
        val normalizedInput = path.removeSuffix("/")
        if (normalizedInput.isBlank()) return null
        val parts = normalizedInput.split('/')
        if (parts.any { it.isEmpty() || it == ".." || it == "." }) return null

        return parts.joinToString("/")
    }

    /**
     * Inspects a ZIP without extracting it. Rejects traversal, duplicate normalized
     * names, excessive entry counts, and implausibly large expanded archives.
     */
    fun inspect(archive: File): Inspection {
        require(archive.isFile) { "Mod archive does not exist" }
        val names = HashSet<String>()
        val files = ArrayList<String>()
        var expandedBytes = 0L

        ZipFile(archive).use { zip ->
            val entries = zip.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count++
                require(count <= MAX_ENTRIES) { "Mod archive contains too many entries" }

                val normalized = normalizeEntryPath(entry.name)
                    ?: throw IllegalArgumentException("Unsafe ZIP entry path: ${entry.name}")
                require(names.add(normalized.lowercase())) {
                    "Mod archive contains duplicate paths: $normalized"
                }

                if (!entry.isDirectory) {
                    files += normalized
                    val size = entry.size
                    if (size > 0) {
                        expandedBytes += size
                        require(expandedBytes <= MAX_EXPANDED_BYTES) {
                            "Mod archive expands beyond the safety limit"
                        }
                    }
                }
            }
        }
        require(files.isNotEmpty()) { "Mod archive contains no files" }
        return Inspection(files, expandedBytes)
    }

    private const val MAX_ENTRIES = 20_000
    private const val MAX_EXPANDED_BYTES = 4L * 1024 * 1024 * 1024
}
