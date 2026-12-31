package com.valenting.ratinglist.ui.screens.home

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.copyableDialogLink
import com.valenting.ratinglist.ui.components.scrollDirectionHints

private const val RELEASES_URL = "https://github.com/ValentinGuillon/rating_list/releases/latest"

/** Manual updates only: the external handler opens the release page on explicit request. */
@Composable
internal fun UpdateDialog(onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    var openFailed by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_title)) },
        text = {
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier.scrollDirectionHints(scroll).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.update_message))
                RatingListDialogButton(
                    onClick = {
                        openFailed = try {
                            uriHandler.openUri(RELEASES_URL)
                            false
                        } catch (_: IllegalArgumentException) {
                            true
                        } catch (_: ActivityNotFoundException) {
                            true
                        } catch (_: SecurityException) {
                            true
                        }
                    },
                    modifier = Modifier.fillMaxWidth().copyableDialogLink(RELEASES_URL),
                ) {
                    Text(stringResource(R.string.update_releases),
                        textDecoration = TextDecoration.Underline, textAlign = TextAlign.Center)
                }
                if (openFailed) Text(stringResource(R.string.update_open_failed))
                Text(stringResource(R.string.update_instructions))
            }
        },
        confirmButton = {
            RatingListDialogButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}
