package com.droiddeck.launcher.reengine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Metadata for one imported mod archive. The archive is stored separately from
 * the game directory; enabling a mod only changes catalog state, not game files.
 */
internal data class ReEngineModEntry(
    val id: String,
    val title: String,
    val archiveName: String,
    val sourceUrl: String? = null,
    val enabled: Boolean = true,
    val importedAt: Long = System.currentTimeMillis(),
    val fileCount: Int = 0,
    val compatibilityBlocked: Boolean = false,
    val compatibilityReason: String? = null,
    val compatibilityFiles: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("archiveName", archiveName)
        .put("sourceUrl", sourceUrl ?: JSONObject.NULL)
        .put("enabled", enabled)
        .put("importedAt", importedAt)
        .put("fileCount", fileCount)
        .put("compatibilityBlocked", compatibilityBlocked)
        .put("compatibilityReason", compatibilityReason ?: JSONObject.NULL)
        .put("compatibilityFiles", JSONArray(compatibilityFiles))

    companion object {
        fun fromJson(json: JSONObject): ReEngineModEntry = ReEngineModEntry(
            id = json.getString("id"),
            title = json.optString("title", json.getString("id")),
            archiveName = json.getString("archiveName"),
            sourceUrl = json.optString("sourceUrl").takeIf { it.isNotBlank() && it != "null" },
            enabled = json.optBoolean("enabled", true),
            importedAt = json.optLong("importedAt", 0L),
            fileCount = json.optInt("fileCount", 0).coerceAtLeast(0),
            compatibilityBlocked = json.optBoolean("compatibilityBlocked", false),
            compatibilityReason = json.optString("compatibilityReason").takeIf { it.isNotBlank() && it != "null" },
            compatibilityFiles = (json.optJSONArray("compatibilityFiles") ?: JSONArray()).let { array ->
                (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
            },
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
        val json = JSONObject().put("version", 1).put("mods", JSONArray(entries.values.map { it.toJson() }))
        val partial = File(file.path + ".part")
        FileOutputStream(partial).use { stream ->
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
