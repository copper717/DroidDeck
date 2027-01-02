package com.droiddeck.launcher.reengine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
        val paths = normalizeModRoot(ReEngineModArchive.inspect(archive).files)
        require(paths.map { it.lowercase() }.distinct().size == paths.size) {
            "Archive contains paths that collide after mod-folder normalization"
        }
        val lowerPaths = paths.map { it.lowercase() }
        val pakFiles = paths.filter { it.substringAfterLast('/').endsWith(".pak", true) }
        val hasPak = pakFiles.isNotEmpty()
        val hasNative = paths.any { it.startsWith("natives/", true) }
        val hasFrameworkLayout = lowerPaths.any { it.startsWith("reframework/") || it == "dinput8.dll" }
        val hasUnsupportedLoader = lowerPaths.any {
            it.startsWith("firstnatives/") || it.substringAfterLast('/') in setOf("reframework.ini", "dinput8.ini")
        }
        val hasWindowsLoader = lowerPaths.any {
            it.substringAfterLast('.', "") in setOf("dll", "exe", "asi", "bat", "cmd", "ps1", "msi") &&
                it != "dinput8.dll" && it !in VR_DLLS && !ReEngineModCompatibility.isFrameworkPlugin(it)
        }
        val requirements = buildList {
            if (hasFrameworkLayout) add("REFramework (dinput8.dll) under Proton")
            if (hasPak) add("PAK patch slot")
            if (hasNative) add("Original PAK entry invalidation")
            if (hasUnsupportedLoader) add("Unsupported loader")
            if (hasWindowsLoader) add("Windows executable or native loader")
        }
        val profile = when {
            gameName.orEmpty().contains("resident evil 2", true) -> "Resident Evil 2 profile"
            gameName.orEmpty().contains("resident evil 3", true) -> "Resident Evil 3 profile"
            gameName.orEmpty().contains("resident evil 4", true) -> "Resident Evil 4 profile"
            else -> "Generic RE Engine"
        }
        val method = when {
            hasWindowsLoader || hasUnsupportedLoader || hasFrameworkLayout -> Method.FRAMEWORK_OR_PATCHER
            hasPak && hasNative -> Method.MIXED_PAK_AND_LOOSE
            hasPak -> Method.PAK_ARCHIVE
            hasNative -> Method.NATIVE_LOOSE_FILES
            else -> Method.UNKNOWN
        }
        val supported = !hasWindowsLoader && !hasUnsupportedLoader && method != Method.UNKNOWN
        val explanation = when {
            hasWindowsLoader -> "Contains Windows loader or patcher files other than REFramework's dinput8.dll. Nothing is installed."
            hasUnsupportedLoader -> "Needs a loader that is not supported. Nothing is installed."
            method == Method.UNKNOWN -> "No supported RE Engine layout was found. Nothing is installed."
            hasFrameworkLayout && !hasNative && !hasPak -> "REFramework files use Proton’s native DLL override. Copying does not prove initialization or menu stability."
            else -> "Native files are installed loose after matching original PAK entries are invalidated; supplied PAK files are added as patch archives. Copying does not prove in-game loading."
        }
        return Analysis(method, paths, explanation, supported, requirements, profile)
    }

    fun install(archive: File, gameDir: File, modId: String, modTitle: String? = null, gameName: String? = null): Analysis {
        require(modId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "Invalid mod ID" }
        require(gameDir.isDirectory && gameDir.canWrite()) { "DroidDeck cannot write to this game's folder" }
        recoverTransactions(gameDir, modId)

        val analysis = analyze(archive, gameName)
        require(analysis.installableNow) { analysis.explanation }

        if (analysis.files.any(ReEngineModCompatibility::isFrameworkPlugin) &&
            analysis.files.none { it.equals("dinput8.dll", true) }) {
            require(resolveExistingCase(gameDir, "dinput8.dll").isFile) {
                "Enable the compatible REFramework proxy before installing native plugins."
            }
        }

        val stateDir = File(gameDir, STATE_DIRECTORY)
        require(stateDir.exists() || stateDir.mkdirs()) { "Could not create mod-manager state directory" }
        val manifest = File(stateDir, "$modId.json")
        require(!manifest.exists()) { "This mod is already installed in the selected game" }
        val backupDir = File(stateDir, "backups/$modId")
        val stageDir = File(stateDir, "stage-$modId")
        val journal = File(stateDir, "$modId.install-transaction.json")
        require(!backupDir.exists()) { "An earlier backup for this mod needs recovery before reinstalling; no game files were changed." }
        require(!journal.exists()) { "An unfinished installation transaction needs recovery before continuing." }
        deleteTree(stageDir)
        require(stageDir.mkdirs()) { "Could not create a safe staging directory" }
        File(stageDir, ".install-staging").writeText("1")

        val planned = JSONArray()
        var pakInvalidations: List<PakInvalidationRecord> = emptyList()
        try {
            val targets = stageFiles(archive, gameDir, stageDir, analysis.files)
            require(targets.isNotEmpty()) { "No installable files found after archive layout detection" }
            val resolved = targets.map { (stagedPath, targetPath) ->
                val target = resolveExistingCase(gameDir, targetPath)
                val relative = gameDir.toPath().relativize(target.toPath()).toString().replace(File.separatorChar, '/')
                val owner = findOtherModOwner(stateDir, modId, relative)
                require(owner == null) { "This file is already owned by $owner ($relative). Disable that mod before installing this one." }
                require(!target.exists() || target.isFile) { "Mod target is not a regular file: $relative" }
                Triple(stagedPath, relative, target)
            }

            for ((archivePath, relative, target) in resolved) {
                val staged = safeChild(stageDir, archivePath)
                val hadOriginal = target.isFile
                val backup = safeChild(backupDir, relative)
                if (hadOriginal) {
                    require(backup.parentFile?.exists() == true || backup.parentFile?.mkdirs() == true) {
                        "Could not create backup folder for $relative"
                    }
                    target.copyTo(backup, overwrite = false)
                    FileOutputStream(backup, true).use { it.fd.sync() }
                }
                planned.put(JSONObject()
                    .put("path", relative)
                    .put("archivePath", archivePath)
                    .put("hadOriginal", hadOriginal)
                    .put("originalSha256", if (hadOriginal) sha256(backup) else JSONObject.NULL)
                    .put("installedSha256", sha256(staged)))
            }

            val nativePaths = analysis.files.filter { it.startsWith("natives/", true) }
            val invalidationPlan = planPakInvalidations(gameDir, nativePaths)
            pakInvalidations = invalidationPlan.records
            writeAtomic(journal, JSONObject()
                .put("version", 2)
                .put("modId", modId)
                .put("files", planned)
                .put("pakInvalidations", encodePakInvalidations(pakInvalidations))
                .toString())

            applyPakInvalidations(gameDir, pakInvalidations)
            for (index in 0 until planned.length()) {
                val record = planned.getJSONObject(index)
                val target = safeChild(gameDir, record.getString("path"))
                val staged = safeChild(stageDir, record.getString("archivePath"))
                require(target.parentFile?.exists() == true || target.parentFile?.mkdirs() == true) {
                    "Could not create game folder for ${record.getString("path")}"
                }
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }

            writeAtomic(manifest, JSONObject()
                .put("modId", modId)
                .put("title", modTitle ?: JSONObject.NULL)
                .put("files", planned)
                .put("pakInvalidations", encodePakInvalidations(pakInvalidations))
                .toString())
            runCatching { journal.delete() }
            runCatching { deleteTree(stageDir) }
            if (pakInvalidations.isEmpty() && (0 until planned.length()).none { planned.getJSONObject(it).optBoolean("hadOriginal") }) {
                runCatching { deleteTree(backupDir) }
            }
            val warnings = invalidationPlan.warnings
            return if (warnings.isEmpty()) analysis else analysis.copy(
                explanation = analysis.explanation + "\n" + warnings.joinToString("\n")
            )
        } catch (error: Exception) {
            if (manifest.isFile) {
                runCatching { journal.delete() }
                runCatching { deleteTree(stageDir) }
                return analysis
            }
            if (journal.isFile) {
                try {
                    rollbackInstall(gameDir, backupDir, stageDir, journal)
                } catch (rollbackError: Exception) {
                    error.addSuppressed(rollbackError)
                }
            } else {
                runCatching { deleteTree(stageDir) }
                runCatching { deleteTree(backupDir) }
            }
            throw error
        }
    }

    fun uninstall(gameDir: File, modId: String) {
        require(modId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "Invalid mod ID" }
        recoverTransactions(gameDir, modId)
        val stateDir = File(gameDir, STATE_DIRECTORY)
        val manifest = File(stateDir, "$modId.json")
        require(manifest.isFile) { "This mod is not installed in the selected game" }
        val manifestRoot = JSONObject(manifest.readText())
        val records = manifestRoot.optJSONArray("files")
            ?: throw IllegalStateException("The installation record is damaged; no files were changed.")
        val pakInvalidations = decodePakInvalidations(manifestRoot)
        val backupDir = File(stateDir, "backups/$modId")
        val stageDir = File(stateDir, "uninstall-stage-$modId")
        val journal = File(stateDir, "$modId.uninstall-transaction.json")
        require(!journal.exists()) { "An unfinished uninstall transaction needs recovery before continuing." }
        deleteTree(stageDir)
        require(stageDir.mkdirs()) { "Could not create an uninstall staging directory" }

        val planned = JSONArray()
        try {
            for (i in 0 until records.length()) {
                val record = records.getJSONObject(i)
                val relative = record.getString("path")
                requireNoLaterPatchOwner(gameDir, stateDir, modId, relative)
                val target = safeChild(gameDir, relative)
                val installedHash = record.optString("installedSha256")
                require(target.isFile && sha256(target) == installedHash) {
                    "Installed file changed since this mod was enabled ($relative). No files were removed."
                }
                val hadOriginal = record.optBoolean("hadOriginal")
                val backup = safeChild(backupDir, relative)
                if (hadOriginal) requireOriginalBackup(record, backup, relative)
                val staged = safeChild(stageDir, relative)
                require(staged.parentFile?.exists() == true || staged.parentFile?.mkdirs() == true) {
                    "Could not stage installed file $relative"
                }
                target.copyTo(staged, overwrite = false)
                FileOutputStream(staged, true).use { it.fd.sync() }
                planned.put(JSONObject()
                    .put("path", relative)
                    .put("hadOriginal", hadOriginal)
                    .put("installedSha256", installedHash)
                    .put("backupSha256", if (hadOriginal) sha256(backup) else JSONObject.NULL))
            }

            writeAtomic(journal, JSONObject()
                .put("version", 2)
                .put("modId", modId)
                .put("files", planned)
                .put("pakInvalidations", encodePakInvalidations(pakInvalidations))
                .toString())

            restorePakInvalidations(gameDir, pakInvalidations)
            for (i in planned.length() - 1 downTo 0) {
                val record = planned.getJSONObject(i)
                val target = safeChild(gameDir, record.getString("path"))
                if (record.optBoolean("hadOriginal")) {
                    copyAtomic(safeChild(backupDir, record.getString("path")), target)
                } else {
                    require(target.delete()) { "Could not remove installed file ${record.getString("path")}" }
                }
            }
            require(manifest.delete()) {
                "Files were restored, but the installation record could not be removed. Recovery data was preserved."
            }
            deleteTree(stageDir)
            deleteTree(backupDir)
            require(journal.delete()) { "Could not finalize the completed uninstall transaction." }
        } catch (error: Exception) {
            if (!manifest.exists()) {
                runCatching { deleteTree(stageDir) }
                runCatching { deleteTree(backupDir) }
                runCatching { journal.delete() }
                return
            }
            if (journal.isFile) {
                try {
                    rollbackUninstall(gameDir, stageDir, journal)
                } catch (rollbackError: Exception) {
                    error.addSuppressed(rollbackError)
                }
            } else {
                runCatching { deleteTree(stageDir) }
            }
            throw error
        }
    }

    private fun recoverTransactions(gameDir: File, modId: String) {
        recoverUninstallTransaction(gameDir, modId)
        recoverInstallTransaction(gameDir, modId)
    }

    private fun recoverUninstallTransaction(gameDir: File, modId: String) {
        val stateDir = File(gameDir, STATE_DIRECTORY)
        val manifest = File(stateDir, "$modId.json")
        val backupDir = File(stateDir, "backups/$modId")
        val stageDir = File(stateDir, "uninstall-stage-$modId")
        val journal = File(stateDir, "$modId.uninstall-transaction.json")
        if (!journal.isFile) {
            deleteTree(stageDir)
            return
        }
        if (!manifest.isFile) {
            deleteTree(stageDir)
            deleteTree(backupDir)
            require(journal.delete()) { "Could not finalize the completed uninstall transaction." }
            return
        }
        rollbackUninstall(gameDir, stageDir, journal)
    }

    private fun rollbackUninstall(gameDir: File, stageDir: File, journal: File) {
        val root = JSONObject(journal.readText())
        val records = root.optJSONArray("files")
            ?: throw IllegalStateException("Uninstall recovery record is damaged; staged files were preserved.")
        applyPakInvalidations(gameDir, decodePakInvalidations(root))
        for (i in records.length() - 1 downTo 0) {
            val record = records.getJSONObject(i)
            val relative = record.getString("path")
            val target = safeChild(gameDir, relative)
            val staged = safeChild(stageDir, relative)
            require(staged.isFile) { "Cannot recover installed mod file; staged copy missing for $relative" }
            if (target.isFile) {
                val currentHash = sha256(target)
                val installedHash = record.getString("installedSha256")
                if (currentHash == installedHash) continue
                if (record.optBoolean("hadOriginal") && currentHash == record.optString("backupSha256")) {
                    copyAtomic(staged, target)
                } else {
                    throw IllegalStateException("File changed during interrupted uninstall ($relative); recovery stopped without overwriting it.")
                }
            } else {
                target.parentFile?.mkdirs()
                copyAtomic(staged, target)
            }
        }
        require(journal.delete()) { "Could not clear the recovered uninstall journal." }
        deleteTree(stageDir)
    }

    private fun recoverInstallTransaction(gameDir: File, modId: String) {
        val stateDir = File(gameDir, STATE_DIRECTORY)
        val manifest = File(stateDir, "$modId.json")
        val backupDir = File(stateDir, "backups/$modId")
        val stageDir = File(stateDir, "stage-$modId")
        val journal = File(stateDir, "$modId.install-transaction.json")
        if (!journal.isFile) {
            if (manifest.isFile) {
                deleteTree(stageDir)
                return
            }
            val stagingMarker = File(stageDir, ".install-staging")
            if (stagingMarker.isFile) {
                deleteTree(stageDir)
                deleteTree(backupDir)
                return
            }
            require(!stageDir.exists() && !backupDir.exists()) {
                "Unrecognized staging or backup data exists without a transaction record. It was preserved; inspect it before retrying."
            }
            return
        }
        if (manifest.isFile) {
            require(journal.delete()) { "Could not finalize the completed installation transaction." }
            deleteTree(stageDir)
            return
        }
        rollbackInstall(gameDir, backupDir, stageDir, journal)
    }

    private fun rollbackInstall(gameDir: File, backupDir: File, stageDir: File, journal: File) {
        val root = JSONObject(journal.readText())
        val records = root.optJSONArray("files")
            ?: throw IllegalStateException("Installation recovery record is damaged; backups were preserved.")
        restorePakInvalidations(gameDir, decodePakInvalidations(root))
        for (i in records.length() - 1 downTo 0) {
            val record = records.getJSONObject(i)
            val relative = record.getString("path")
            val target = safeChild(gameDir, relative)
            val expectedHash = record.getString("installedSha256")
            val backup = safeChild(backupDir, relative)
            if (record.optBoolean("hadOriginal")) requireOriginalBackup(record, backup, relative)
            if (target.isFile && sha256(target) == expectedHash) {
                if (record.optBoolean("hadOriginal")) {
                    require(backup.isFile) { "Cannot recover original file; backup missing for $relative" }
                    copyAtomic(backup, target)
                } else {
                    require(target.delete()) { "Could not roll back installed file $relative" }
                }
            } else if (record.optBoolean("hadOriginal")) {
                if (!target.exists()) {
                    require(backup.isFile) { "Cannot recover missing original file; backup missing for $relative" }
                    target.parentFile?.mkdirs()
                    backup.copyTo(target, overwrite = true)
                } else {
                    require(backup.isFile && sha256(target) == sha256(backup)) {
                        "File changed during interrupted installation ($relative); recovery stopped without overwriting it."
                    }
                }
            } else {
                require(!target.exists()) {
                    "File changed during interrupted installation ($relative); recovery stopped without overwriting it."
                }
            }
        }
        require(journal.delete()) { "Could not clear the recovered installation journal." }
        deleteTree(stageDir)
        deleteTree(backupDir)
    }

    private fun findOtherModOwner(stateDir: File, modId: String, relative: String): String? {
        val wanted = relative.lowercase()
        for (manifest in stateDir.listFiles().orEmpty().filter {
            it.isFile && it.extension.equals("json", true) &&
                !it.name.endsWith("transaction.json", true) &&
                it.nameWithoutExtension != modId
        }) {
            val root = try {
                JSONObject(manifest.readText())
            } catch (error: Exception) {
                throw IllegalStateException("An installed-mod record is damaged (${manifest.name}); no files were changed.", error)
            }
            val records = root.optJSONArray("files")
                ?: throw IllegalStateException("An installed-mod record is incomplete (${manifest.name}); no files were changed.")
            for (i in 0 until records.length()) {
                val record = records.optJSONObject(i)
                    ?: throw IllegalStateException("An installed-mod record is damaged (${manifest.name}); no files were changed.")
                val path = ReEngineModArchive.normalizeEntryPath(record.optString("path"))
                    ?: throw IllegalStateException("An installed-mod record contains an unsafe path (${manifest.name}).")
                if (path.lowercase() == wanted) return root.optString("title").takeIf { it.isNotBlank() && it != "null" }
                    ?: root.optString("modId", manifest.nameWithoutExtension)
            }
        }
        return null
    }

    private fun stageFiles(archive: File, gameDir: File, stageDir: File, paths: List<String>): List<Pair<String, String>> {
        val targets = ArrayList<Pair<String, String>>()
        ZipFile(archive).use { zip ->
            val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            val names = normalizeModRoot(entries.map { requireNotNull(ReEngineModArchive.normalizeEntryPath(it.name)) { "Unsafe ZIP entry path: ${it.name}" } })
            fun extract(index: Int, stagedPath: String): File {
                val staged = safeChild(stageDir, stagedPath)
                require(staged.parentFile?.exists() == true || staged.parentFile?.mkdirs() == true) { "Could not create staging folder for $stagedPath" }
                zip.getInputStream(entries[index]).use { input -> FileOutputStream(staged).use { output -> input.copyTo(output); output.fd.sync() } }
                return staged
            }
            val nativePaths = ArrayList<String>()
            val paks = ArrayList<Int>()
            paths.forEach { require(it in names) { "Archive entry missing: $it" } }
            for ((index, name) in names.withIndex()) when {
                name.startsWith("reframework/", true) || name.equals("dinput8.dll", true) -> { extract(index, name); targets += name to name }
                name.startsWith("natives/", true) -> { extract(index, name); targets += name to name; nativePaths += name }
                name.endsWith(".pak", true) -> paks += index
            }
            if (paks.isNotEmpty() || nativePaths.isNotEmpty()) {
                require(resolveExistingCase(gameDir, ReEngineModPak.BASE).isFile) { "${ReEngineModPak.BASE} was not found; this does not look like a supported RE Engine game." }
                val existingSlots = gameDir.listFiles().orEmpty().mapNotNull { ReEngineModPak.slotOf(it.name) }
                var slot = (existingSlots.maxOrNull() ?: 0) + 1
                require(paks.size <= ReEngineModPak.MAX_PATCH_SLOT - slot + 1) { "No free RE Engine patch slots remain." }
                fun nextSlot(): String = ReEngineModPak.patchName(slot++)
                for (index in paks.sortedBy { names[it].lowercase() }) {
                    val staged = "pak/$index.pak"
                    val stagedPak = extract(index, staged)
                    try {
                        require(ReEngineModPakInvalidator.inspect(stagedPak, emptyList()).entryCount > 0) { "Empty mod PAK archive" }
                    } catch (error: Exception) {
                        throw IllegalArgumentException(
                            "Mod PAK '${names[index]}' is not a supported KPKA v4 archive: ${error.message}",
                            error,
                        )
                    }
                    targets += staged to nextSlot()
                }
            }
        }
        return targets
    }

    private data class PakInvalidationRecord(
        val path: String,
        val entries: List<ReEngineModPakInvalidator.Entry>,
    )

    private data class PakInvalidationPlan(
        val records: List<PakInvalidationRecord>,
        val warnings: List<String>,
    )

    private fun planPakInvalidations(
        gameDir: File,
        nativePaths: List<String>,
    ): PakInvalidationPlan {
        if (nativePaths.isEmpty()) return PakInvalidationPlan(emptyList(), emptyList())
        // Only inspect the game's actual RE Engine archive names. Other .pak files
        // (for example unrelated caches or companion data) are not KPKA game archives.
        val archives = gameDir.listFiles().orEmpty().filter { file ->
            file.isFile && (
                file.name.equals(ReEngineModPak.BASE, true) ||
                    ReEngineModPak.slotOf(file.name) != null
                )
        }.sortedBy { it.name.lowercase() }
        val planned = ArrayList<PakInvalidationRecord>()
        val warnings = ArrayList<String>()
        for (archive in archives) {
            val size = archive.length()
            if (size == 0L) {
                warnings += "Skipped empty RE Engine archive '${archive.name}' (0 bytes); it contains no entries to invalidate."
                continue
            }
            require(size >= 16L) {
                "Cannot inspect RE Engine archive '${archive.name}': file is only $size bytes; the KPKA header requires at least 16 bytes. Verify the game files before retrying."
            }
            val matches = try {
                ReEngineModPakInvalidator.inspect(archive, nativePaths).entries
            } catch (error: Exception) {
                throw IllegalStateException(
                    "Cannot inspect RE Engine archive '${archive.name}' ($size bytes): ${error.message}",
                    error,
                )
            }
            if (matches.isEmpty()) continue
            require(archive.canWrite()) { "Game PAK is read-only and cannot be safely invalidated: ${archive.name}" }
            // The transaction/manifest stores the exact original hash pairs and table indices.
            // Only those eight-byte TOC fields are changed, avoiding huge duplicate copies of game PAKs.
            planned += PakInvalidationRecord(archive.name, matches)
        }
        return PakInvalidationPlan(planned, warnings)
    }

    private fun encodePakInvalidations(records: List<PakInvalidationRecord>): JSONArray =
        JSONArray().apply {
            records.forEach { record ->
                val entries = JSONArray().apply {
                    record.entries.forEach { entry ->
                        put(JSONObject()
                            .put("index", entry.index)
                            .put("lowerHash", entry.lowerHash)
                            .put("upperHash", entry.upperHash)
                            .put("dataOffset", entry.dataOffset)
                            .put("storedSize", entry.storedSize)
                            .put("unpackedSize", entry.unpackedSize)
                            .put("attributes", entry.attributes)
                            .put("checksum", entry.checksum))
                    }
                }
                put(JSONObject().put("path", record.path).put("entries", entries))
            }
        }

    private fun decodePakInvalidations(root: JSONObject): List<PakInvalidationRecord> {
        val array = root.optJSONArray("pakInvalidations") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i)
                    ?: throw IllegalStateException("PAK invalidation record is damaged; recovery data was preserved.")
                val path = ReEngineModArchive.normalizeEntryPath(item.optString("path"))
                    ?: throw IllegalStateException("PAK invalidation record contains an unsafe archive path.")
                val entriesArray = item.optJSONArray("entries")
                    ?: throw IllegalStateException("PAK invalidation entry list is missing.")
                val entries = buildList {
                    for (j in 0 until entriesArray.length()) {
                        val entry = entriesArray.optJSONObject(j)
                            ?: throw IllegalStateException("PAK invalidation entry is damaged.")
                        add(ReEngineModPakInvalidator.Entry(
                            entry.getInt("index"),
                            entry.getInt("lowerHash"),
                            entry.getInt("upperHash"),
                            entry.getLong("dataOffset"),
                            entry.getLong("storedSize"),
                            entry.getLong("unpackedSize"),
                            entry.getLong("attributes"),
                            entry.getLong("checksum"),
                        ))
                    }
                }
                require(entries.isNotEmpty()) { "PAK invalidation record contains no entries." }
                add(PakInvalidationRecord(path, entries))
            }
        }
    }

    private fun applyPakInvalidations(gameDir: File, records: List<PakInvalidationRecord>) {
        for (record in records) {
            val archive = safeChild(gameDir, record.path)
            require(archive.isFile) { "Game PAK is missing during invalidation recovery: ${record.path}" }
            ReEngineModPakInvalidator.invalidateEntries(archive, record.entries)
        }
    }

    private fun restorePakInvalidations(gameDir: File, records: List<PakInvalidationRecord>) {
        for (record in records.asReversed()) {
            val archive = safeChild(gameDir, record.path)
            require(archive.isFile) { "Game PAK is missing during invalidation restore: ${record.path}" }
            ReEngineModPakInvalidator.restore(archive, record.entries)
        }
    }

    private fun requireOriginalBackup(record: JSONObject, backup: File, relative: String) {
        require(backup.isFile) { "Original backup missing for $relative; refusing destructive operation." }
        if (!record.isNull("originalSha256")) {
            require(sha256(backup) == record.getString("originalSha256")) {
                "Original backup checksum mismatch for $relative; backup and game files preserved."
            }
        }
    }

    private fun requireNoLaterPatchOwner(gameDir: File, stateDir: File, modId: String, relative: String) {
        val slot = ReEngineModPak.slotOf(relative) ?: return
        for (next in gameDir.listFiles().orEmpty()) {
            val later = ReEngineModPak.slotOf(next.name) ?: continue
            if (later <= slot || !next.isFile) continue
            val owner = findOtherModOwner(stateDir, modId, next.name)
            require(owner == null) { "Disable $owner first: it was installed after this mod." }
        }
    }

    private fun resolveExistingCase(root: File, relative: String): File {
        var current = root
        for (segment in relative.split('/')) {
            if (current.exists()) {
                require(current.isDirectory) { "A parent path is not a directory for $relative" }
                val matches = current.listFiles().orEmpty().filter { it.name.equals(segment, true) }
                require(matches.size <= 1) { "Multiple case-insensitive matches exist for $relative; resolve the duplicate names before installing." }
                current = matches.singleOrNull() ?: File(current, segment)
            } else {
                current = File(current, segment)
            }
        }
        val canonicalRoot = root.canonicalFile
        require(current.canonicalFile.toPath().startsWith(canonicalRoot.toPath())) { "Mod path escapes the game folder" }
        return current
    }

    private fun normalizeModRoot(paths: List<String>): List<String> {
        fun hasKnownLayout(items: List<String>) = items.any {
            it.startsWith("natives/", true) || it.startsWith("reframework/", true) ||
                it.startsWith("firstnatives/", true) || it.startsWith("pak_mods/", true) || it.equals("dinput8.dll", true)
        }
        val repeatedNativeRoot = paths.map {
            if (it.startsWith("natives/natives/", true)) it.substringAfter("natives/", "") else it
        }
        if (repeatedNativeRoot != paths && hasKnownLayout(repeatedNativeRoot)) return repeatedNativeRoot
        if (hasKnownLayout(paths)) return paths
        val roots = paths.map { it.substringBefore('/') }.distinctBy { it.lowercase() }
        for (root in roots) {
            val prefix = root + "/"
            val stripped = paths.map { path ->
                if (path.startsWith(prefix, true)) path.substring(prefix.length) else path
            }
            if (hasKnownLayout(stripped)) return stripped
        }
        return paths
    }

    private fun safeChild(root: File, relative: String): File {
        val normalized = ReEngineModArchive.normalizeEntryPath(relative)
            ?: throw IllegalArgumentException("Unsafe mod path: $relative")
        val child = File(root, normalized)
        val rootPath = root.canonicalPath + File.separator
        require(child.canonicalPath.startsWith(rootPath)) { "Mod path escapes the selected folder" }
        return child
    }

    private fun copyAtomic(source: File, target: File) {
        val parent = target.parentFile
            ?: throw IllegalArgumentException("Target has no parent directory")
        require(parent.exists() || parent.mkdirs()) { "Could not create target folder" }
        val temporary = File.createTempFile(".${target.name}.", ".droiddeck-tmp", parent)
        try {
            source.inputStream().use { input ->
                FileOutputStream(temporary).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            Files.move(
                temporary.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
            )
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun writeAtomic(file: File, content: String) {
        file.parentFile?.let { require(it.exists() || it.mkdirs()) { "Could not create metadata directory" } }
        val partial = File(file.path + ".part")
        FileOutputStream(partial).use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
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

    private fun deleteTree(file: File) {
        if (!file.exists()) return
        file.walkBottomUp().forEach { require(!it.exists() || it.delete()) { "Could not remove temporary mod-manager data: $it" } }
    }

    private val VR_DLLS = setOf("openvr_api.dll", "openxr_loader.dll")
    private const val STATE_DIRECTORY = ".droiddeck-modmanager"
}
