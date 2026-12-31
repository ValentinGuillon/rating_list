package com.valenting.ratinglist.ui.screens.home

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Patterns
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.copyableDialogLink
import com.valenting.ratinglist.ui.components.scrollDirectionHints

/** A single public support address, never taken from the user's Google account. */
internal fun contactEmailIntent(address: String): Intent? {
    val email = address.trim()
    if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) return null
    return Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(email, "@")}"))
}

private fun openContactEmail(context: Context, address: String): Boolean {
    val intent = contactEmailIntent(address) ?: return false
    return try {
        // Start directly rather than using a package-visibility-limited preflight.
        // Only a recipient is supplied; the user controls the message and sending.
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

@Composable
internal fun ContactDialog(
    onDismiss: () -> Unit,
    emailAddress: String = stringResource(R.string.contact_email),
    onOpenEmail: ((String) -> Boolean)? = null,
    onEnableHiddenMode: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val enableHiddenMode by rememberUpdatedState(onEnableHiddenMode)
    val address = emailAddress.trim()
    val configured = contactEmailIntent(address) != null
    var openFailed by rememberSaveable(address) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.contact_title)) },
        text = {
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier.scrollDirectionHints(scroll).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (configured) {
                    Text(stringResource(R.string.contact_message))
                    RatingListDialogButton(
                        onClick = {
                            openFailed = !(onOpenEmail?.invoke(address) ?: openContactEmail(context, address))
                        },
                        modifier = Modifier.fillMaxWidth().copyableDialogLink(address),
                    ) {
                        Text(address, textDecoration = TextDecoration.Underline, textAlign = TextAlign.Center)
                    }
                    if (openFailed) Text(stringResource(R.string.contact_email_unavailable))
                } else {
                    Text(stringResource(R.string.contact_not_configured))
                }
            }
        },
        confirmButton = {
            if (onEnableHiddenMode == null) {
                RatingListDialogButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
            } else {
                // Keep the existing unlabelled touch target and leave Close unchanged.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).testTag("contactHiddenMode")
                        .pointerInput(Unit) { detectTapGestures { enableHiddenMode?.invoke() } })
                    Spacer(Modifier.weight(1f))
                    RatingListDialogButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
                }
            }
        },
    )
}
