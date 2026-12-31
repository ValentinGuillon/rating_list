package com.valenting.ratinglist.ui.screens.backup

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.cloud.CloudBoundAccountMismatch
import com.valenting.ratinglist.data.cloud.CloudPhase
import com.valenting.ratinglist.data.cloud.CloudRuntime
import com.valenting.ratinglist.data.cloud.DriveConsentRequired
import com.valenting.ratinglist.data.cloud.displayedSyncResult
import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.data.sync.SyncManualResult
import com.valenting.ratinglist.data.sync.SyncDetachBlocked
import com.valenting.ratinglist.data.sync.SyncJournalStale
import com.valenting.ratinglist.data.sync.SyncResolutionReview
import com.valenting.ratinglist.data.sync.SyncResolutionInvalid
import com.valenting.ratinglist.data.sync.SyncEditorOpen
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.screens.onboarding.WelcomeDriveDecision
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Optional cloud controls, inside the existing Import/Export dialog. */
@Composable
internal fun CloudBackupSection(runtime: CloudRuntime, profile: ProfileStateEntity?,
    welcomeFinish: (() -> Unit)? = null, welcomeSaving: Boolean = false,
    welcomeBlocked: Boolean = false) {
    val link by runtime.link.collectAsState()
    val phase by runtime.phase.collectAsState()
    val binding by runtime.syncEnrollment.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var awaitingConsent by rememberSaveable { mutableStateOf(false) }
    var storageWarning by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var detachConfirm by remember(binding?.replicaId, link?.generation) { mutableStateOf(false) }
    // Review is deliberately not saveable: a recreated screen must review
    // the current alternatives again, never replay a saved confirmation.
    var conflictReview by remember(binding?.replicaId, link?.generation) { mutableStateOf<SyncResolutionReview?>(null) }
    val report by runtime.syncReport.collectAsState()
    val syncResult = displayedSyncResult(report, profile)
    val colors = RatingListTokens.colors
    val operationWorking = busy || awaitingConsent || phase == CloudPhase.BUSY
    val working = operationWorking || welcomeSaving || welcomeBlocked
    fun action(connection: Boolean = false, block: suspend () -> Unit) {
        if (busy) return
        busy = true; connecting = connection; error = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: DriveConsentRequired) { error = R.string.cloud_authorization_needed }
            catch (_: CloudBoundAccountMismatch) { error = R.string.sync_wrong_account }
            catch (_: SyncDetachBlocked) { error = R.string.sync_detach_blocked }
            catch (_: SyncJournalStale) { conflictReview = null; error = R.string.sync_changed_retry }
            catch (_: SyncResolutionInvalid) { error = R.string.sync_resolution_invalid }
            catch (_: SyncEditorOpen) { error = R.string.sync_editor_open }
            catch (_: Exception) { error = R.string.cloud_action_failed }
            finally { busy = false; connecting = false }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        awaitingConsent = false
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            action(connection = true) { runtime.connect(runtime.authorizationFromIntent(data)) }
        }
    }
    fun authorize() = action(connection = true) {
        val result = runtime.requestAuthorization()
        if (result.hasResolution()) {
            val pending = requireNotNull(result.pendingIntent)
            awaitingConsent = true
            try { launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build()) }
            catch (e: Exception) { awaitingConsent = false; throw e }
        } else runtime.connect(result)
    }
    fun requestConnect() { if (!working) storageWarning = true }

    if (welcomeFinish == null) {
        HorizontalDivider()
        Text(stringResource(R.string.cloud_title), style = MaterialTheme.typography.titleMedium)
    }
    // Connection discovery can take minutes before a link exists, and the
    // first exchange can continue after the local enrollment becomes visible.
    if (connecting || awaitingConsent) Text(stringResource(R.string.cloud_connecting))
    val connected = link
    if (connected == null) {
        if (welcomeFinish != null) {
            if (binding != null) Text(stringResource(R.string.sync_paused))
            WelcomeDriveDecision(welcomeFinish, ::requestConnect, enabled = !working && !storageWarning,
                connectEnabled = profile != null)
        } else {
            Text(stringResource(if (binding != null) R.string.sync_paused else R.string.sync_connect_description))
            RatingListButton(stringResource(if (binding != null) R.string.cloud_reconnect else R.string.cloud_connect),
                ::requestConnect, Modifier.fillMaxWidth(), enabled = !working)
        }
    } else {
        Text(stringResource(R.string.cloud_account, connected.account.email))
        val wrongAccount = binding?.let { it.accountId != connected.account.permissionId || it.namespace != runtime.namespace } == true
        Text(stringResource(R.string.sync_shared_description),
            style = MaterialTheme.typography.bodySmall)
        if (wrongAccount) Text(stringResource(R.string.sync_wrong_account), color = colors.duplicateWarning)
        val canOffer = binding == null && report?.joinOffer != null
        if (!canOffer && !connected.disconnecting && syncResult != SyncManualResult.DEVICE_INACTIVE) RatingListButton(stringResource(if (binding != null) R.string.sync_now else R.string.sync_continue_connection), { action(connection = binding == null) { runtime.syncNow(allowEnrollment = binding == null) } },
            Modifier.fillMaxWidth(), enabled = !working && profile != null && !wrongAccount)
        val runningStatus = when (phase) {
            CloudPhase.BUSY -> R.string.sync_running
            CloudPhase.AUTH_REQUIRED -> R.string.cloud_authorization_needed
            CloudPhase.RETRY -> if (binding == null) R.string.sync_connection_incomplete else R.string.sync_retry
            CloudPhase.SIZE_LIMIT -> R.string.backup_size_limit
            CloudPhase.QUEUED -> R.string.sync_pending
            CloudPhase.IDLE -> null
        }
        if (connected.disconnecting) Text(stringResource(R.string.sync_disconnect_pending), color = colors.duplicateWarning)
        else if (runningStatus != null) Text(stringResource(runningStatus), color =
            if (phase == CloudPhase.BUSY) colors.text else colors.duplicateWarning)
        else if (syncResult == null && binding != null) Text(stringResource(R.string.sync_waiting))
        else if (syncResult == null) Text(stringResource(R.string.sync_connection_incomplete))
        else syncResult?.let { result ->
            val status = when (result) {
                SyncManualResult.CURRENT -> R.string.sync_current
                SyncManualResult.PENDING -> R.string.sync_pending
                SyncManualResult.EDITOR_OPEN -> R.string.sync_editor_open
                SyncManualResult.CONFLICT -> R.string.sync_conflict
                SyncManualResult.RECOVERY_REQUIRED -> R.string.sync_recovery_required
                SyncManualResult.JOIN_MISMATCH -> R.string.sync_join_mismatch
                SyncManualResult.WRONG_ACCOUNT -> R.string.sync_wrong_account
                SyncManualResult.NOT_ENROLLED -> R.string.sync_not_enrolled
                SyncManualResult.DEVICE_INACTIVE -> R.string.sync_device_inactive
            }
            Text(stringResource(status), color = if (result == SyncManualResult.CURRENT) colors.text else colors.duplicateWarning)
        }
        if (!connected.disconnecting && syncResult == SyncManualResult.CONFLICT && binding != null && !wrongAccount) {
            RatingListButton(stringResource(R.string.sync_review_conflicts), {
                action {
                    conflictReview = runtime.reviewConflict(connected.generation)
                    if (conflictReview == null) error = R.string.sync_resolution_unavailable
                }
            }, Modifier.fillMaxWidth(), enabled = !working)
        }
        if (phase == CloudPhase.AUTH_REQUIRED || error != null || wrongAccount) {
            RatingListButton(stringResource(R.string.cloud_reconnect), ::requestConnect, Modifier.fillMaxWidth(), enabled = !working)
        }
        RatingListButton(stringResource(R.string.cloud_disconnect),
            { if (binding != null) detachConfirm = true else action { runtime.disconnect() } },
            Modifier.fillMaxWidth(), enabled = !working && !wrongAccount)
    }
    // A successful initial connection completes onboarding only after the actual
    // enrolled account and current content have been observed. Never complete
    // merely because OAuth returned or a link file exists.
    val welcomeBinding = binding
    val welcomeReady = welcomeFinish != null && !operationWorking && !welcomeBlocked &&
        !storageWarning && connected != null && !connected.disconnecting &&
        welcomeBinding != null && welcomeBinding.accountId == connected.account.permissionId &&
        welcomeBinding.namespace == runtime.namespace && syncResult == SyncManualResult.CURRENT && error == null
    LaunchedEffect(welcomeReady) {
        if (welcomeReady) welcomeFinish?.invoke()
    }
    if (welcomeFinish != null && connected != null) {
        // If a checked connection needs further attention, the user may still
        // defer that work. Preserve any enrollment/pending work exactly as in
        // Import / Export rather than disconnecting or dropping it implicitly.
        RatingListButton(stringResource(if (binding != null) R.string.welcome_done else R.string.welcome_maybe_later),
            welcomeFinish, Modifier.fillMaxWidth().testTag("welcomeMaybeLater"), enabled = !working && !storageWarning)
    }
    if (storageWarning) DriveStorageWarningDialog(
        onDismiss = { storageWarning = false },
        onConfirm = { storageWarning = false; if (!working) authorize() },
        enabled = !working,
    )
    // Use the same busy state as the Drive controls, including automatic
    // exchanges and work that outlives the dialog's own action coroutine.
    if (working) Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = colors.dialogAction, modifier = Modifier.size(24.dp))
    }
    error?.let { Text(stringResource(it), color = colors.duplicateWarning) }
    // The offer is an exact verified local/remote pair, not a saveable
    // Boolean. Reopening or recreating a dialog cannot authorize new content.
    val offer = report?.joinOffer
    if (!working && connected != null && binding == null && offer != null) {
        val generation = connected.generation
        fun cancelJoin() = action { runtime.cancelDriveReplacement(generation, offer) }
        AlertDialog(onDismissRequest = ::cancelJoin,
            title = { Text(stringResource(R.string.sync_replace_title)) },
            text = { Text(stringResource(R.string.sync_replace_confirmation)) },
            confirmButton = { RatingListDialogButton({ action(connection = true) { runtime.confirmDriveReplacement(generation, offer) } }) {
                Text(stringResource(R.string.sync_use_drive_content))
            } },
            dismissButton = { RatingListDialogButton(::cancelJoin) { Text(stringResource(R.string.sync_cancel_connection)) } })
    }
    conflictReview?.let { review ->
        if (connected != null && binding?.replicaId == review.replicaId) {
            SyncConflictReviewDialog(review, working, error, onDismiss = { conflictReview = null; error = null },
                onConfirm = { request -> action {
                    runtime.confirmConflict(connected.generation, request)
                    conflictReview = null
                } }, onCompleteReview = if (review.general) null else {
                    { action {
                        conflictReview = runtime.reviewConflict(connected.generation, general = true)
                        if (conflictReview == null) error = R.string.sync_resolution_unavailable
                    } }
                })
        }
    }
    if (detachConfirm) AlertDialog(onDismissRequest = { detachConfirm = false },
        title = { Text(stringResource(R.string.cloud_disconnect)) },
        text = { Text(stringResource(R.string.sync_detach_confirmation)) },
        confirmButton = { RatingListDialogButton({
            detachConfirm = false
            action { runtime.disconnect() }
        }) { Text(stringResource(R.string.action_confirm)) } },
        dismissButton = { RatingListDialogButton({ detachConfirm = false }) { Text(stringResource(R.string.action_cancel)) } })
}
