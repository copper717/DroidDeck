package com.droiddeck.launcher.reengine

/**
 * Validates archive entry paths before a mod ZIP is extracted.
 *
 * ZIP entries are untrusted input: reject absolute paths, Windows drive paths,
 * parent traversal, and empty paths so extraction can stay inside the mod root.
 */
internal object ReEngineModArchive {
    fun normalizeEntryPath(rawPath: String): String? {
        if (rawPath.isBlank() || rawPath.indexOf('\u0000') >= 0) return null

        val path = rawPath.replace('\\', '/')
        if (path.startsWith('/') || path.startsWith("//")) return null
        if (Regex("^[A-Za-z]:").containsMatchIn(path)) return null

        val parts = path.split('/')
        if (parts.any { it == ".." || it.isEmpty() }) return null

        // Ignore a trailing slash only for directory entries.
        val normalized = parts.joinToString("/")
        if (normalized.isBlank() || normalized == ".") return null
        return normalized
    }
}
