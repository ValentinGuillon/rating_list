package com.valenting.ratinglist.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.valenting.ratinglist.R

/** Do not silently reinterpret a displayed confirmation against newer rows. */
@Composable
internal fun StaleBrowseActionDialog(onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.sync_browse_changed_title)) },
    text = { Text(stringResource(R.string.sync_browse_changed_message)) },
    confirmButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } })
