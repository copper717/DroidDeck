package com.droiddeck.launcher.reengine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

/**
 * RE Engine mod installer. It identifies the mod's delivery method before touching
 * the game. The RE2R loose-file route is supported; PAK invalidation requires the
 * game-version-specific archive hash table and is intentionally never guessed.
 */
internal object ReEngineModInstallEngine {
    enum class Method { NATIVE_LOOSE_FILES, PAK_ARCHIVE, MIXED_PAK_AND_LOOSE, FRAMEWORK_OR_PATCHER, UNKNOWN }

    data class Analysis(
        val method: Method,
        val files: List<String>,
        val explanation: String,
        val installableNow: Boolean,
    )

    fun analyze(archive: File): Analysis {
        val paths = ReEngineModArchive.inspect(archive).files
        val normalized = normalizeModRoot(paths)
        val hasPak = normalized.any { it.substringAfterLast('/').endsWith(".pak", true) }
        val hasNative = normalized.any { it.startsWith("natives/", true) }
        val hasWindowsLoader = normalized.any {
            val ext = it.substringAfterLast('.', "").lowercase()
            ext in setOf("dll", "exe", "asi", "bat", "cmd", "ps1")
        }
        return when {
            hasWindowsLoader -> Analysis(
                Method.FRAMEWORK_OR_PATCHER, normalized,
                "Contains Windows loader/patcher files. Android cannot run these directly; a compatible game-side loader is required.",
                false
            )
            hasPak && hasNative -> Analysis(
                Method.MIXED_PAK_AND_LOOSE, normalized,
                "This mod mixes PAK archives and loose files. PAK loading/invalidation must be handled as a separate verified install step; no partial install is allowed.",
                false
            )
            hasPak -> Analysis(
                Method.PAK_ARCHIVE, normalized,
                "PAK mod detected. RE2R Fluffy-style installation requires matching game archive entries to be invalidated. This engine will not rename or edit PAKs blindly.",
                false
            )
            hasNative -> Analysis(
                Method.NATIVE_LOOSE_FILES, normalized,
                "Native loose-file mod detected. The engine can install these files with conflict checks and backups; game version compatibility still needs testing.",
                true
            )
            else -> Analysis(
                Method.UNKNOWN, normalized,
                "No known RE Engine install layout was found. The archive is kept untouched and will not be installed automatically.",
                false
            )
        }
    }

