package com.droiddeck.launcher.reengine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import java.security.MessageDigest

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
        val detectedRequirements: List<String> = emptyList(),
        val gameProfile: String = "Generic RE Engine",
    )

    fun analyze(archive: File, gameName: String? = null): Analysis {
        val paths = ReEngineModArchive.inspect(archive).files
        val normalized = normalizeModRoot(paths)
        val lowerPaths = normalized.map { it.lowercase() }
        val pakFiles = normalized.filter { it.substringAfterLast('/').endsWith(".pak", true) }
        val hasPak = pakFiles.isNotEmpty()
        val hasNative = normalized.any { it.startsWith("natives/", true) }
        val hasReFrameworkLayout = lowerPaths.any {
            it.startsWith("reframework/") ||
                it.startsWith("firstnatives/") || it.startsWith("pak_mods/")
        }
        val hasFrameworkConfig = lowerPaths.any {
            it.substringAfterLast('/') in setOf("reframework.ini", "dinput8.ini")
        }
        val hasWindowsLoader = normalized.any {
            val ext = it.substringAfterLast('.', "").lowercase()
            ext in setOf("dll", "exe", "asi", "bat", "cmd", "ps1")
        }
        val requirements = buildList {
            if (hasReFrameworkLayout || hasFrameworkConfig) add("REFramework / FirstNatives loader")
            if (hasPak) add("PAK loading or archive invalidation")
            if (hasWindowsLoader) add("Windows executable or native loader")
        }.distinct()
        val profile = when {
            gameName.orEmpty().contains("resident evil 2", true) -> "Resident Evil 2 profile"
            gameName.orEmpty().contains("resident evil 3", true) -> "Resident Evil 3 profile"
            gameName.orEmpty().contains("resident evil 4", true) -> "Resident Evil 4 profile"
            else -> "Generic RE Engine"
        }
        return when {
            hasWindowsLoader -> Analysis(
                Method.FRAMEWORK_OR_PATCHER, normalized,
                "Contains Windows loader/patcher files. Android cannot run these directly. Detected requirements: ${requirements.joinToString().ifBlank { "external loader" }}. No files were installed.",
                false, requirements, profile
            )
            hasReFrameworkLayout || hasFrameworkConfig -> Analysis(
                Method.FRAMEWORK_OR_PATCHER, normalized,
                "REFramework-style mod layout detected. This package requires a compatible REFramework/FirstNatives loader in the selected game; the loader is not assumed to exist, so automatic installation is disabled.",
                false, requirements, profile
            )
            hasPak && hasNative -> Analysis(
                Method.MIXED_PAK_AND_LOOSE, normalized,
                "Mixed package detected (${pakFiles.size} PAK file(s) plus loose files). PAK handling requires a verified game profile and loader; the engine will not partially install this archive.",
                false, requirements, profile
            )
            hasPak -> Analysis(
                Method.PAK_ARCHIVE, normalized,
                "Detected ${pakFiles.size} PAK archive(s)${if (lowerPaths.any { it.startsWith("pak_mods/") }) " under pak_mods/" else ""}. PAK installation requires the correct game-version archive profile or a compatible loose-file loader. No PAK files are modified automatically.",
                false, requirements, profile
            )
            hasNative -> Analysis(
                Method.NATIVE_LOOSE_FILES, normalized,
                "Native loose-file layout detected. Files can be copied with conflict checks and backups, but successful copying does not prove the game loads them.",
                true, requirements, profile
            )
            else -> Analysis(
                Method.UNKNOWN, normalized,
                "No supported RE Engine layout was found. The original archive is preserved and no files will be installed automatically.",
                false, requirements, profile
            )
        }
    }

    /** Installs supported loose-file mods and records exact files/backups for reversible uninstall. */
    fun install(archive: File, gameDir: File, modId: String, modTitle: String? = null): Analysis {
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
        data class OwnershipTransfer(
            val ownerManifest: File,
            val manifestBefore: String,
            val target: File,
            val displacedCopy: File,
            val ownerBackup: File?,
        )
        val ownershipTransfers = ArrayList<OwnershipTransfer>()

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
                var ownerBackupToDelete: File? = null
                var owner = if (target.exists()) findOtherModOwner(stateDir, modId, relative, target) else null
                if (owner != null) {
                    require(owner.installedCopyMatches) {
                        "The conflicting file for ${owner.title ?: owner.modId} has changed since installation ($relative). It was not deleted or replaced because its original contents cannot be verified."
                    }
                    require(!owner.hadOriginal || owner.backupFile?.isFile == true) {
                        "The original game file backup for ${owner.title ?: owner.modId} is missing ($relative). No files were changed."
                    }
                    val ownerManifest = owner.manifestFile
                    val manifestBefore = ownerManifest.readText()
                    val displacedCopy = File(stageDir, "ownership-rollback-${ownershipTransfers.size}.bin")
                    target.copyTo(displacedCopy, overwrite = true)
                    // Return this path to its pre-mod state before transferring ownership.
                    if (owner.hadOriginal) {
                        owner.backupFile!!.copyTo(target, overwrite = true)
                        ownerBackupToDelete = owner.backupFile
                    } else {
                        require(target.delete()) { "Could not safely remove the previous mod's file ($relative)" }
                    }
                    ownershipTransfers += OwnershipTransfer(
                        ownerManifest, manifestBefore, target, displacedCopy, ownerBackupToDelete
                    )
                    removeOwnedPathFromManifest(ownerManifest, relative)
                    owner = null
                }
                val hadOriginal = target.exists()
                if (hadOriginal) {
                    backup.parentFile?.mkdirs()
                    target.copyTo(backup, overwrite = false)
                }
                records.put(
                    JSONObject()
                        .put("path", relative)
                        .put("hadOriginal", hadOriginal)
                        .put("installedSha256", sha256(staged))
                )
                target.parentFile?.mkdirs()
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                installed += target
            }
            val tempManifest = File(stateDir, "$modId.json.part")
            tempManifest.writeText(
                JSONObject()
                    .put("modId", modId)
                    .put("title", modTitle ?: JSONObject.NULL)
                    .put("files", records)
                    .toString()
            )
            Files.move(tempManifest.toPath(), manifest.toPath(), StandardCopyOption.ATOMIC_MOVE)
            ownershipTransfers.forEach { transfer -> transfer.ownerBackup?.delete() }
            deleteTree(stageDir)
            return analysis
        } catch (error: Exception) {
            installed.forEach { it.delete() }
            restoreFromRecords(gameDir, backupDir, records)
            ownershipTransfers.asReversed().forEach { transfer ->
                runCatching {
                    transfer.target.parentFile?.mkdirs()
                    transfer.displacedCopy.copyTo(transfer.target, overwrite = true)
                    transfer.ownerManifest.writeText(transfer.manifestBefore)
                }
            }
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
        // Preflight every target before changing anything, so an external game update
        // cannot cause a half-uninstalled mod or have its files overwritten.
        for (i in 0 until records.length()) {
            val record = records.getJSONObject(i)
            val relative = record.getString("path")
            val target = safeChild(gameDir, relative)
            require(target.isFile && sha256(target) == record.optString("installedSha256")) {
                "Installed file changed since this mod was enabled ($relative). Restore or inspect it manually; no files were removed."
            }
            if (record.optBoolean("hadOriginal")) {
                require(safeChild(backupDir, relative).isFile) {
                    "Original backup missing for $relative; refusing destructive uninstall"
                }
            }
        }
        for (i in records.length() - 1 downTo 0) {
            val record = records.getJSONObject(i)
            val relative = record.getString("path")
            val target = safeChild(gameDir, relative)
            if (record.optBoolean("hadOriginal")) {
                val backup = safeChild(backupDir, relative)
                backup.copyTo(target, overwrite = true)
                backup.delete()
            } else {
                target.delete()
            }
        }
        manifest.delete()
        deleteTree(backupDir)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class ModFileOwner(
        val modId: String,
        val title: String?,
        val installedCopyMatches: Boolean,
        val hadOriginal: Boolean,
        val backupFile: File?,
        val manifestFile: File,
    )

    private fun findOtherModOwner(
        stateDir: File,
        modId: String,
        relative: String,
        currentTarget: File,
    ): ModFileOwner? {
        return stateDir.listFiles().orEmpty()
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) && it.nameWithoutExtension != modId }
            .firstNotNullOfOrNull { manifest ->
                runCatching {
                    val root = JSONObject(manifest.readText())
                    val files = root.optJSONArray("files") ?: JSONArray()
                    val record = (0 until files.length())
                        .map { files.getJSONObject(it) }
                        .firstOrNull { it.optString("path") == relative }
                        ?: return@runCatching null
                    val recordedHash = record.optString("installedSha256")
                    val hadOriginal = record.optBoolean("hadOriginal")
                    val backupFile = if (hadOriginal) {
                        File(stateDir, "backups/${manifest.nameWithoutExtension}/$relative")
                    } else null
                    ModFileOwner(
                        modId = root.optString("modId", manifest.nameWithoutExtension),
                        title = root.optString("title").takeIf { it.isNotBlank() && it != "null" },
                        installedCopyMatches = recordedHash.isNotBlank() &&
                            currentTarget.isFile && sha256(currentTarget) == recordedHash,
                        hadOriginal = hadOriginal,
                        backupFile = backupFile,
                        manifestFile = manifest,
                    )
                }.getOrNull()
            }
    }

    private fun removeOwnedPathFromManifest(manifest: File, relative: String) {
        val root = JSONObject(manifest.readText())
        val files = root.optJSONArray("files") ?: JSONArray()
        val retained = JSONArray()
        for (index in 0 until files.length()) {
            val record = files.getJSONObject(index)
            if (record.optString("path") != relative) retained.put(record)
        }
        root.put("files", retained)
        val partial = File(manifest.parentFile, manifest.name + ".part")
        partial.writeText(root.toString())
        Files.move(
            partial.toPath(), manifest.toPath(),
            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
        )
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
        fun hasKnownLayout(items: List<String>): Boolean = items.any { path ->
            path.startsWith("natives/", true) ||
                path.startsWith("reframework/", true) ||
                path.startsWith("firstnatives/", true) ||
                path.startsWith("pak_mods/", true)
        }
        if (hasKnownLayout(paths)) return paths
        val roots = paths.map { it.substringBefore('/') }.distinct()
        if (roots.size == 1) {
            val prefix = roots.single() + "/"
            val stripped = paths.map { it.removePrefix(prefix) }
            if (hasKnownLayout(stripped)) return stripped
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
