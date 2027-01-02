package com.droiddeck.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import com.droiddeck.launcher.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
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
import com.droiddeck.launcher.reengine.ReEngineFrameworkSupport
import com.droiddeck.launcher.reengine.ReEngineGameFiles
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
            .size(44.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(23.dp))
        if (!thumbnailPath.isNullOrBlank()) {
            AsyncImage(model = File(thumbnailPath), contentDescription = "Mod preview", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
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
    var selectedGameKey by rememberSaveable { mutableStateOf("") }
    var scanningGames by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var frameworkPicker by rememberSaveable { mutableStateOf(false) }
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
    var reloadCatalog by remember(context) { mutableStateOf(0) }
    var attemptedCatalogKey by remember(context) { mutableStateOf<String?>(null) }
    var loadedCatalog by remember(context) { mutableStateOf<Pair<String, ReEngineModCatalog>?>(null) }
    val catalog = loadedCatalog?.takeIf { it.first == activeGame?.key }?.second
    val importer = remember(context, activeGame?.key) {
        activeGame?.let { ReEngineModImporter(context, it.key, it.name) }
    }
    LaunchedEffect(context, activeGame?.key, reloadCatalog) {
        val game = activeGame
        attemptedCatalogKey = null
        loadedCatalog = null
        mods = emptyList()
        if (game != null) {
            val result = withContext(Dispatchers.IO) {
                runCatching { ReEngineModCatalog(ReEngineModStorage.catalogFile(context, game.key)).apply { load() } }
            }
            result.onSuccess {
                mods = it.all()
                loadedCatalog = game.key to it
            }.onFailure { errorMessage = it.message ?: "Could not load the mod library." }
            attemptedCatalogKey = game.key
        }
    }
    val catalogLoading = activeGame != null && catalog == null && attemptedCatalogKey != activeGame.key
    val locked = busy || picking || scanningGames || catalogLoading
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        picking = false
        val frameworkOnly = frameworkPicker
        frameworkPicker = false
        if (uri != null && !busy && catalog != null) {
            busy = true
            errorMessage = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val gameImporter = importer ?: error("Select an installed game before importing a mod.")
                        val gameCatalog = catalog ?: error("The selected game's mod library is unavailable.")
                        gameImporter.import(uri, gameCatalog, frameworkOnly)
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
        mods = if (catalog != null) mods else emptyList(),
        busy = locked,
        catalogReady = catalog != null,
        errorMessage = errorMessage,
        onSelectGame = { if (!locked) {
            if (selectedGameKey == it.key && catalog == null) reloadCatalog++
            selectedGameKey = it.key
            errorMessage = null
        } },
        onRefreshGames = {
            if (!locked) {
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
            if (activeGame != null && catalog != null && !locked) {
                frameworkPicker = false
                picking = true
                try {
                    picker.launch(arrayOf("application/zip", "application/x-rar-compressed", "application/vnd.rar", "application/x-7z-compressed", "application/octet-stream", "*/*"))
                } catch (error: Exception) {
                    picking = false
                    errorMessage = error.message ?: "Could not open the archive picker."
                }
            }
        },
        onDownloadFramework = {
            if (activeGame != null && catalog != null && importer != null && !locked) {
                busy = true
                errorMessage = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { importer.downloadOfficialFramework(catalog) }
                    }
                    result.onSuccess { mods = catalog.all() }
                        .onFailure { errorMessage = it.message ?: "Could not download verified REFramework." }
                    busy = false
                }
            }
        },
        onImportFramework = {
            if (activeGame != null && catalog != null && !locked) {
                frameworkPicker = true
                picking = true
                try {
                    picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                } catch (error: Exception) {
                    frameworkPicker = false
                    picking = false
                    errorMessage = error.message ?: "Could not open the archive picker."
                }
            }
        },
        onToggle = toggle@{ mod, enabled ->
            if (locked || catalog == null) return@toggle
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
        onRemove = remove@{ mod ->
            if (locked || catalog == null) return@remove
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val gameCatalog = catalog ?: error("Select an installed game first.")
                        val game = activeGame ?: error("Select an installed game first.")
                        check(gameCatalog.get(mod.id)?.installedGameKey == null) { "Disable the mod before removing it." }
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

internal fun reEngineModMatches(entry: ReEngineModEntry, gameKey: String?, filter: Int, query: String): Boolean {
    val installed = gameKey != null && entry.installedGameKey == gameKey
    val term = query.trim()
    return (filter == 0 || (filter == 1 && installed) || (filter == 2 && !installed)) &&
        (term.isEmpty() || entry.title.contains(term, ignoreCase = true) || entry.archiveName.contains(term, ignoreCase = true))
}

@Composable
private fun ReEngineGameArtwork(game: ReEngineInstalledGame?, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        game?.artwork?.let {
            AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun ReEngineCountTile(label: String, count: Int, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(colors.surface).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
        Text(count.toString(), style = MaterialTheme.typography.titleLarge, color = colors.onSurface, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ReEngineModRow(
    mod: ModItem,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val status = when {
        mod.enabled && mod.source.installationVerified -> stringResource(R.string.remod_verified)
        mod.enabled -> stringResource(R.string.remod_unverified)
        mod.source.compatibilityBlocked || !mod.source.installableNow -> stringResource(R.string.remod_review)
        else -> stringResource(R.string.remod_disabled)
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(colors.surface).heightIn(min = 62.dp).padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReEngineModArtwork(mod.type, mod.thumbnailPath)
        Column(Modifier.weight(1f).clickable { details = true }, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(mod.name, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.labelSmall,
                color = if (mod.enabled) colors.primary else colors.onSurfaceVariant, maxLines = 1)
            Text(stringResource(R.string.remod_file_count, mod.fileCount) + " · " + mod.type.replace('_', ' '),
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Switch(
            checked = mod.enabled,
            enabled = !busy && mod.toggleAllowed && (mod.enabled || (mod.source.installableNow && !mod.source.compatibilityBlocked)),
            onCheckedChange = onToggle,
        )
        Box {
            IconButton(onClick = { menu = true }, enabled = !busy) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.remod_options), tint = colors.onSurfaceVariant)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.remod_details)) }, onClick = { menu = false; details = true })
                DropdownMenuItem(text = { Text(stringResource(R.string.common_delete)) },
                    enabled = mod.source.installedGameKey == null,
                    onClick = { menu = false; confirmDelete = true })
            }
        }
    }
    if (details) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text(mod.name, color = colors.onSurface) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(status, color = colors.primary)
                Text(mod.source.archiveName, color = colors.onSurface)
                Text(stringResource(R.string.remod_file_count, mod.fileCount) + " · " + mod.type.replace('_', ' '))
                mod.source.sourceUrl?.let { Text(it) }
                mod.source.compatibilityReason?.let { Text(it, color = colors.error) }
                mod.source.installationExplanation?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text(stringResource(R.string.remod_close)) } },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.common_delete_named, mod.name)) },
        text = { Text(stringResource(R.string.remod_delete_confirm)) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }, enabled = !busy) { Text(stringResource(R.string.common_delete)) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
internal fun ReEngineModsPage(
    installedGames: List<ReEngineInstalledGame>,
    selectedGame: ReEngineInstalledGame?,
    scanningGames: Boolean,
    mods: List<ReEngineModEntry>,
    busy: Boolean,
    catalogReady: Boolean = true,
    errorMessage: String?,
    onSelectGame: (ReEngineInstalledGame) -> Unit,
    onRefreshGames: () -> Unit,
    onImportZip: () -> Unit,
    onImportFramework: () -> Unit = {},
    onDownloadFramework: () -> Unit = {},
    onToggle: (ReEngineModEntry, Boolean) -> Unit,
    onRemove: (ReEngineModEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    var gameMenuExpanded by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(0) }
    var filter by remember(selectedGame?.key) { mutableStateOf(0) }
    var query by remember(selectedGame?.key) { mutableStateOf("") }
    var gameQuery by remember { mutableStateOf("") }
    var browseFolder by remember(selectedGame?.key) { mutableStateOf(selectedGame?.folder) }
    var entries by remember(selectedGame?.key) { mutableStateOf<List<File>>(emptyList()) }
    val context = LocalContext.current
    var frameworkReport by remember(selectedGame?.key) { mutableStateOf<ReEngineFrameworkSupport.Report?>(null) }
    var frameworkRefresh by remember(selectedGame?.key) { mutableStateOf(0) }
    val logs = frameworkReport?.logs.orEmpty()
    var openedLog by remember(selectedGame?.key) { mutableStateOf<File?>(null) }
    var logText by remember(selectedGame?.key, openedLog) { mutableStateOf<String?>(null) }
    var loading by remember(selectedGame?.key, tab) { mutableStateOf(false) }
    var readingFile by remember(selectedGame?.key, openedLog) { mutableStateOf(false) }
    var localError by remember(selectedGame?.key) { mutableStateOf<String?>(null) }
    var localInfo by remember(selectedGame?.key) { mutableStateOf<String?>(null) }
    var browseRefresh by remember(selectedGame?.key) { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    var exportRoot by rememberSaveable { mutableStateOf<String?>(null) }
    var exportFile by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val exportedMessage = stringResource(R.string.remod_file_saved)
    val copiedMessage = stringResource(R.string.remod_copied)
    val exportFailure = stringResource(R.string.remod_export_failed)
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val root = exportRoot
        val source = exportFile
        exportRoot = null
        exportFile = null
        if (uri != null && root != null && source != null) {
            exporting = true
            localInfo = null
            localError = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = ReEngineGameFiles.checked(File(root), File(source))
                        require(file.isFile || file.isDirectory) { "The selected item is unavailable." }
                        val output = context.contentResolver.openOutputStream(uri, "w") ?: error(exportFailure)
                        output.use {
                            if (file.isDirectory) ReEngineGameFiles.zipFolder(File(root), file, it)
                            else ReEngineGameFiles.copyTo(File(root), file, it)
                        }
                    }
                }
                result.onSuccess { localInfo = exportedMessage }
                    .onFailure { localError = it.message ?: exportFailure }
                exporting = false
            }
        }
    }
    fun export(file: File) {
        val game = selectedGame ?: return
        if (exporting || exportRoot != null) return
        localError = null
        localInfo = null
        exportRoot = game.folder.absolutePath
        exportFile = file.absolutePath
        runCatching { exportPicker.launch(if (file.isDirectory) "${file.name}.zip" else file.name) }.onFailure {
            exportRoot = null
            exportFile = null
            localError = it.message ?: exportFailure
        }
    }
    fun copy(text: String) {
        runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("DroidDeck", text))
        }.onSuccess { localInfo = copiedMessage }.onFailure { localError = it.message }
    }

    LaunchedEffect(selectedGame?.key, browseFolder, tab, browseRefresh) {
        val game = selectedGame ?: return@LaunchedEffect
        if (tab == 1) {
            loading = true
            entries = emptyList()
            localError = null
            val result = withContext(Dispatchers.IO) {
                runCatching { ReEngineGameFiles.list(game.folder, browseFolder ?: game.folder) }
            }
            result.onSuccess { entries = it }.onFailure { localError = it.message }
            loading = false
        }
    }

    LaunchedEffect(selectedGame?.key, mods, tab, frameworkRefresh) {
        val game = selectedGame ?: return@LaunchedEffect
        val result = withContext(Dispatchers.IO) { runCatching { ReEngineFrameworkSupport.inspect(game.folder) } }
        result.onSuccess { frameworkReport = it }.onFailure { localError = it.message }
    }

    LaunchedEffect(selectedGame?.key, openedLog) {
        logText = null
        readingFile = false
        val file = openedLog ?: return@LaunchedEffect
        val game = selectedGame ?: return@LaunchedEffect
        if (!ReEngineGameFiles.canPreview(file)) {
            readingFile = false
            return@LaunchedEffect
        }
        readingFile = true
        val result = withContext(Dispatchers.IO) {
            runCatching { ReEngineFrameworkSupport.readTail(game.folder, file) }
        }
        result.onSuccess { logText = it }.onFailure { localError = it.message }
        readingFile = false
    }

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
    val shownMods = remember(uiMods, selectedGame?.key, filter, query) {
        uiMods.filter { mod -> reEngineModMatches(mod.source, selectedGame?.key, filter, query) }
    }
    val colors = MaterialTheme.colorScheme
    val gameLabel = selectedGame?.name ?: stringResource(R.string.remod_select_game)
    val fwLabel = when {
        frameworkReport == null -> stringResource(R.string.remod_framework_checking)
        frameworkReport?.proxyPresent != true -> stringResource(R.string.remod_framework_missing)
        else -> stringResource(when (frameworkReport?.evidence) {
            ReEngineFrameworkSupport.Evidence.ILLEGAL_INSTRUCTION -> R.string.remod_fw_illegal
            ReEngineFrameworkSupport.Evidence.INIT_FAILURE -> R.string.remod_fw_failed
            ReEngineFrameworkSupport.Evidence.RUNTIME_EXCEPTION -> R.string.remod_fw_exception
            ReEngineFrameworkSupport.Evidence.INITIALIZED -> R.string.remod_fw_initialized
            ReEngineFrameworkSupport.Evidence.STARTED -> R.string.remod_fw_started
            else -> R.string.remod_fw_proxy
        })
    }

    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
        Column(modifier.fillMaxSize().background(colors.background).padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = !busy && !exporting) { gameQuery = ""; gameMenuExpanded = true },
                    shape = RoundedCornerShape(14.dp), color = colors.surface,
                ) {
                    Row(Modifier.padding(9.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ReEngineGameArtwork(selectedGame, Modifier.size(width = 45.dp, height = 56.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.rail_re_engine_mods), style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant)
                            Text(gameLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(stringResource(R.string.remod_change_game), color = colors.primary,
                                style = MaterialTheme.typography.labelSmall)
                        }
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = colors.primary)
                    }
                }
                IconButton(onClick = onRefreshGames, enabled = !busy && !scanningGames && !exporting) {
                    Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.remod_refresh), tint = colors.onSurface)
                }
            }
            if (gameMenuExpanded) AlertDialog(
                onDismissRequest = { gameMenuExpanded = false },
                title = { Text(stringResource(R.string.remod_select_game)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = gameQuery, onValueChange = { gameQuery = it }, singleLine = true,
                            placeholder = { Text(stringResource(R.string.remod_search_games)) }, modifier = Modifier.fillMaxWidth())
                        LazyColumn(Modifier.heightIn(max = 300.dp)) {
                            items(installedGames.filter { it.name.contains(gameQuery.trim(), true) }, key = { it.key }) { game ->
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(if (game.key == selectedGame?.key) colors.surfaceVariant else colors.surface)
                                    .clickable(enabled = !busy) {
                                        onSelectGame(game); tab = 0; gameMenuExpanded = false
                                    }.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ReEngineGameArtwork(game, Modifier.size(width = 36.dp, height = 48.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(game.name, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(game.source, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        if (installedGames.isEmpty()) Text(stringResource(R.string.remod_no_games))
                    }
                },
                confirmButton = { TextButton(onClick = { gameMenuExpanded = false }) { Text(stringResource(R.string.remod_close)) } },
            )
            TabRow(selectedTabIndex = tab, containerColor = colors.surface, contentColor = colors.primary) {
                listOf(R.string.remod_mods, R.string.remod_files, R.string.remod_framework).forEachIndexed { index, label ->
                    Tab(selected = tab == index, onClick = { tab = index; openedLog = null; localError = null; localInfo = null },
                        text = { Text(stringResource(label), maxLines = 1, style = MaterialTheme.typography.labelMedium,
                            overflow = TextOverflow.Ellipsis, color = if (tab == index) colors.primary else colors.onSurfaceVariant) })
                }
            }
            (errorMessage ?: localError)?.let {
                Text(it, Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            localInfo?.let {
                Text(it, Modifier.padding(vertical = 4.dp), color = LocalPalette.current.good,
                    style = MaterialTheme.typography.labelSmall)
            }
            if (exporting) Text(stringResource(R.string.remod_exporting), Modifier.padding(vertical = 4.dp),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            val openFile = openedLog
            if (openFile != null && tab != 0) {
                Column(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { openedLog = null; localError = null; localInfo = null }) {
                            Text(stringResource(R.string.remod_back))
                        }
                        Text(openFile.name, Modifier.weight(1f), color = colors.onSurface,
                            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { logText?.let(::copy) }, enabled = logText != null && !readingFile,
                            modifier = Modifier.weight(1f)) { Text(stringResource(R.string.remod_copy_text)) }
                        Button(onClick = { export(openFile) }, enabled = !exporting && exportRoot == null,
                            modifier = Modifier.weight(1f)) { Text(stringResource(R.string.remod_save_file)) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            logText?.let { body ->
                                runCatching {
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, openFile.name)
                                        putExtra(Intent.EXTRA_TEXT, body)
                                    }
                                    context.startActivity(Intent.createChooser(send, null))
                                }.onFailure { localError = it.message }
                            }
                        }, enabled = logText != null && !readingFile, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.remod_share_text))
                        }
                        TextButton(onClick = { copy(openFile.absolutePath) }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.remod_copy_path))
                        }
                    }
                    Text(stringResource(if (ReEngineGameFiles.canPreview(openFile)) R.string.remod_preview_limit else R.string.remod_binary_file),
                        Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    if (ReEngineGameFiles.canPreview(openFile)) {
                        SelectionContainer(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(colors.surface)) {
                            Text(logText ?: stringResource(if (readingFile) R.string.remod_reading_file else R.string.remod_no_preview),
                                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
                                color = colors.onSurface, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        }
                    }
                }
            } else when (tab) {
                0 -> {
                    LazyVerticalGrid(columns = GridCells.Adaptive(310.dp), modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    ReEngineCountTile(stringResource(R.string.remod_total), uiMods.size, Modifier.weight(1f))
                                    ReEngineCountTile(stringResource(R.string.remod_active), enabledCount, Modifier.weight(1f))
                                    Button(onClick = onImportZip, enabled = !busy && catalogReady && selectedGame != null,
                                        modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Text(stringResource(R.string.remod_import), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                                        placeholder = { Text(stringResource(R.string.remod_search)) },
                                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                                        modifier = Modifier.weight(1f))
                                }
                                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(
                                        stringResource(R.string.remod_all, uiMods.size),
                                        stringResource(R.string.remod_installed, enabledCount),
                                        stringResource(R.string.remod_inactive, uiMods.size - enabledCount),
                                    ).forEachIndexed { index, label ->
                                        FilterChip(selected = filter == index, onClick = { filter = index },
                                            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall) },
                                            modifier = Modifier.weight(1f),
                                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = colors.primary, selectedLabelColor = colors.onPrimary))
                                    }
                                }
                                if (selectedGame != null) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(colors.surfaceVariant).clickable { tab = 2 }.padding(9.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Outlined.Extension, contentDescription = null, tint = colors.primary)
                                    Text("REFramework", color = colors.onSurface, style = MaterialTheme.typography.labelMedium)
                                    Text(fwLabel, Modifier.weight(1f), color = colors.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant)
                                }
                            }
                        }
                        if (shownMods.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Text(stringResource(if (busy) R.string.remod_loading else if (query.isNotBlank() || filter != 0) R.string.remod_no_matches else R.string.remod_empty),
                                    Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        } else gridItems(shownMods, key = { it.id }) { mod ->
                            ReEngineModRow(mod, busy || !catalogReady, { onToggle(mod.source, it) }, { onRemove(mod.source) })
                        }
                    }
                }
                1 -> {
                    Column(Modifier.weight(1f).fillMaxWidth()) {
                        if (selectedGame == null) {
                            Text(stringResource(R.string.remod_select_game), Modifier.padding(12.dp))
                        } else {
                            val root = selectedGame.folder
                            val folder = browseFolder ?: root
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    runCatching { ReEngineGameFiles.parent(root, folder) }
                                        .onSuccess { browseFolder = it }.onFailure { localError = it.message }
                                }, enabled = folder != root && !loading) { Text(stringResource(R.string.remod_up)) }
                                Text(runCatching { ReEngineGameFiles.relativePath(root, folder) }.getOrDefault("/"),
                                    Modifier.weight(1f), color = colors.onSurface, style = MaterialTheme.typography.labelMedium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = { copy(folder.absolutePath) }) { Text(stringResource(R.string.remod_copy_path)) }
                                IconButton(onClick = { browseRefresh++ }, enabled = !loading) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.remod_refresh_files))
                                }
                            }
                            if (folder != root) {
                                TextButton(onClick = { export(folder) }, enabled = !busy && !exporting && exportRoot == null && !loading) {
                                    Text(stringResource(R.string.remod_export_folder))
                                }
                            }
                            when {
                                loading -> Text(stringResource(R.string.remod_reading_folder), Modifier.padding(12.dp))
                                entries.isEmpty() && localError == null -> Text(stringResource(R.string.remod_empty_folder),
                                    Modifier.padding(12.dp), color = colors.onSurfaceVariant)
                                else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    items(entries, key = { it.path }) { entry ->
                                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.surface)
                                            .clickable {
                                                localInfo = null
                                                localError = null
                                                if (entry.isDirectory) browseFolder = entry else openedLog = entry
                                            }.padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Icon(if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.Code,
                                                contentDescription = null, tint = colors.primary)
                                            Column(Modifier.weight(1f)) {
                                                Text(entry.name, style = MaterialTheme.typography.bodyMedium,
                                                    color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                Text(if (entry.isDirectory) stringResource(R.string.remod_folder)
                                                    else stringResource(R.string.remod_bytes, entry.length()),
                                                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                            }
                                            Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    if (selectedGame == null) {
                        Text(stringResource(R.string.remod_select_game), Modifier.padding(16.dp))
                    } else {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(stringResource(R.string.remod_fw_status), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(fwLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                                frameworkReport?.commit?.let { Text("Commit: " + it, style = MaterialTheme.typography.labelSmall) }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { frameworkRefresh++ }) { Text(stringResource(R.string.remod_fw_refresh)) }
                                    val latest = logs.firstOrNull { it.name.equals("re2_framework_log.txt", true) } ?: logs.firstOrNull()
                                    Button(onClick = { openedLog = latest }, enabled = latest != null, modifier = Modifier.weight(1f)) {
                                        Text(stringResource(R.string.remod_open_log))
                                    }
                                }
                                Text(stringResource(R.string.remod_fw_candidate_note), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ReEngineFrameworkSupport.RELEASE_URL)))
                                    }.onFailure { localError = it.message }
                                }) { Text(stringResource(R.string.remod_fw_download)) }
                                Button(onClick = onDownloadFramework, enabled = !busy && catalogReady, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.remod_fw_direct_download))
                                }
                                Text(stringResource(R.string.remod_fw_update_note), style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                                Button(onClick = onImportFramework, enabled = !busy && catalogReady) {
                                    Text(stringResource(R.string.remod_fw_import))
                                }
                                TextButton(onClick = onImportZip, enabled = !busy && catalogReady) {
                                    Text(stringResource(R.string.remod_fw_import_addon))
                                }
                            }
                            Divider(color = MaterialTheme.colorScheme.outlineVariant)
                            Text(stringResource(R.string.remod_log_files), Modifier.padding(start = 14.dp, top = 12.dp, bottom = 6.dp),
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            when {
                                loading -> Text(stringResource(R.string.remod_fw_refresh), Modifier.padding(14.dp))
                                logs.isEmpty() -> Text(stringResource(R.string.remod_no_logs),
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
                                        Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = colors.primary)
                                    }
                                    Divider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                            Text(stringResource(R.string.remod_preview_limit),
                                Modifier.padding(14.dp), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
