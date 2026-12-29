package com.valenting.ratinglist.ui.screens.reminders

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.reminders.ReminderRuntime
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton

/** Access is requested only after a saved reminder or an explicit Activate action. */
@Composable
internal fun ReminderAccessHost(runtime: ReminderRuntime) {
    val context = LocalContext.current
    val open by runtime.requestAccess.collectAsState()
    val change by runtime.changes.collectAsState()
    val granted = remember(change, open) { runtime.canNotify() to runtime.canSchedule() }
    val requestNotification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { runtime.resume() }
    var attempted by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(open, granted) { if (open && granted.first && granted.second) runtime.closeAccess() }
    if (!open || (granted.first && granted.second)) return
    AlertDialog(onDismissRequest = runtime::closeAccess, title = { Text(stringResource(R.string.reminder_permissions)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.reminder_permission_explanation))
            if (!granted.first) RatingListButton(stringResource(R.string.reminder_notification_access), {
                try {
                    if (Build.VERSION.SDK_INT >= 33 && !attempted) {
                        attempted = true; requestNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                } catch (_: Exception) { failed = true }
            }, Modifier.fillMaxWidth())
            if (!granted.second && Build.VERSION.SDK_INT >= 31) RatingListButton(stringResource(R.string.reminder_alarm_access), {
                try { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))) }
                catch (_: Exception) { failed = true }
            }, Modifier.fillMaxWidth())
            if (failed) Text(stringResource(R.string.reminder_settings_failed))
        }
    }, confirmButton = { RatingListDialogButton(runtime::closeAccess) { Text(stringResource(R.string.reminder_later)) } })
}
