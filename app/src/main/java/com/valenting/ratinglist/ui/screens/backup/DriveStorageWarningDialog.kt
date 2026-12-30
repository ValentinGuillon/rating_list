package com.valenting.ratinglist.ui.screens.backup

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.RatingListDialogButton

/** Explain the appData storage cost before any explicit OAuth request. */
@Composable
internal fun DriveStorageWarningDialog(onDismiss: () -> Unit, onConfirm: () -> Unit,
    enabled: Boolean = true) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cloud_storage_title)) },
        text = { Text(stringResource(R.string.cloud_storage_warning), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            RatingListDialogButton(onConfirm, Modifier.testTag("driveStorageConnect"), enabled = enabled) {
                Text(stringResource(R.string.cloud_storage_connect))
            }
        },
        dismissButton = {
            RatingListDialogButton(onDismiss, Modifier.testTag("driveStorageCancel")) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
