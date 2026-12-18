package com.kimshik.ratinglist.ui.screens.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kimshik.ratinglist.R
import com.kimshik.ratinglist.data.local.CollectionSnapshot
import com.kimshik.ratinglist.data.local.CollectionSummary
import com.kimshik.ratinglist.ui.components.*
import com.kimshik.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** First collection browser. Card editing, full sorting and search arrive in later milestones. */
@Composable
fun CollectionScreen(snapshot: CollectionSnapshot, onBack: () -> Unit,
    onArchive: suspend () -> Unit, onDelete: suspend () -> Unit, onRemoved: () -> Unit) {
    var menu by rememberSaveable { mutableStateOf(false) }
    var removeDialog by rememberSaveable { mutableStateOf(false) }
    var deleteDialog by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val colors = RatingListTokens.colors
    val scope = rememberCoroutineScope()
    fun remove(archive: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (archive) onArchive() else onDelete()
                onRemoved()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    BackHandler(enabled = busy) { }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        ScreenTopBar(title = snapshot.collection.name, onBack = onBack, backEnabled = !busy) {
            Box {
                IconButton(onClick = { menu = true }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.collection_menu))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_edit_template)) }, enabled = false, onClick = {})
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_rename_collection)) }, enabled = false, onClick = {})
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_remove_collection)) }, onClick = { menu = false; removeDialog = true })
                }
            }
        }
        Surface(color = colors.bar, contentColor = colors.text) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val sortName = snapshot.fields.firstOrNull { it.id == snapshot.collection.sortFieldId }?.name
                        ?: snapshot.fields.firstOrNull { it.isPrimary }?.name.orEmpty()
                    RatingListButton(stringResource(R.string.sort_label, sortName), {}, Modifier.weight(1.3f), enabled = false)
                    RatingListButton(stringResource(R.string.action_random), {}, Modifier.weight(1f), enabled = false)
                }
                OutlinedTextField("", {}, Modifier.fillMaxWidth(), enabled = false, singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_hint)) }, shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(disabledContainerColor = colors.input))
            }
        }
        if (snapshot.cards.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.collection_empty), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    Text(stringResource(R.string.card_creation_pending), color = colors.muted, textAlign = TextAlign.Center)
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(22.dp, 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(snapshot.cards, key = { it.id }) { card ->
                    RatingListCard(Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
                        Text(card.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.CenterStart))
                    }
                }
            }
        }
        ScreenBottomBar {
            RatingListButton(stringResource(R.string.action_add_card), {}, Modifier.weight(1f), enabled = false)
        }
    }
    if (removeDialog) AlertDialog(onDismissRequest = { removeDialog = false },
        title = { Text(stringResource(R.string.action_remove_collection)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.remove_collection_message, snapshot.collection.name))
            RatingListButton(stringResource(R.string.action_archive), { removeDialog = false; remove(true) }, Modifier.fillMaxWidth())
            RatingListButton(stringResource(R.string.action_delete_permanently), { removeDialog = false; deleteDialog = true }, Modifier.fillMaxWidth())
        } }, confirmButton = { TextButton(onClick = { removeDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (deleteDialog) AlertDialog(onDismissRequest = { deleteDialog = false },
        title = { Text(stringResource(R.string.action_delete_permanently)) },
        text = { Text(stringResource(R.string.delete_collection_message, snapshot.collection.name, snapshot.cards.size)) },
        confirmButton = { TextButton(onClick = { deleteDialog = false; remove(false) }) { Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate) } },
        dismissButton = { TextButton(onClick = { deleteDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (error) SaveErrorDialog { error = false }
    if (busy) AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.saving)) },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }, confirmButton = {})
}

@Composable
fun ArchivedCollectionsScreen(collections: List<CollectionSummary>, onBack: () -> Unit,
    onRestore: suspend (String) -> Unit, onDelete: suspend (String) -> Unit, onRestored: (String) -> Unit) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val selected = collections.firstOrNull { it.id == selectedId && it.archived }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val archived = collections.filter { it.archived }
    val colors = RatingListTokens.colors
    fun select(id: String, delete: Boolean) {
        if (busy) return
        deleting = delete
        selectedId = id
    }
    fun applySelection(id: String, delete: Boolean) {
        if (busy) return
        selectedId = null
        busy = true
        scope.launch {
            try {
                if (delete) onDelete(id) else { onRestore(id); onRestored(id) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    BackHandler(enabled = busy) { }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        ScreenTopBar(stringResource(R.string.archived_collections), onBack, backEnabled = !busy)
        if (archived.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.archives_empty))
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(22.dp, 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(archived, key = { it.id }) { item ->
                RatingListCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Text(pluralStringResource(R.plurals.card_count, item.cardCount, item.cardCount),
                            style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RatingListButton(stringResource(R.string.action_restore), { select(item.id, false) },
                                Modifier.weight(1f).testTag("restoreArchived-${item.id}"), enabled = !busy)
                            RatingListButton(stringResource(R.string.action_delete_permanently), { select(item.id, true) },
                                Modifier.weight(1.3f).testTag("deleteArchived-${item.id}"), enabled = !busy)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
    if (selected != null && !busy) AlertDialog(onDismissRequest = { selectedId = null },
        title = { Text(stringResource(if (deleting) R.string.action_delete_permanently else R.string.restore_collection_title)) },
        text = { Text(if (deleting) stringResource(R.string.delete_collection_message, selected.name, selected.cardCount)
            else stringResource(R.string.restore_existing_message, selected.name)) },
        confirmButton = { TextButton(onClick = { applySelection(selected.id, deleting) },
            modifier = Modifier.testTag("confirmArchivedAction")) {
            if (deleting) Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate)
            else Text(stringResource(R.string.action_restore))
        } },
        dismissButton = { TextButton(onClick = { selectedId = null }) { Text(stringResource(R.string.action_cancel)) } })
    if (error) SaveErrorDialog { error = false }
    if (busy) AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.saving)) },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }, confirmButton = {})
}

@Composable
private fun SaveErrorDialog(onClose: () -> Unit) = AlertDialog(onDismissRequest = onClose,
    title = { Text(stringResource(R.string.save_error_title)) },
    text = { Text(stringResource(R.string.save_error_message)) },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } })
