package com.valenting.ratinglist.ui.screens.backup

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.cloud.CloudInventory
import com.valenting.ratinglist.data.cloud.CloudPhase
import com.valenting.ratinglist.data.cloud.CloudRuntime
import com.valenting.ratinglist.data.cloud.CloudSnapshot
import com.valenting.ratinglist.data.cloud.DriveConsentRequired
import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.domain.AddedTimestamp
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Optional cloud controls, inside the existing Import/Export dialog. */
@Composable
internal fun CloudBackupSection(runtime: CloudRuntime, profile: ProfileStateEntity?, hasCollections: Boolean,
    onClose: () -> Unit, onRestore: (CloudSnapshot) -> Unit) {
    val link by runtime.link.collectAsState()
    val phase by runtime.phase.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var awaitingConsent by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var history by remember { mutableStateOf<CloudInventory?>(null) }
    val colors = RatingListTokens.colors
    val working = busy || awaitingConsent || phase == CloudPhase.BUSY
    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: DriveConsentRequired) { error = R.string.cloud_authorization_needed }
            catch (_: Exception) { error = R.string.cloud_action_failed }
            finally { busy = false }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        awaitingConsent = false
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            action { runtime.connect(runtime.authorizationFromIntent(data)) }
        }
    }
    fun authorize() = action {
        val result = runtime.requestAuthorization()
        if (result.hasResolution()) {
            val pending = requireNotNull(result.pendingIntent)
            awaitingConsent = true
            try { launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build()) }
            catch (e: Exception) { awaitingConsent = false; throw e }
        } else runtime.connect(result)
    }
    fun showHistory() = action { history = runtime.snapshots() }

    HorizontalDivider()
    Text(stringResource(R.string.cloud_title), style = MaterialTheme.typography.titleMedium)
    val connected = link
    if (connected == null) {
        Text(stringResource(R.string.cloud_description))
        RatingListButton(stringResource(R.string.cloud_connect), ::authorize, Modifier.fillMaxWidth(), enabled = !working)
    } else {
        Text(stringResource(R.string.cloud_account, connected.account.email))
        if (connected.choiceRequired) {
            Text(stringResource(R.string.cloud_existing), color = colors.duplicateWarning)
            RatingListButton(stringResource(R.string.cloud_restore), ::showHistory, Modifier.fillMaxWidth(), enabled = !working)
            RatingListButton(stringResource(if (hasCollections || (profile?.revision ?: 0L) > 0) R.string.cloud_keep_profile else R.string.cloud_start_new),
                { action { runtime.keepProfile() } }, Modifier.fillMaxWidth(), enabled = !working)
            RatingListButton(stringResource(R.string.reminder_later), onClose, Modifier.fillMaxWidth(), enabled = !working)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = connected.automatic, onCheckedChange = { enabled -> action { runtime.setAutomatic(enabled) } },
                    enabled = !working, colors = CheckboxDefaults.colors(checkedColor = colors.dialogAction, checkmarkColor = colors.background))
                Text(stringResource(R.string.cloud_automatic))
            }
            val receipt = connected.receipt?.takeIf { it.profileId == profile?.profileId }
            if (receipt == null) Text(stringResource(R.string.cloud_no_backup))
            else Text(stringResource(R.string.cloud_last_backup, cloudDate(receipt.at)))
            val status = when {
                phase == CloudPhase.BUSY -> R.string.cloud_uploading
                phase == CloudPhase.AUTH_REQUIRED -> R.string.cloud_authorization_needed
                phase == CloudPhase.SIZE_LIMIT -> R.string.backup_size_limit
                phase == CloudPhase.RETRY -> R.string.cloud_retry
                phase == CloudPhase.QUEUED -> R.string.cloud_waiting
                profile == null -> R.string.backup_status_unavailable
                receipt?.covers(profile) == true -> R.string.cloud_current_saved
                profile.revision == 0L -> R.string.cloud_empty
                connected.automatic -> R.string.cloud_waiting
                else -> R.string.cloud_automatic_off
            }
            Text(stringResource(status), color = if (phase in setOf(CloudPhase.RETRY, CloudPhase.AUTH_REQUIRED, CloudPhase.SIZE_LIMIT)) colors.duplicateWarning else colors.text)
            RatingListButton(stringResource(R.string.cloud_backup_now), { action { runtime.backupNow() } },
                Modifier.fillMaxWidth(), enabled = !working && (profile?.revision ?: 0L) > 0)
            RatingListButton(stringResource(R.string.cloud_restore), ::showHistory, Modifier.fillMaxWidth(), enabled = !working)
        }
        if (phase == CloudPhase.AUTH_REQUIRED || error != null) {
            RatingListButton(stringResource(R.string.cloud_reconnect), ::authorize, Modifier.fillMaxWidth(), enabled = !working)
        }
        RatingListButton(stringResource(R.string.cloud_disconnect), { action { runtime.disconnect() } }, Modifier.fillMaxWidth(), enabled = !working)
        Text(stringResource(R.string.cloud_history_explanation), style = MaterialTheme.typography.bodySmall)
    }
    if (busy || awaitingConsent) Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = colors.dialogAction, modifier = Modifier.size(24.dp))
    }
    error?.let { Text(stringResource(it), color = colors.duplicateWarning) }
    history?.let { inventory ->
        AlertDialog(onDismissRequest = { history = null }, title = { Text(stringResource(R.string.cloud_restore)) },
            text = {
                val scroll = rememberScrollState()
                Column(Modifier.scrollDirectionHints(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!inventory.hasHistory) Text(stringResource(R.string.cloud_history_empty))
                    if (inventory.unavailable > 0) Text(stringResource(R.string.cloud_history_unavailable, inventory.unavailable), color = colors.duplicateWarning)
                    inventory.snapshots.groupBy { it.profileId }.entries.forEachIndexed { index, (id, backups) ->
                        Text(if (id == profile?.profileId) stringResource(R.string.cloud_current_profile)
                            else stringResource(R.string.cloud_other_profile, index + 1), style = MaterialTheme.typography.titleSmall)
                        backups.forEach { backup ->
                            val date = cloudDate(backup.exportedAt)
                            val count = stringResource(R.string.cloud_snapshot_counts, backup.collections, backup.cards, backup.images, backup.reminders)
                            RatingListButton("$date\n$count", {
                                history = null; onClose(); onRestore(backup)
                            }, Modifier.fillMaxWidth())
                        }
                    }
                }
            }, confirmButton = { RatingListDialogButton({ history = null }) { Text(stringResource(R.string.action_close)) } })
    }
}

@Composable
private fun cloudDate(millis: Long): String = AddedTimestamp.display(millis,
    LocalResources.current.configuration.locales[0], LocalUse24HourClock.current, stringResource(R.string.date_component_day))
