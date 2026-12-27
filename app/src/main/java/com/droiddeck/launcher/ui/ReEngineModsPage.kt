package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.reengine.ReEngineModEntry

/**
 * UI scaffold for the RE Engine mod manager, using DroidDeck's active Material
 * theme and familiar card/button treatment rather than introducing a new theme.
 * Storage, archive import and apply/restore actions are wired by the host screen.
 */
@Composable
internal fun ReEngineModsPage(
    gameName: String,
    mods: List<ReEngineModEntry>,
    onImportZip: () -> Unit,
    onToggle: (ReEngineModEntry, Boolean) -> Unit,
    onRemove: (ReEngineModEntry) -> Unit,
    onApply: () -> Unit,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onImportZip, modifier = Modifier.weight(1f)) {
                Text("Import ZIP")
            }
            OutlinedButton(onClick = onRestore, modifier = Modifier.weight(1f)) {
                Text("Restore originals")
            }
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
                        "Import a mod ZIP to add it to this game's separate mod library. Nothing is copied into the game folder until you apply mods.",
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
                                if (mod.compatibilityBlocked || mod.compatibilityReason != null) {
                                    Text(
                                        text = (if (mod.compatibilityBlocked) "✕ Windows-only / blocked: " else "⚠ Compatibility unverified: ") +
                                            (mod.compatibilityReason ?: "Review mod requirements before use."),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (mod.compatibilityBlocked) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.tertiary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Switch(
                                checked = mod.enabled,
                                enabled = !mod.compatibilityBlocked,
                                onCheckedChange = { onToggle(mod, it) },
                            )
                            OutlinedButton(onClick = { onRemove(mod) }) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = onApply,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            enabled = mods.any { it.enabled },
        ) {
            Text("Apply enabled mods")
        }
    }
}
