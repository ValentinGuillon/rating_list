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
import androidx.compose.runtime.saveable.rememberSaveable
import com.valenting.ratinglist.data.reminders.ReminderRuntime
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.cloud.CloudRuntime
import com.valenting.ratinglist.data.cloud.CloudImportReview
import com.valenting.ratinglist.data.cloud.DriveConsentRequired
import com.valenting.ratinglist.data.sync.SyncImportNotCurrent
import com.valenting.ratinglist.data.sync.SyncJournalStale
import com.valenting.ratinglist.data.sync.SyncJournalLimit
import com.valenting.ratinglist.data.sync.SyncEditorOpen
import com.valenting.ratinglist.data.cloud.CloudSnapshot
import com.valenting.ratinglist.data.cloud.StagedCloudProfile
import com.valenting.ratinglist.data.sync.SyncJournalReplacementBlocked
import com.valenting.ratinglist.data.backup.ProfileBackupMetadata
import com.valenting.ratinglist.data.backup.BackupProtectionRequired
import com.valenting.ratinglist.data.backup.BackupDestinationChanged
import com.valenting.ratinglist.data.backup.BackupSizeLimitExceeded
import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.data.local.covers
import com.valenting.ratinglist.domain.AddedTimestamp
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import androidx.compose.ui.platform.LocalResources
import com.valenting.ratinglist.data.backup.PortableProfileBackup
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.domain.CollectionRules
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
    hasCollections: Boolean,
    backupState: ProfileStateEntity?,
    welcomeFinish: (() -> Unit)? = null,
    welcomeSaving: Boolean = false,
    content: @Composable (onImport: () -> Unit, onExport: () -> Unit,
        cloudSection: @Composable (onClose: () -> Unit) -> Unit) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val reminders = remember(context) { ReminderRuntime.get(context) }
    val cloud = remember(context) { CloudRuntime.get(context) }
    val syncBinding by cloud.syncEnrollment.collectAsState(initial = null)
    val store = remember(context) { AndroidImageStorage.get(context) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ProfileBackup?>(null) }
    var stagedCloud by remember { mutableStateOf<StagedCloudProfile?>(null) }
    var sharedReview by remember { mutableStateOf<CloudImportReview?>(null) }
    var sharedImportRequested by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var importDraftId by remember { mutableStateOf<String?>(null) }
    var exportAsZip by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var restoreSettings by remember { mutableStateOf(true) }
    var protection by remember { mutableStateOf<ProfileBackupMetadata?>(null) }
    var editedImport by remember { mutableStateOf(false) }
    var replacementGeneration by rememberSaveable { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<Int?>(null) }
    var activationOffer by rememberSaveable { mutableIntStateOf(0) }
    val colors = RatingListTokens.colors

    fun discardImport() {
        importDraftId?.let(store::discard)
        importDraftId = null; pending = null; stagedCloud = null; source = null; protection = null; editedImport = false; restoreSettings = true
        sharedReview = null; sharedImportRequested = false
    }

    suspend fun checkSharedReview(profile: ProfileBackup) {
        sharedReview = null
        try {
            val review = cloud.reviewSharedImport(profile)
            if (review != null) {
                sharedImportRequested = true
                sharedReview = review
            } else if (sharedImportRequested) message = R.string.sync_changed_retry
        } catch (e: CancellationException) { throw e }
        catch (_: SyncImportNotCurrent) { sharedImportRequested = true; message = R.string.sync_import_not_current }
        catch (_: DriveConsentRequired) { sharedImportRequested = true; message = R.string.cloud_authorization_needed }
        catch (_: Exception) { sharedImportRequested = true; message = R.string.sync_import_not_current }
    }

    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickerOpen = false
        if (uri != null && !busy) {
            discardImport()
            busy = true
            scope.launch {
                try {
                    val draftId = CollectionRules.newId()
                    importDraftId = draftId
                    val (profile, edited) = withContext(Dispatchers.IO) {
                        val loaded = requireNotNull(resolver.openInputStream(uri)).use { PortableProfileBackup.read(it, store, draftId) }
                        loaded to loaded.hasEditedContent
                    }
                    pending = profile
                    editedImport = edited
                    source = uri
                    sharedImportRequested = syncBinding != null
                    checkSharedReview(profile)
                } catch (e: CancellationException) { throw e }
                catch (_: UnsupportedProfileVersion) { discardImport(); message = R.string.backup_unsupported_version }
                catch (_: BackupSizeLimitExceeded) { discardImport(); message = R.string.backup_size_limit }
                catch (_: Exception) { discardImport(); message = R.string.backup_import_invalid }
                finally { busy = false }
            }
        }
    }
    fun stageCloud(snapshot: CloudSnapshot) {
        if (busy || pickerOpen) return
        discardImport(); busy = true
        scope.launch {
            try {
                val draftId = CollectionRules.newId()
                importDraftId = draftId
                val staged = cloud.stage(snapshot, draftId)
                stagedCloud = staged
                pending = staged.profile
            } catch (e: CancellationException) { discardImport(); throw e }
            catch (_: UnsupportedProfileVersion) { discardImport(); message = R.string.backup_unsupported_version }
            catch (_: BackupSizeLimitExceeded) { discardImport(); message = R.string.backup_size_limit }
            catch (_: Exception) { discardImport(); message = R.string.cloud_restore_failed }
            finally { busy = false }
        }
    }
    fun finishExport(uri: Uri?) {
        pickerOpen = false
        val zip = exportAsZip
        exportAsZip = null
        if (uri == null || busy || zip == null) return
        if (uri == source) { message = R.string.backup_same_file; return }
        busy = true
        scope.launch {
            try {
                val settings = preferences.preferences.first()
                require(!settings.readFailed)
                val result = collections.writeBackup(settings, zip) {
                    requireNotNull(resolver.openOutputStream(uri, "wt"))
                }
                if (pending != null) protection = result.metadata.takeIf { result.coversCurrent }
                message = if (result.coversCurrent) R.string.backup_export_success else R.string.backup_export_older
            } catch (e: CancellationException) { throw e }
            catch (_: BackupDestinationChanged) { message = R.string.backup_destination_changed }
            catch (_: BackupSizeLimitExceeded) { message = R.string.backup_size_limit }
            catch (_: Exception) { message = R.string.backup_export_failed }
            finally { busy = false }
        }
    }
    val createJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), ::finishExport)
    val createZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), ::finishExport)
    fun pickImport() {
        if (busy || pickerOpen) return
        pickerOpen = true
        try { openDocument.launch(arrayOf("*/*")) }
        catch (_: Exception) { pickerOpen = false; message = R.string.backup_picker_failed }
    }
    fun pickExport() {
        if (busy || pickerOpen) return
        busy = true
        scope.launch {
            try {
                val zip = collections.backupNeedsZip()
                exportAsZip = zip
                val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))
                pickerOpen = true
                if (zip) createZip.launch("RatingList-$stamp.zip") else createJson.launch("RatingList-$stamp.json")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { pickerOpen = false; exportAsZip = null; message = R.string.backup_export_failed }
            finally { busy = false }
        }
    }
    val backedUp = protection?.let { backupState?.covers(it) } == true
    val sharedImport = stagedCloud == null && (sharedImportRequested || syncBinding != null || sharedReview != null)
    // A changed visible head disables confirmation immediately. The actual
    // remote read and transaction checks remain authoritative.
    val reviewedCurrent = sharedReview?.offer?.let { it.profileId == backupState?.profileId && it.appliedStateId == backupState?.stateId &&
        it.replicaId == syncBinding?.replicaId } == true
    fun confirmImport(profile: ProfileBackup) {
        if (busy || pickerOpen || pending !== profile ||
            (if (sharedImport) !reviewedCurrent else hasCollections && !backedUp)) return
        val shared = if (sharedImport) sharedReview ?: return else null
        val receipt = protection
        val restore = restoreSettings
        val fromCloud = stagedCloud
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (shared != null) cloud.confirmSharedImport(shared, profile, importDraftId)
                    else if (fromCloud == null) collections.replaceProfile(profile, importDraftId, receipt)
                    else cloud.restoreStaged(fromCloud, importDraftId, receipt)
                    reminders.safeReconcile(force = true, discardPending = true)
                }
                replacementGeneration++
                activationOffer = profile.enabledReminderCount
                // Room and DataStore cannot share a transaction. The data replacement is
                // committed first; a settings failure is reported separately, not as rollback.
                discardImport()
                var settingsFailure = false
                if (restore) {
                    try { preferences.restore(profile.preferences) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { settingsFailure = true }
                }
                // Data is already committed. A local cloud-setting write failure
                // is not a failed profile import, and must not undo the restore.
                var cloudFailure = false
                if (fromCloud != null) {
                    try { cloud.noteRestored(fromCloud) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { cloudFailure = true }
                }
                message = when {
                    cloudFailure -> R.string.cloud_restore_settings_failed
                    settingsFailure -> R.string.backup_import_settings_failed
                    shared != null -> R.string.sync_import_success
                    else -> R.string.backup_import_success
                }
            } catch (e: CancellationException) { throw e }
            catch (_: BackupProtectionRequired) { protection = null; message = R.string.backup_protection_required }
            catch (_: SyncJournalReplacementBlocked) { discardImport(); message = R.string.sync_import_blocked }
            catch (_: SyncJournalStale) { sharedReview = null; message = R.string.sync_changed_retry }
            catch (_: SyncImportNotCurrent) { sharedReview = null; message = R.string.sync_import_not_current }
            catch (_: SyncJournalLimit) { sharedReview = null; message = R.string.sync_recovery_required }
            catch (_: SyncEditorOpen) { sharedReview = null; message = R.string.sync_editor_open }
            catch (_: DriveConsentRequired) { sharedReview = null; message = R.string.cloud_authorization_needed }
            catch (_: BackupSizeLimitExceeded) { sharedReview = null; message = R.string.backup_size_limit }
            catch (_: Exception) { sharedReview = null; message = R.string.backup_import_failed }
            finally { busy = false }
        }
    }

    key(replacementGeneration) {
        content(::pickImport, ::pickExport) { close ->
            CloudBackupSection(cloud, backupState, hasCollections, close, ::stageCloud,
                welcomeFinish = welcomeFinish, welcomeSaving = welcomeSaving,
                welcomeBlocked = welcomeFinish != null && (busy || pickerOpen || pending != null || message != null || activationOffer > 0))
        }
    }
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
    } else if (activationOffer > 0) {
        AlertDialog(onDismissRequest = { activationOffer = 0 }, title = { Text(stringResource(R.string.reminders_title)) },
            text = { Text(stringResource(R.string.reminder_import_activation, activationOffer)) },
            confirmButton = { RatingListDialogButton(onClick = {
                activationOffer = 0; busy = true
                scope.launch {
                    try { reminders.activate() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = R.string.reminder_activation_failed }
                    finally { busy = false }
                }
            }) { Text(stringResource(R.string.reminder_activate)) } },
            dismissButton = { RatingListDialogButton({ activationOffer = 0 }) { Text(stringResource(R.string.reminder_later)) } })
    } else if (incoming != null && !pickerOpen) {
        AlertDialog(onDismissRequest = ::discardImport,
            title = { Text(stringResource(R.string.backup_replace_title)) },
            text = {
                val scrollState = rememberScrollState()
                Column(Modifier.scrollDirectionHints(scrollState).verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    incoming.metadata?.let { metadata ->
                        Text(stringResource(R.string.backup_created_at, AddedTimestamp.display(metadata.exportedAt,
                            LocalResources.current.configuration.locales[0], LocalUse24HourClock.current,
                            stringResource(R.string.date_component_day))))
                    }
                    if (editedImport) Text(stringResource(R.string.backup_edited_content), color = colors.duplicateWarning)
                    Text(stringResource(R.string.backup_summary, incoming.collections.size, incoming.archivedCount, incoming.cardCount))
                    if (incoming.imageHashes.isNotEmpty()) Text(stringResource(R.string.backup_image_count, incoming.imageHashes.size))
                    if (incoming.configuredReminderCount > 0) Text(stringResource(R.string.reminder_import_count,
                        incoming.configuredReminderCount, incoming.enabledReminderCount))
                    Text(stringResource(if (sharedImport) R.string.sync_import_warning else if (stagedCloud != null && cloud.syncPreviewAvailable)
                        R.string.sync_legacy_restore_warning else R.string.backup_replace_warning), color = colors.duplicate)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = restoreSettings, onCheckedChange = { restoreSettings = it },
                            colors = CheckboxDefaults.colors(checkedColor = colors.dialogAction, checkmarkColor = colors.background))
                        Text(stringResource(R.string.backup_restore_preferences))
                    }
                    if (sharedImport) {
                        if (reviewedCurrent) Text(stringResource(R.string.sync_import_reviewed))
                        else {
                            Text(stringResource(R.string.sync_import_not_current), color = colors.duplicateWarning)
                            RatingListButton(stringResource(R.string.sync_import_check), {
                                if (!busy) { busy = true; scope.launch {
                                    try { checkSharedReview(incoming) } finally { busy = false }
                                } }
                            }, Modifier.fillMaxWidth())
                        }
                    } else if (hasCollections) {
                        if (backedUp) Text(stringResource(R.string.backup_current_saved))
                        else {
                            Text(stringResource(R.string.backup_protection_required), color = colors.duplicateWarning)
                            RatingListButton(stringResource(R.string.backup_current_first), ::pickExport, Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = { RatingListButton(stringResource(R.string.backup_replace_action), { confirmImport(incoming) },
                enabled = if (sharedImport) reviewedCurrent else !hasCollections || backedUp, destructive = true) },
            dismissButton = { RatingListDialogButton(::discardImport) { Text(stringResource(R.string.action_cancel)) } })
    }
}
