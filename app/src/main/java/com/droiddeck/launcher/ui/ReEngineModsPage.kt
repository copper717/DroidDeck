package com.droiddeck.launcher.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.droiddeck.launcher.reengine.ReEngineInstalledGame
import com.droiddeck.launcher.reengine.ReEngineInstalledGames
import com.droiddeck.launcher.reengine.ReEngineModCatalog
import com.droiddeck.launcher.reengine.ReEngineModEntry
import com.droiddeck.launcher.reengine.ReEngineModImporter
import com.droiddeck.launcher.reengine.ReEngineModInstallEngine
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.reengine.ReEngineModStorage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Compact, consistently sized mod artwork, matching the visual rhythm of Nexus mod tiles. */
@Composable
private fun ReEngineModArtwork(installationMethod: String, thumbnailPath: String?) {
    val method = installationMethod.uppercase()
    val icon: ImageVector = when {
        "PAK" in method || "ARCHIVE" in method -> Icons.Outlined.Layers
        "FRAMEWORK" in method || "SCRIPT" in method -> Icons.Outlined.Code
        "NATIVE" in method || "LOOSE" in method -> Icons.Outlined.Folder
        else -> Icons.Outlined.Extension
    }
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .size(width = 44.dp, height = 54.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (!thumbnailPath.isNullOrBlank() && File(thumbnailPath).isFile) {
            AsyncImage(model = File(thumbnailPath), contentDescription = "Mod preview", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(23.dp),
        )
    }
}

/**
 * Imports ZIP archives into a private library and stores a user-granted game
 * folder URI. The selected game folder is not modified in this stage.
 */
@Composable
internal fun ReEngineModsHostPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mods by remember { mutableStateOf(emptyList<ReEngineModEntry>()) }
    var installedGames by remember { mutableStateOf(emptyList<ReEngineInstalledGame>()) }
    var selectedGameKey by remember { mutableStateOf("") }
    var scanningGames by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        scanningGames = true
        val result = withContext(Dispatchers.IO) {
            runCatching { ReEngineInstalledGames.scan(context) }
        }
        result.onSuccess { games ->
            installedGames = games
            if (games.none { it.key == selectedGameKey }) selectedGameKey = games.firstOrNull()?.key.orEmpty()
        }.onFailure { errorMessage = it.message ?: "Could not read DroidDeck's installed game list." }
        scanningGames = false
    }

    val activeGame = installedGames.firstOrNull { it.key == selectedGameKey }
    val catalog = remember(context, activeGame?.key) {
        activeGame?.let { game ->
            ReEngineModCatalog(ReEngineModStorage.catalogFile(context, game.key)).apply { load() }
        }
    }
    val importer = remember(context, activeGame?.key) {
        activeGame?.let { ReEngineModImporter(context, it.key, it.name) }
    }
    LaunchedEffect(catalog) { mods = catalog?.all().orEmpty() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            busy = true
            errorMessage = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val gameImporter = importer ?: error("Select an installed game before importing a mod.")
                        val gameCatalog = catalog ?: error("The selected game's mod library is unavailable.")
                        gameImporter.import(uri, gameCatalog)
                    }
                }
                result.onSuccess { mods = catalog?.all().orEmpty() }
                    .onFailure { errorMessage = it.message ?: "Could not import this archive." }
                busy = false
            }
        }
    }
    ReEngineModsPage(
        installedGames = installedGames,
        selectedGame = activeGame,
        scanningGames = scanningGames,
        mods = mods,
        busy = busy,
        errorMessage = errorMessage,
        onSelectGame = { selectedGameKey = it.key },
        onRefreshGames = {
            if (!scanningGames) {
                scanningGames = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { ReEngineInstalledGames.scan(context) } }
                    result.onSuccess { games ->
                        installedGames = games
                        if (games.none { it.key == selectedGameKey }) selectedGameKey = games.firstOrNull()?.key.orEmpty()
                    }.onFailure { errorMessage = it.message ?: "Could not refresh installed games." }
                    scanningGames = false
                }
            }
        },
        onImportZip = {
            if (activeGame != null && !busy) picker.launch(arrayOf("application/zip", "application/x-rar-compressed", "application/vnd.rar", "application/x-7z-compressed", "application/octet-stream", "*/*"))
        },
        onToggle = { mod, enabled ->
            busy = true
            errorMessage = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val game = activeGame ?: error("Select an installed game first.")
                        val gameCatalog = catalog ?: error("Select an installed game first.")
                        check(!SessionState.running) { "Close the running game first." }
                        val archive = ReEngineModStorage.archiveFile(context, game.key, mod.id)
                        if (enabled) {
                            require(archive.isFile) { "Mod archive is missing from DroidDeck storage. Re-import this ZIP to repair it." }
                            val analysis = ReEngineModInstallEngine.install(
                                archive, game.folder, mod.id, mod.title, game.name,
                            )
                            if (analysis.files.any { it.equals("dinput8.dll", true) }) GameEnvironmentStore.setDefault(context, game.profileKey, "WINEDLLOVERRIDES", "dinput8=n,b")
                            gameCatalog.put(mod.copy(
                                installationMethod = analysis.method.name,
                                installationExplanation = "${analysis.gameProfile}: ${analysis.explanation}",
                                installableNow = analysis.installableNow,
                            ))
                        } else {
                            ReEngineModInstallEngine.uninstall(game.folder, mod.id)
                        }
                        gameCatalog.setInstalledGame(
                            mod.id,
                            if (enabled) game.key else null,
                            if (enabled) game.name else null,
                        )
                        gameCatalog.save()
                    }
                }
                result.onSuccess { mods = catalog?.all().orEmpty() }
                    .onFailure {
                        mods = catalog?.all().orEmpty()
                        errorMessage = it.message ?: "Mod installation or restore failed."
                    }
                busy = false
            }
        },
        onRemove = { mod ->
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val gameCatalog = catalog ?: error("Select an installed game first.")
                        val game = activeGame ?: error("Select an installed game first.")
                        val removed = gameCatalog.remove(mod.id)
                        try {
                            gameCatalog.save()
                            ReEngineModStorage.archiveFile(context, game.key, mod.id).delete()
                        ReEngineModStorage.thumbnailFile(context, game.key, mod.id).delete()
                        } catch (error: Exception) {
                            removed?.let(gameCatalog::put)
                            throw error
                        }
                    }
                }
                result.onSuccess { mods = catalog?.all().orEmpty() }
                    .onFailure { errorMessage = it.message ?: "Could not remove this mod." }
                busy = false
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun ReEngineModsPage(
    installedGames: List<ReEngineInstalledGame>,
    selectedGame: ReEngineInstalledGame?,
    scanningGames: Boolean,
    mods: List<ReEngineModEntry>,
    busy: Boolean,
    errorMessage: String?,
    onSelectGame: (ReEngineInstalledGame) -> Unit,
    onRefreshGames: () -> Unit,
    onImportZip: () -> Unit,
    onToggle: (ReEngineModEntry, Boolean) -> Unit,
    onRemove: (ReEngineModEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    var gameMenuExpanded by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Mod Manager",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = selectedGame?.name ?: if (scanningGames) "Finding installed games…" else "No installed game folder found",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Installed games", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "Games are discovered from DroidDeck's own library records. No manual Android folder browsing is needed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.foundation.layout.Box {
                    Button(
                        onClick = { gameMenuExpanded = true },
                        enabled = installedGames.isNotEmpty() && !scanningGames,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(selectedGame?.name ?: if (scanningGames) "Scanning…" else "No installed games detected")
                    }
                    DropdownMenu(expanded = gameMenuExpanded, onDismissRequest = { gameMenuExpanded = false }) {
                        installedGames.forEach { game ->
                            DropdownMenuItem(
                                text = { Text(game.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                onClick = {
                                    onSelectGame(game)
                                    gameMenuExpanded = false
                                },
                            )
                        }
                    }
                }
                selectedGame?.let { game ->
                    Text(
                        game.folder.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(onClick = onRefreshGames, enabled = !scanningGames, modifier = Modifier.fillMaxWidth()) {
                    Text(if (scanningGames) "Refreshing game list…" else "Refresh installed games")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onImportZip, enabled = !busy && selectedGame != null, modifier = Modifier.weight(1f)) {
                Text(if (busy) "Importing…" else "Import ZIP, RAR or 7z")
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Text(
                "Native mods use reversible entry invalidation in original KPKA v4 archives. Supplied PAKs are added after the highest existing patch slot. Unsupported archive formats are rejected. A successful install confirms file operations only; in-game loading still needs testing.",
                modifier = Modifier.padding(14.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        errorMessage?.let { message ->
            Text(
                message,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (mods.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("No mods imported", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Import a ZIP, RAR or 7z mod archive to inspect its file list and compatibility hints.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f, fill = true),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(mods, key = { it.id }) { mod ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ReEngineModArtwork(mod.installationMethod, mod.thumbnailPath)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    mod.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${mod.fileCount} files • ${mod.archiveName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Install method: ${mod.installationMethod.replace('_', ' ')}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = mod.installationExplanation ?: "The archive has not been analyzed yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = (if (mod.compatibilityBlocked) "✕ Windows-only / blocked: " else "⚠ Compatibility unverified: ") +
                                        (mod.compatibilityReason ?: "Review mod requirements before use."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (mod.compatibilityBlocked) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.tertiary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    when {
                                        mod.installedGameKey == selectedGame?.key -> "Files copied to this game • loading not verified"
                                        mod.installedGameKey != null -> "Installed in ${mod.installedGameName ?: "another game"} • loading not verified"
                                        else -> "Not installed"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = mod.installedGameKey != null && mod.installedGameKey == selectedGame?.key,
                                enabled = !busy && selectedGame != null && mod.installableNow && !mod.compatibilityBlocked &&
                                    (mod.installedGameKey == null || mod.installedGameKey == selectedGame.key),
                                onCheckedChange = { onToggle(mod, it) },
                            )
                            OutlinedButton(onClick = { onRemove(mod) }, enabled = !busy && mod.installedGameKey == null) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}
