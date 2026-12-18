package com.valenting.ratinglist.ui.screens.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupCodec
import com.valenting.ratinglist.data.backup.UnsupportedProfileVersion
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.preferences.PreferencesRepository
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Own the document pickers outside the navigation destinations. No storage permission is needed. */
@Composable
fun ProfileBackupHost(
    collections: CollectionRepository,
    preferences: PreferencesRepository,
    content: @Composable (onImport: () -> Unit, onExport: () -> Unit) -> Unit,
) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ProfileBackup?>(null) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var restoreSettings by remember { mutableStateOf(true) }
    var backedUp by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    val colors = RatingListTokens.colors

    fun discardImport() { pending = null; source = null; backedUp = false; restoreSettings = true }

    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickerOpen = false
        if (uri != null && !busy) {
            discardImport()
            busy = true
            scope.launch {
                try {
                    val profile = withContext(Dispatchers.IO) {
                        requireNotNull(resolver.openInputStream(uri)).use(ProfileBackupCodec::read)
                    }
                    pending = profile
                    source = uri
                } catch (e: CancellationException) { throw e }
                catch (_: UnsupportedProfileVersion) { message = R.string.backup_unsupported_version }
                catch (_: Exception) { message = R.string.backup_import_invalid }
                finally { busy = false }
            }
        }
    }
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        pickerOpen = false
        if (uri != null && !busy) {
            if (uri == source) message = R.string.backup_same_file
            else {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val settings = preferences.preferences.first()
                            require(!settings.readFailed)
                            val bytes = ProfileBackupCodec.encode(collections.exportProfile(settings))
                            requireNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
                                stream.write(bytes)
                                stream.flush()
                            }
                        }
                        if (pending != null) backedUp = true
                        message = R.string.backup_export_success
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = R.string.backup_export_failed }
                    finally { busy = false }
                }
            }
        }
    }
    fun pickImport() {
        if (busy || pickerOpen) return
        pickerOpen = true
        try { openDocument.launch(arrayOf("*/*")) }
        catch (_: Exception) { pickerOpen = false; message = R.string.backup_picker_failed }
    }
    fun pickExport() {
        if (busy || pickerOpen) return
        pickerOpen = true
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))
        try { createDocument.launch("RatingList-$stamp.json") }
        catch (_: Exception) { pickerOpen = false; message = R.string.backup_picker_failed }
    }
    fun confirmImport(profile: ProfileBackup) {
        if (busy || pickerOpen || pending !== profile) return
        val restore = restoreSettings
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { collections.replaceProfile(profile) }
                // Room and DataStore cannot share a transaction. The data replacement is
                // committed first; a settings failure is reported separately, not as rollback.
                discardImport()
                if (restore) {
                    try { preferences.restore(profile.preferences) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = R.string.backup_import_settings_failed; return@launch }
                }
                message = R.string.backup_import_success
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = R.string.backup_import_failed }
            finally { busy = false }
        }
    }

    content(::pickImport, ::pickExport)
    val incoming = pending
    if (busy) {
        AlertDialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.backup_working)) },
            text = { Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = colors.dialogAction) } },
            confirmButton = {})
    } else if (message != null) {
        AlertDialog(onDismissRequest = { message = null },
            title = { Text(stringResource(R.string.action_import_export)) },
            text = { Text(stringResource(requireNotNull(message))) },
            confirmButton = { RatingListDialogButton({ message = null }) { Text(stringResource(R.string.action_close)) } })
    } else if (incoming != null && !pickerOpen) {
        AlertDialog(onDismissRequest = ::discardImport,
            title = { Text(stringResource(R.string.backup_replace_title)) },
            text = {
                val scrollState = rememberScrollState()
                Column(Modifier.scrollDirectionHints(scrollState).verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.backup_summary, incoming.collections.size, incoming.archivedCount, incoming.cardCount))
                    Text(stringResource(R.string.backup_replace_warning), color = colors.duplicate)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = restoreSettings, onCheckedChange = { restoreSettings = it },
                            colors = CheckboxDefaults.colors(checkedColor = colors.dialogAction, checkmarkColor = colors.background))
                        Text(stringResource(R.string.backup_restore_preferences))
                    }
                    if (backedUp) Text(stringResource(R.string.backup_current_saved))
                    else RatingListButton(stringResource(R.string.backup_current_first), ::pickExport, Modifier.fillMaxWidth())
                }
            },
            confirmButton = { RatingListButton(stringResource(R.string.backup_replace_action), { confirmImport(incoming) }, destructive = true) },
            dismissButton = { RatingListDialogButton(::discardImport) { Text(stringResource(R.string.action_cancel)) } })
    }
}
