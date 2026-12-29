package com.valenting.ratinglist.ui.components

import android.util.Log
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.valenting.ratinglist.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A database commit is not a navigation operation. Once a save has returned,
 * keep the editor locked and navigate separately, on Android's main dispatcher.
 * Retrying a failed transition must never run the database write again. */
internal const val EDITOR_LOG_TAG = "RatingListEditor"

@Composable
internal fun SavedEditorNavigation(committed: Boolean, id: String?,
    onSaved: (String?) -> Unit, onBack: () -> Unit) {
    val navigate by rememberUpdatedState(onSaved)
    val back by rememberUpdatedState(onBack)
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    // Run after the committed editor state has been applied. Do not rely on the
    // composition coroutine dispatcher to be Android's main thread (notably in tests).
    LaunchedEffect(committed, id, attempt) {
        if (!committed) return@LaunchedEffect
        try {
            withContext(Dispatchers.Main.immediate) { navigate(id) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Log.e(EDITOR_LOG_TAG, "Post-commit editor navigation failed", e)
            failed = true
        }
    }
    if (committed && failed) AlertDialog(onDismissRequest = {},
        title = { Text(stringResource(R.string.saved_navigation_error_title)) },
        text = { Text(stringResource(R.string.saved_navigation_error_message)) },
        confirmButton = {
            RatingListDialogButton(onClick = { if (failed) { failed = false; attempt++ } },
                modifier = Modifier.testTag("retrySavedNavigation")) {
                Text(stringResource(R.string.saved_navigation_retry))
            }
        }, dismissButton = {
            RatingListDialogButton(onClick = {
                try { back() }
                catch (e: Exception) { Log.e(EDITOR_LOG_TAG, "Could not leave committed editor", e) }
            }) { Text(stringResource(R.string.action_close)) }
        })
}