    /** Installs supported loose-file mods and records exact files/backups for reversible uninstall. */
    fun install(archive: File, gameDir: File, modId: String): Analysis {
        require(modId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "Invalid mod ID" }
        require(gameDir.isDirectory && gameDir.canWrite()) { "DroidDeck cannot write to this game's folder" }
        val analysis = analyze(archive)
        require(analysis.installableNow) { analysis.explanation }
        val targetFiles = analysis.files.filter { it.startsWith("natives/", true) }
        require(targetFiles.isNotEmpty()) { "No native files found after archive layout detection" }

        val stateDir = File(gameDir, ".droiddeck-modmanager")
        val manifest = File(stateDir, "$modId.json")
        require(!manifest.exists()) { "This mod is already installed in the selected game" }
        stateDir.mkdirs()
        val backupDir = File(stateDir, "backups/$modId")
        val stageDir = File(stateDir, "stage-$modId")
        deleteTree(stageDir)
        stageDir.mkdirs()
        val records = JSONArray()
        val installed = ArrayList<File>()

        try {
            ZipFile(archive).use { zip ->
                for (relative in targetFiles) {
                    val entry = zip.getEntry(relative) ?: zip.entries().asSequence()
                        .firstOrNull { normalizeModRoot(listOf(it.name)).firstOrNull() == relative }
                    require(entry != null && !entry.isDirectory) { "Archive entry missing: $relative" }
                    val staged = safeChild(stageDir, relative)
                    staged.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input -> staged.outputStream().use(input::copyTo) }
                }
            }
            for (relative in targetFiles) {
                val staged = safeChild(stageDir, relative)
                val target = safeChild(gameDir, relative)
                require(!target.isDirectory) { "Mod target is a directory: $relative" }
                val backup = safeChild(backupDir, relative)
                if (target.exists()) {
                    // Don't overwrite files managed by another mod or pre-existing mod-manager backup.
                    require(!isManagedByAnotherMod(stateDir, modId, relative)) {
                        "File conflict with another installed mod: $relative"
                    }
                    backup.parentFile?.mkdirs()
                    target.copyTo(backup, overwrite = false)
                }
                records.put(JSONObject().put("path", relative).put("hadOriginal", target.exists()))
                target.parentFile?.mkdirs()
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                installed += target
            }
            val tempManifest = File(stateDir, "$modId.json.part")
            tempManifest.writeText(JSONObject().put("modId", modId).put("files", records).toString())
            Files.move(tempManifest.toPath(), manifest.toPath(), StandardCopyOption.ATOMIC_MOVE)
            deleteTree(stageDir)
            return analysis
        } catch (error: Exception) {
            installed.forEach { it.delete() }
            restoreFromRecords(gameDir, backupDir, records)
            deleteTree(stageDir)
            throw error
        }
    }

    fun uninstall(gameDir: File, modId: String) {
        val stateDir = File(gameDir, ".droiddeck-modmanager")
        val manifest = File(stateDir, "$modId.json")
        require(manifest.isFile) { "This mod is not installed in the selected game" }
        val root = JSONObject(manifest.readText())
        val records = root.optJSONArray("files") ?: JSONArray()
        val backupDir = File(stateDir, "backups/$modId")
        for (i in records.length() - 1 downTo 0) {
            val record = records.getJSONObject(i)
            val relative = record.getString("path")
            val target = safeChild(gameDir, relative)
            if (record.optBoolean("hadOriginal")) {
                val backup = safeChild(backupDir, relative)
                require(backup.isFile) { "Original backup missing for $relative; refusing destructive uninstall" }
                backup.copyTo(target, overwrite = true)
                backup.delete()
            } else {
                target.delete()
            }
        }
        manifest.delete()
        deleteTree(backupDir)
    }

    private fun isManagedByAnotherMod(stateDir: File, modId: String, relative: String): Boolean {
        return stateDir.listFiles().orEmpty()
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) && it.nameWithoutExtension != modId }
            .any { manifest ->
                runCatching {
                    val files = JSONObject(manifest.readText()).optJSONArray("files") ?: JSONArray()
                    (0 until files.length()).any { index -> files.getJSONObject(index).optString("path") == relative }
                }.getOrDefault(false)
            }
    }

    private fun restoreFromRecords(gameDir: File, backupDir: File, records: JSONArray) {
        for (i in records.length() - 1 downTo 0) {
            runCatching {
                val record = records.getJSONObject(i)
                val target = safeChild(gameDir, record.getString("path"))
                if (record.optBoolean("hadOriginal")) {
                    safeChild(backupDir, record.getString("path")).copyTo(target, overwrite = true)
                } else target.delete()
            }
        }
    }

    /** Removes one common archive wrapper folder while preserving the native root. */
    private fun normalizeModRoot(paths: List<String>): List<String> {
        if (paths.any { it.startsWith("natives/", true) }) return paths
        val roots = paths.map { it.substringBefore('/') }.distinct()
        if (roots.size == 1) {
            val prefix = roots.single() + "/"
            val stripped = paths.map { it.removePrefix(prefix) }
            if (stripped.any { it.startsWith("natives/", true) }) return stripped
        }
        return paths
    }

    private fun safeChild(root: File, relative: String): File {
        val normalized = ReEngineModArchive.normalizeEntryPath(relative)
            ?: throw IllegalArgumentException("Unsafe mod path: $relative")
        val child = File(root, normalized)
        val rootPath = root.canonicalPath + File.separator
        require(child.canonicalPath.startsWith(rootPath)) { "Mod path escapes the game folder" }
        return child
    }

    private fun deleteTree(file: File) {
        if (!file.exists()) return
        file.walkBottomUp().forEach { it.delete() }
    }
}
