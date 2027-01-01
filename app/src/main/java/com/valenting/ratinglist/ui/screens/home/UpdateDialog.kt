package com.valenting.ratinglist.ui.screens.home

import android.content.ActivityNotFoundException
import androidx.annotation.StringRes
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
private const val PRIVACY_URL = "https://valentinguillon.github.io/rating_list/privacy.html"

/** Manual updates only: the external handler opens the release page on explicit request. */
@Composable
internal fun UpdateDialog(onDismiss: () -> Unit) = PublicWebLinkDialog(
    onDismiss = onDismiss,
    url = RELEASES_URL,
    titleRes = R.string.update_title,
    messageRes = R.string.update_message,
    linkRes = R.string.update_releases,
    errorRes = R.string.update_open_failed,
    instructionsRes = R.string.update_instructions,
)

/** The policy is public and available independently of Drive authorization. */
@Composable
internal fun PrivacyPolicyDialog(onDismiss: () -> Unit) = PublicWebLinkDialog(
    onDismiss = onDismiss,
    url = PRIVACY_URL,
    titleRes = R.string.privacy_title,
    messageRes = R.string.privacy_message,
    linkRes = R.string.privacy_open,
    errorRes = R.string.privacy_open_failed,
)

@Composable
private fun PublicWebLinkDialog(
    onDismiss: () -> Unit,
    url: String,
    @StringRes titleRes: Int,
    @StringRes messageRes: Int,
    @StringRes linkRes: Int,
    @StringRes errorRes: Int,
    @StringRes instructionsRes: Int? = null,
) {
    val uriHandler = LocalUriHandler.current
    var openFailed by rememberSaveable(url) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = {
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier.scrollDirectionHints(scroll).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(messageRes))
                RatingListDialogButton(
                    onClick = {
                        openFailed = try {
                            uriHandler.openUri(url)
                            false
                        } catch (_: IllegalArgumentException) {
                            true
                        } catch (_: ActivityNotFoundException) {
                            true
                        } catch (_: SecurityException) {
                            true
                        }
                    },
                    modifier = Modifier.fillMaxWidth().copyableDialogLink(url),
                ) {
                    Text(stringResource(linkRes),
                        textDecoration = TextDecoration.Underline, textAlign = TextAlign.Center)
                }
                if (openFailed) Text(stringResource(errorRes))
                if (instructionsRes != null) Text(stringResource(instructionsRes))
            }
        },
        confirmButton = {
            RatingListDialogButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}
