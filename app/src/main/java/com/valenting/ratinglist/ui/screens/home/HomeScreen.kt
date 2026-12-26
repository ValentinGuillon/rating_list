package com.valenting.ratinglist.ui.screens.home

import com.valenting.ratinglist.ui.components.RatingListDialogButton
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListCard
import com.valenting.ratinglist.ui.theme.RatingListTokens
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock

/** UI projection only. The real list will be supplied by the collection repository. */
data class HomeCollection(val id: String, val name: String, val cardCount: Int)

@Composable
fun HomeScreen(
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onToggleLanguage: () -> Unit,
    preferencesAvailable: Boolean = true,
    collections: List<HomeCollection> = emptyList(),
    hasArchives: Boolean = false,
    onOpenCollection: ((String) -> Unit)? = null,
    onAddCollection: (() -> Unit)? = null,
    onArchives: (() -> Unit)? = null,
    onImport: (() -> Unit)? = null,
    onExport: (() -> Unit)? = null,
    onToggleTimeFormat: (() -> Unit)? = null,
) {
    val colors = RatingListTokens.colors
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var backupOpen by rememberSaveable { mutableStateOf(false) }
    var pendingCollection by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        Surface(color = colors.bar, contentColor = colors.text) {
            Box(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp)) {
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 16.dp)) {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                        MenuIcon(R.drawable.ic_more_vert, stringResource(R.string.home_menu))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (darkTheme) R.string.light_mode else R.string.dark_mode)) },
                            leadingIcon = { MenuIcon(if (darkTheme) R.drawable.ic_light_mode else R.drawable.ic_dark_mode) },
                            enabled = preferencesAvailable,
                            onClick = { menuOpen = false; onToggleTheme() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_language)) },
                            leadingIcon = { MenuIcon(R.drawable.ic_language) },
                            enabled = preferencesAvailable,
                            onClick = { menuOpen = false; onToggleLanguage() },
                        )
                        if (onToggleTimeFormat != null) DropdownMenuItem(
                            text = { Text(stringResource(if (LocalUse24HourClock.current) R.string.time_format_24 else R.string.time_format_12)) },
                            leadingIcon = { MenuIcon(R.drawable.ic_clock) },
                            enabled = preferencesAvailable,
                            onClick = { menuOpen = false; onToggleTimeFormat() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_import_export)) },
                            leadingIcon = { MenuIcon(R.drawable.ic_import_export) },
                            onClick = { menuOpen = false; backupOpen = true },
                        )
                    }
                }
            }
        }
        if (!preferencesAvailable) {
            Text(
                stringResource(R.string.settings_read_error),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                color = colors.duplicate,
            )
        }
        if (collections.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.home_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.muted,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            RatingListLazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(collections, key = { it.id }) { collection ->
                    RatingListCard(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 94.dp),
                        onClick = onOpenCollection?.let { open -> { open(collection.id) } },
                    ) {
                        Column(
                            Modifier.align(Alignment.Center).fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(collection.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                            Text(pluralStringResource(R.plurals.card_count, collection.cardCount, collection.cardCount), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        Surface(color = colors.bar, contentColor = colors.text) {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasArchives) {
                    RatingListButton(
                        label = stringResource(R.string.action_archives),
                        onClick = { onArchives?.invoke() },
                        enabled = onArchives != null,
                        modifier = Modifier.weight(1f),
                    )
                }
                RatingListButton(
                    label = stringResource(R.string.action_add_collection),
                    onClick = { if (onAddCollection != null) onAddCollection() else pendingCollection = true },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (pendingCollection) {
        AlertDialog(
            onDismissRequest = { pendingCollection = false },
            title = { Text(stringResource(R.string.action_add_collection)) },
            text = { Text(stringResource(R.string.collection_pending)) },
            confirmButton = { RatingListDialogButton(onClick = { pendingCollection = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
    if (backupOpen) {
        AlertDialog(
            onDismissRequest = { backupOpen = false },
            title = { Text(stringResource(R.string.action_import_export)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(if (onImport == null || onExport == null) R.string.backup_pending else R.string.backup_description))
                    RatingListButton(
                        label = stringResource(R.string.action_import_profile),
                        enabled = onImport != null,
                        onClick = { backupOpen = false; onImport?.invoke() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RatingListButton(
                        label = stringResource(R.string.action_export_profile),
                        enabled = onExport != null,
                        onClick = { backupOpen = false; onExport?.invoke() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = { RatingListDialogButton(onClick = { backupOpen = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun MenuIcon(@DrawableRes id: Int, description: String? = null) {
    Icon(painterResource(id), contentDescription = description, modifier = Modifier.size(24.dp))
}
