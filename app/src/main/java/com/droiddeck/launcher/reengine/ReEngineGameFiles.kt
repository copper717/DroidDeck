package com.droiddeck.launcher.reengine

import java.io.File
import java.io.OutputStream

internal object ReEngineGameFiles {
    fun checked(root: File, file: File): File {
        val base = root.canonicalFile
        val target = file.canonicalFile
        require(base.isDirectory && target.toPath().startsWith(base.toPath())) {
            "The selected item is outside the game folder or the game is unavailable."
        }
        return target
    }

    fun list(root: File, folder: File): List<File> {
        val directory = checked(root, folder)
        require(directory.isDirectory) { "The selected folder is unavailable." }
        return (directory.listFiles() ?: error("Could not read the game folder."))
            .filter { runCatching { checked(root, it); true }.getOrDefault(false) }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }, { it.name }))
    }

    fun parent(root: File, folder: File): File {
        val base = root.canonicalFile
        val directory = checked(base, folder)
        return if (directory == base) base else checked(base, directory.parentFile ?: base)
    }

    fun relativePath(root: File, file: File): String =
        checked(root, file).relativeTo(root.canonicalFile).invariantSeparatorsPath.ifEmpty { "/" }

    fun copyTo(root: File, file: File, output: OutputStream) {
        val source = checked(root, file)
        require(source.isFile) { "The selected file is unavailable." }
        source.inputStream().use { it.copyTo(output) }
    }

    fun canPreview(file: File): Boolean =
        file.extension.lowercase() in setOf("txt", "log", "ini", "cfg", "json", "xml", "lua", "csv", "md")
}
