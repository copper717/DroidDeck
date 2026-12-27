package com.droiddeck.launcher.reengine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns

/**
 * A user-granted Storage Access Framework tree for one game installation.
 * The URI is only a saved location; this class never writes game files.
 */
internal data class ReEngineGameFolder(
    val uri: Uri,
    val displayName: String,
    val canRead: Boolean,
    val canWrite: Boolean,
) {
    val isWritable: Boolean get() = canRead && canWrite
}

internal class ReEngineGameFolderStore(context: Context) {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun load(): ReEngineGameFolder? {
        val rawUri = preferences.getString(KEY_TREE_URI, null) ?: return null
        val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return null
        if (!DocumentsContract.isTreeUri(uri)) return null

        val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
        return ReEngineGameFolder(
            uri = uri,
            displayName = preferences.getString(KEY_DISPLAY_NAME, null)?.takeIf(String::isNotBlank)
                ?: "Selected game folder",
            canRead = permission?.isReadPermission == true,
            canWrite = permission?.isWritePermission == true,
        )
    }

    fun save(uri: Uri, displayName: String): ReEngineGameFolder {
        require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) {
            "Android did not return a valid folder access URI."
        }
        val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
        require(permission?.let { it.isReadPermission && it.isWritePermission } == true) {
            "Android did not grant persistent read and write access to this folder. Choose a folder again and allow access."
        }
        val safeName = displayName.trim().ifBlank { "Selected game folder" }
        check(preferences.edit()
            .putString(KEY_TREE_URI, uri.toString())
            .putString(KEY_DISPLAY_NAME, safeName)
            .commit()) { "Could not save the selected game folder." }

        return ReEngineGameFolder(uri, safeName, canRead = true, canWrite = true)
    }

    fun clear() {
        preferences.edit().remove(KEY_TREE_URI).remove(KEY_DISPLAY_NAME).apply()
    }

    companion object {
        private const val PREFERENCES = "re_engine_game_folder"
        private const val KEY_TREE_URI = "tree_uri"
        private const val KEY_DISPLAY_NAME = "display_name"

        fun queryDisplayName(context: Context, treeUri: Uri): String {
            val documentId = DocumentsContract.getTreeDocumentId(treeUri)
            val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
            context.contentResolver.query(
                documentUri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) {
                        cursor.getString(index)?.takeIf(String::isNotBlank)?.let { return it }
                    }
                }
            }
            return "Selected game folder"
        }
    }
}
