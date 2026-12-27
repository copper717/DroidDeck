package com.droiddeck.launcher.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.reengine.ReEngineGameFolder
import com.droiddeck.launcher.reengine.ReEngineGameFolderStore
import com.droiddeck.launcher.reengine.ReEngineModCatalog
import com.droiddeck.launcher.reengine.ReEngineModEntry
import com.droiddeck.launcher.reengine.ReEngineModImporter
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Imports ZIP archives into a private library and stores a user-granted game
 * folder URI. The selected game folder is not modified in this stage.
 */
@Composable
internal fun ReEngineModsHostPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalog = remember(context) {
        ReEngineModCatalog(File(context.filesDir, "re-engine-mods/catalog.json")).apply { load() }
    }
    val importer = remember(context) { ReEngineModImporter(context) }
    val folderStore = remember(context) { ReEngineGameFolderStore(context) }
    var mods by remember(catalog) { mutableStateOf(catalog.all()) }
    var gameFolder by remember(folderStore) { mutableStateOf(folderStore.load()) }
    var busy by remember { mutableStateOf(false) }
    var folderBusy by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            busy = true
            errorMessage = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { importer.import(uri, catalog) }
                }
                result.onSuccess { mods = catalog.all() }
                    .onFailure { errorMessage = it.message ?: "Could not import this ZIP archive." }
                busy = false
            }
        }
    }

    val gameFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null && !folderBusy) {
            folderBusy = true
            errorMessage = null
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val name = ReEngineGameFolderStore.queryDisplayName(context, uri)
                            folderStore.save(uri, name)
                        }
                    }
                    result.onSuccess { gameFolder = it }
                        .onFailure { errorMessage = it.message ?: "Could not save access to this folder." }
                    folderBusy = false
                }
            } catch (error: Exception) {
                errorMessage = error.message ?: "Android did not grant access to this folder."
                folderBusy = false
            }
        }
    }

    ReEngineModsPage(
        gameName = gameFolder?.displayName ?: "No game folder selected",
        gameFolder = gameFolder,
        mods = mods,
        busy = busy,
        folderBusy = folderBusy,
        errorMessage = errorMessage,
        onChooseGameFolder = { gameFolderPicker.launch(gameFolder?.uri) },
        onImportZip = { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")) },
        onToggle = { mod, enabled ->
            catalog.setEnabled(mod.id, enabled)
            mods = catalog.all()
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { catalog.save() } }
                result.onFailure {
                    catalog.setEnabled(mod.id, mod.enabled)
                    mods = catalog.all()
                    errorMessage = it.message ?: "Could not save the mod list."
                }
                busy = false
            }
        },
        onRemove = { mod ->
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val removed = catalog.remove(mod.id)
                        try {
                            catalog.save()
                            File(context.filesDir, "re-engine-mods/${mod.id}.zip").delete()
                        } catch (error: Exception) {
                            removed?.let(catalog::put)
                            throw error
                        }
                    }
                }
                result.onSuccess { mods = catalog.all() }
                    .onFailure { errorMessage = it.message ?: "Could not remove this mod." }
                busy = false
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun ReEngineModsPage(
    gameName: String,
    gameFolder: ReEngineGameFolder?,
    mods: List<ReEngineModEntry>,
    busy: Boolean,
    folderBusy: Boolean,
    errorMessage: String?,
    onChooseGameFolder: () -> Unit,
    onImportZip: () -> Unit,
    onToggle: (ReEngineModEntry, Boolean) -> Unit,
    onRemove: (ReEngineModEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "RE Engine Mods",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = gameName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Game folder access", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        gameFolder == null -> "Choose the folder containing the game's main executable. DroidDeck will only save access in this step."
                        !gameFolder.canRead || !gameFolder.canWrite -> "Folder selected, but Android no longer reports persistent read and write access. Select it again."
                        else -> "Persistent read and write access is saved. No game files have been changed."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onChooseGameFolder, enabled = !folderBusy && !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (folderBusy) "Checking folder access…" else if (gameFolder == null) "Choose game folder" else "Change game folder")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onImportZip, enabled = !busy && !folderBusy, modifier = Modifier.weight(1f)) {
                Text(if (busy) "Importing…" else "Import ZIP")
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Text(
                "Imported ZIPs stay in DroidDeck's private mod library. Compatibility is only a preliminary check; installing mods into the game and restoring original files are not available in this build yet.",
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
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("No mods imported", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Import a ZIP mod archive to inspect its file list and compatibility hints.",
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
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    mod.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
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
                                    text = (if (mod.compatibilityBlocked) "✕ Windows-only / blocked: " else "⚠ Compatibility unverified: ") +
                                        (mod.compatibilityReason ?: "Review mod requirements before use."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (mod.compatibilityBlocked) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.tertiary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (mod.enabled) "Selected in catalog" else "Not selected",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = mod.enabled,
                                enabled = !busy && !mod.compatibilityBlocked,
                                onCheckedChange = { onToggle(mod, it) },
                            )
                            OutlinedButton(onClick = { onRemove(mod) }, enabled = !busy) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}
