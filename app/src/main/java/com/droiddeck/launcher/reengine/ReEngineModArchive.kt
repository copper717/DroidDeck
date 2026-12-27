package com.droiddeck.launcher.reengine

/**
 * Validates archive entry paths before a mod ZIP is extracted.
 *
 * ZIP entries are untrusted input: reject absolute paths, Windows drive paths,
 * parent traversal, and empty interior segments so extraction stays in the mod root.
 */
internal object ReEngineModArchive {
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
}
