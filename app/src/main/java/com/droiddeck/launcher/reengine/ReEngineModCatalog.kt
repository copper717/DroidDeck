package com.droiddeck.launcher.reengine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Metadata and per-game installation state for one imported mod archive. */
internal data class ReEngineModEntry(
    val id: String,
    val title: String,
    val archiveName: String,
    val thumbnailPath: String? = null,
    val sourceUrl: String? = null,
    val enabled: Boolean = true,
    val importedAt: Long = System.currentTimeMillis(),
    val fileCount: Int = 0,
    val compatibilityBlocked: Boolean = false,
    val compatibilityReason: String? = null,
    val compatibilityFiles: List<String> = emptyList(),
    val installationMethod: String = "UNKNOWN",
    val installationExplanation: String? = null,
    val installableNow: Boolean = false,
    val installedGameKey: String? = null,
    val installedGameName: String? = null,
    val installationVerified: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("archiveName", archiveName)
        .put("thumbnailPath", thumbnailPath ?: JSONObject.NULL)
        .put("sourceUrl", sourceUrl ?: JSONObject.NULL)
        .put("enabled", enabled)
        .put("importedAt", importedAt)
        .put("fileCount", fileCount)
        .put("compatibilityBlocked", compatibilityBlocked)
        .put("compatibilityReason", compatibilityReason ?: JSONObject.NULL)
        .put("compatibilityFiles", JSONArray(compatibilityFiles))
        .put("installationMethod", installationMethod)
        .put("installationExplanation", installationExplanation ?: JSONObject.NULL)
        .put("installableNow", installableNow)
        .put("installedGameKey", installedGameKey ?: JSONObject.NULL)
        .put("installedGameName", installedGameName ?: JSONObject.NULL)
        .put("installationVerified", installationVerified)

    companion object {
        fun fromJson(json: JSONObject): ReEngineModEntry = ReEngineModEntry(
            id = json.getString("id"),
            title = json.optString("title", json.getString("id")),
            archiveName = json.getString("archiveName"),
            thumbnailPath = json.optString("thumbnailPath").takeIf { it.isNotBlank() && it != "null" },
            sourceUrl = json.optString("sourceUrl").takeIf { it.isNotBlank() && it != "null" },
            enabled = json.optBoolean("enabled", true),
            importedAt = json.optLong("importedAt", 0L),
            fileCount = json.optInt("fileCount", 0).coerceAtLeast(0),
            compatibilityBlocked = json.optBoolean("compatibilityBlocked", false),
            compatibilityReason = json.optString("compatibilityReason").takeIf { it.isNotBlank() && it != "null" },
            compatibilityFiles = (json.optJSONArray("compatibilityFiles") ?: JSONArray()).let { array ->
                (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
            },
            installationMethod = json.optString("installationMethod", "UNKNOWN"),
            installationExplanation = json.optString("installationExplanation").takeIf { it.isNotBlank() && it != "null" },
            installableNow = json.optBoolean("installableNow", false),
            installedGameKey = json.optString("installedGameKey").takeIf { it.isNotBlank() && it != "null" },
            installedGameName = json.optString("installedGameName").takeIf { it.isNotBlank() && it != "null" },
            installationVerified = json.optBoolean("installationVerified", false),
        )
    }
}

/** Atomic JSON catalog stored in the app's private mod-data directory. */
internal class ReEngineModCatalog(private val file: File) {
    private val entries = LinkedHashMap<String, ReEngineModEntry>()

    fun all(): List<ReEngineModEntry> = entries.values.toList()

    fun get(id: String): ReEngineModEntry? = entries[id]

    fun put(entry: ReEngineModEntry) {
        require(entry.id.isNotBlank()) { "Mod ID must not be blank" }
        require(entry.archiveName.isNotBlank()) { "Archive name must not be blank" }
        entries[entry.id] = entry
    }

    fun setEnabled(id: String, enabled: Boolean): Boolean {
        val entry = entries[id] ?: return false
        entries[id] = entry.copy(enabled = enabled)
        return true
    }

    fun setInstalledGame(id: String, gameKey: String?, gameName: String?): Boolean {
        val entry = entries[id] ?: return false
        entries[id] = entry.copy(
            enabled = gameKey != null,
            installedGameKey = gameKey,
            installedGameName = gameName,
            installationVerified = false,
        )
        return true
    }

    fun remove(id: String): ReEngineModEntry? = entries.remove(id)

    fun load() {
        entries.clear()
        if (!file.isFile) return
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        val mods = root.optJSONArray("mods") ?: JSONArray()
        for (index in 0 until mods.length()) {
            val entry = runCatching { ReEngineModEntry.fromJson(mods.getJSONObject(index)) }.getOrNull()
                ?: continue
            if (entry.id.isNotBlank()) entries[entry.id] = entry
        }
    }

    fun save() {
        file.parentFile?.mkdirs()
        val json = JSONObject().put("version", 2).put("mods", JSONArray(entries.values.map { it.toJson() }))
        val partial = File(file.path + ".part")
        FileOutputStream(partial).use { stream ->
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}


/** Single source of truth for imported archive locations. */
internal object ReEngineModStorage {
    /** A stable, filesystem-safe namespace for each installed game. */
    private fun gameFolderName(gameKey: String): String {
        require(gameKey.isNotBlank()) { "Select a game before opening its mod library" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(gameKey.toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    fun gameLibraryDir(context: android.content.Context, gameKey: String): File =
        File(context.filesDir, "re-engine-mods/games/${gameFolderName(gameKey)}")

    fun catalogFile(context: android.content.Context, gameKey: String): File =
        File(gameLibraryDir(context, gameKey), "catalog.json")

    fun archiveFile(context: android.content.Context, gameKey: String, modId: String): File =
        File(gameLibraryDir(context, gameKey), "archives/$modId.zip")

    fun thumbnailFile(context: android.content.Context, gameKey: String, modId: String): File =
        File(gameLibraryDir(context, gameKey), "thumbnails/$modId")

    /** Kept only for compatibility with legacy catalog/archive data. */
    fun legacyArchiveFile(context: android.content.Context, modId: String): File =
        File(context.filesDir, "re-engine-mods/$modId.zip")
}
