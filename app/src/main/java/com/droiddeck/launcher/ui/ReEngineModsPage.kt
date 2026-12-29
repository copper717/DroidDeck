package com.droiddeck.launcher.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Divider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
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
import androidx.compose.material3.IconButton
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
            .size(width = 42.dp, height = 48.dp)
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
                            if (analysis.files.any { it.equals("dinput8.dll", true) }) GameEnvironmentStore.addDllOverride(context, game.profileKey, "dinput8", "n,b")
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

private data class ModItem(
    val id: String,
    val name: String,
    val fileCount: Int,
    val type: String,
    val enabled: Boolean,
    val toggleAllowed: Boolean,
    val thumbnailPath: String?,
    val source: ReEngineModEntry,
)

@Composable
private fun ReEngineModRow(
    mod: ModItem,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
            .heightIn(min = 62.dp)
            .padding(start = 8.dp, top = 5.dp, bottom = 5.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReEngineModArtwork(mod.type, mod.thumbnailPath)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(mod.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (mod.enabled) "● Installed • unverified" else "○ Not installed") +
                    " · " + mod.fileCount + " files · " + mod.type.replace('_', ' '),
                style = MaterialTheme.typography.labelSmall,
                color = if (mod.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(
            checked = mod.enabled,
            enabled = !busy && mod.toggleAllowed && (mod.enabled || (mod.source.installableNow && !mod.source.compatibilityBlocked)),
            onCheckedChange = onToggle,
        )
        IconButton(onClick = onDelete, enabled = !busy && mod.source.installedGameKey == null) {
            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete " + mod.name,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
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
    var tab by remember { mutableStateOf(0) }
    var onlyEnabled by remember(selectedGame?.key) { mutableStateOf(false) }
    var browseFolder by remember(selectedGame?.key) { mutableStateOf(selectedGame?.folder) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var logs by remember { mutableStateOf<List<File>>(emptyList()) }
    var openedLog by remember { mutableStateOf<File?>(null) }
    var logText by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedGame?.key, browseFolder, tab) {
        val game = selectedGame ?: return@LaunchedEffect
        if (tab == 1) {
            loading = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val root = game.folder.canonicalFile
                    val current = (browseFolder ?: root).canonicalFile
                    require(current == root || current.toPath().startsWith(root.toPath())) { "Folder is outside the game directory." }
                    current.listFiles()?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).orEmpty()
                }
            }
            result.onSuccess { entries = it }.onFailure { localError = it.message }
            loading = false
        }
    }

    LaunchedEffect(selectedGame?.key, tab) {
        val game = selectedGame ?: return@LaunchedEffect
        if (tab == 2) {
            loading = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val folder = File(game.folder, "reframework")
                    val found = linkedSetOf<File>()
                    val logsDir = File(folder, "logs")
                    if (logsDir.isDirectory) logsDir.listFiles()?.filter { it.isFile && it.extension.lowercase() in setOf("log", "txt") }?.let(found::addAll)
                    if (folder.isDirectory) folder.listFiles()?.filter { it.isFile && (it.name.contains("log", true) || it.extension.equals("log", true)) }?.let(found::addAll)
                    found.sortedByDescending { it.lastModified() }
                }
            }
            result.onSuccess { logs = it }.onFailure { localError = it.message }
            loading = false
        }
    }

    LaunchedEffect(openedLog) {
        val file = openedLog
        if (file == null) {
            logText = null
        } else {
            loading = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    require(file.isFile) { "Log file no longer exists." }
                    require(file.length() <= 2L * 1024L * 1024L) { "Log exceeds the 2 MB viewer limit." }
                    file.bufferedReader().use { it.readLines().takeLast(500).joinToString("\n") }
                }
            }
            result.onSuccess { logText = it }.onFailure { logText = it.message ?: "Could not read log." }
            loading = false
        }
    }

    val frameworkDir = selectedGame?.let { File(it.folder, "reframework") }
    val proxyDll = selectedGame?.let { File(it.folder, "dinput8.dll") }
    val uiMods = remember(mods, selectedGame?.key) {
        mods.map { entry ->
            ModItem(
                id = entry.id,
                name = entry.title,
                fileCount = entry.fileCount,
                type = entry.installationMethod,
                enabled = selectedGame != null && entry.installedGameKey == selectedGame.key,
                toggleAllowed = entry.installedGameKey == null || entry.installedGameKey == selectedGame?.key,
                thumbnailPath = entry.thumbnailPath,
                source = entry,
            )
        }
    }
    val enabledCount = uiMods.count { it.enabled }
    val shownMods = if (onlyEnabled) uiMods.filter { it.enabled } else uiMods

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("RE Engine Mod Manager", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    selectedGame?.name ?: if (scanningGames) "Finding installed games…" else "No installed game folder found",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            androidx.compose.foundation.layout.Box {
                TextButton(onClick = { gameMenuExpanded = true }, enabled = installedGames.isNotEmpty() && !scanningGames) { Text("Change game") }
                DropdownMenu(expanded = gameMenuExpanded, onDismissRequest = { gameMenuExpanded = false }) {
                    installedGames.forEach { game ->
                        DropdownMenuItem(
                            text = { Text(game.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = { onSelectGame(game); browseFolder = game.folder; openedLog = null; gameMenuExpanded = false },
                        )
                    }
                }
            }
            IconButton(onClick = onRefreshGames, enabled = !scanningGames) {
                Icon(Icons.Outlined.Folder, contentDescription = "Refresh games")
            }
        }
        selectedGame?.let {
            Text(it.folder.absolutePath, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TabRow(selectedTabIndex = tab) {
            listOf("Mods", "Game files", "REFramework").forEachIndexed { index, name ->
                Tab(selected = tab == index, onClick = { tab = index; openedLog = null; localError = null },
                    text = { Text(name, maxLines = 1, style = MaterialTheme.typography.labelLarge) })
            }
        }
        (errorMessage ?: localError)?.let {
            Text(it, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        when (tab) {
            0 -> {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = !onlyEnabled,
                        onClick = { onlyEnabled = false },
                        label = { Text("All " + uiMods.size) },
                    )
                    FilterChip(
                        selected = onlyEnabled,
                        onClick = { onlyEnabled = true },
                        label = { Text("Installed " + enabledCount) },
                    )
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = onImportZip,
                        enabled = !busy && selectedGame != null,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 11.dp, vertical = 5.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (busy) "Working…" else "Import")
                    }
                }
                if (shownMods.isEmpty()) {
                    Text(
                        if (onlyEnabled) "No installed mods for this game."
                        else "No mods imported. Import a ZIP, RAR or 7z archive to inspect compatibility.",
                        Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    androidx.compose.foundation.lazy.LazyColumn(
                        Modifier.fillMaxSize().padding(horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        items(shownMods, key = { it.id }) { mod ->
                            ReEngineModRow(
                                mod = mod,
                                busy = busy,
                                onToggle = { enabled -> onToggle(mod.source, enabled) },
                                onDelete = { onRemove(mod.source) },
                            )
                        }
                        item {
                            Text(
                                "File installation does not confirm in-game loading.",
                                Modifier.padding(horizontal = 5.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            1 -> {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            val parent = browseFolder?.parentFile
                            val root = selectedGame?.folder
                            if (parent != null && root != null && (parent.canonicalFile == root.canonicalFile ||
                                    parent.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))) browseFolder = parent
                        }, enabled = selectedGame != null && browseFolder != selectedGame.folder) { Text("Up") }
                        Text(browseFolder?.let { runCatching { it.relativeTo(selectedGame!!.folder).path.ifBlank { "/" } }.getOrNull() } ?: "/",
                            Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    when {
                        selectedGame == null -> Text("Select an installed game.", Modifier.padding(16.dp))
                        loading -> Text("Reading game folder…", Modifier.padding(16.dp))
                        entries.isEmpty() -> Text("This folder is empty or cannot be listed.", Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            entries.forEach { entry ->
                                Row(Modifier.fillMaxWidth().then(if (entry.isDirectory) Modifier.clickable { browseFolder = entry } else Modifier)
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.Code,
                                        contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Column(Modifier.weight(1f)) {
                                        Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(if (entry.isDirectory) "Folder" else "${entry.length()} bytes",
                                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
            else -> {
                if (selectedGame == null) {
                    Text("Select an installed game to inspect REFramework.", Modifier.padding(16.dp))
                } else if (openedLog != null) {
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { openedLog = null }) { Text("Back to logs") }
                            Text(openedLog?.name.orEmpty(), Modifier.weight(1f), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(logText ?: if (loading) "Reading log…" else "No log content.",
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    }
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text("REFramework status", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(when {
                                proxyDll?.isFile == true && frameworkDir?.isDirectory == true -> "Files detected • runtime loading is not confirmed"
                                proxyDll?.isFile == true -> "dinput8.dll detected • reframework folder not found"
                                frameworkDir?.isDirectory == true -> "reframework folder detected • dinput8.dll not found"
                                else -> "REFramework files not detected in this game folder"
                            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Game root: ${selectedGame.folder.absolutePath}", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Divider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("Log files", Modifier.padding(start = 14.dp, top = 12.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        when {
                            loading -> Text("Searching REFramework logs…", Modifier.padding(14.dp))
                            frameworkDir?.isDirectory != true -> Text("The reframework folder does not exist yet.", Modifier.padding(14.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            logs.isEmpty() -> Text("No .log or .txt files found in reframework or reframework/logs.",
                                Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> logs.forEach { file ->
                                Row(Modifier.fillMaxWidth().clickable { openedLog = file }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Outlined.Code, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Column(Modifier.weight(1f)) {
                                        Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${file.length()} bytes • ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(file.lastModified()))}",
                                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("Read", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                }
                                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                        Text("Logs open read-only. The viewer shows the latest 500 lines and limits files to 2 MB.",
                            Modifier.padding(14.dp), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
