package com.droiddeck.launcher.reengine

import android.content.Context
import com.droiddeck.launcher.frontend.Library
import java.io.File
import java.util.Locale

/**
 * Installed game folders as DroidDeck already knows them. This deliberately reads
 * the launcher's library records instead of asking the user to browse Android storage.
 */
internal data class ReEngineInstalledGame(
    val key: String,
    val name: String,
    val folder: File,
    val source: String,
    val profileKey: String,
    val artwork: File? = null,
)

internal object ReEngineInstalledGames {
    /** Call from a worker thread: Library.launchableGames scans Steam manifests and game records. */
    fun scan(context: Context): List<ReEngineInstalledGame> =
        Library.launchableGames(context)
            .asSequence()
            .filterNot { it.soundtrack || it.library == Library.STEAM_SHORTCUT }
            .mapNotNull { game ->
                val folder = game.gameFiles?.takeIf { it.isDirectory && it.canRead() }
                    ?: return@mapNotNull null
                val canonical = runCatching { folder.canonicalPath }.getOrDefault(folder.absolutePath)
                ReEngineInstalledGame(
                    key = "${game.launchKey}|$canonical",
                    name = game.name,
                    folder = folder,
                    source = game.source,
                    profileKey = game.profileKey,
                    artwork = game.art ?: game.icon ?: game.hero,
                )
            }
            .distinctBy { it.folder.absolutePath }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .toList()
}
