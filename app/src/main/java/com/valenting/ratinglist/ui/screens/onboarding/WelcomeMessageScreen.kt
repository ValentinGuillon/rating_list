package com.valenting.ratinglist.ui.screens.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.theme.RatingListTokens
import java.io.IOException
import kotlinx.coroutines.launch

/** Wait for the persisted acknowledgment, without disposing a running app on a read error. */
@Composable
fun WelcomeMessageHost(
    acknowledged: Boolean?,
    onAcknowledge: suspend () -> Unit,
    driveContent: @Composable (onFinish: () -> Unit, saving: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    var previouslyComplete by rememberSaveable { mutableStateOf(false) }
    SideEffect { if (acknowledged == true) previouslyComplete = true }
    if (acknowledged == true || previouslyComplete) {
        content()
    } else if (acknowledged == null) {
        // An unreadable store is not evidence that the introduction is required.
        BackHandler { }
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
            contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.settings_read_error), textAlign = TextAlign.Center)
        }
    } else {
        WelcomeMessageScreen(onFinish = onAcknowledge, driveContent = driveContent)
    }
}

private enum class WelcomePage { INTRODUCTION, ADVANCED, CONTACT, DRIVE }

/** A short, blocking information sequence, not an interactive tutorial.
 * Used both at startup and on explicit replay. No underlying app actions are composed.
 */
@Composable
fun WelcomeMessageScreen(onFinish: suspend () -> Unit,
    driveContent: (@Composable (onFinish: () -> Unit, saving: Boolean) -> Unit)? = null,
) {
    var page by rememberSaveable { mutableStateOf(WelcomePage.INTRODUCTION) }
    var saving by remember { mutableStateOf(false) }
    var writeFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler { /* Require an explicit final decision; Android Home remains available. */ }

    fun finish() {
        if (saving) return
        saving = true
        writeFailed = false
        scope.launch {
            try {
                onFinish()
                // The caller removes the page after the committed acknowledgment
                // (startup) or after the local replay state changes (Home).
            } catch (_: IOException) {
                writeFailed = true
                saving = false
            }
        }
    }

    val colors = RatingListTokens.colors
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp)
        .testTag(when (page) {
            WelcomePage.INTRODUCTION -> "welcomeIntroduction"
            WelcomePage.ADVANCED -> "welcomeAdvanced"
            WelcomePage.CONTACT -> "welcomeContact"
            WelcomePage.DRIVE -> "welcomeDrive"
        }),
        contentAlignment = Alignment.Center) {
        key(page) {
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Text(
                    stringResource(when (page) {
                        WelcomePage.INTRODUCTION -> R.string.welcome_title
                        WelcomePage.ADVANCED -> R.string.welcome_advanced_title
                        WelcomePage.CONTACT -> R.string.contact_title
                        WelcomePage.DRIVE -> R.string.cloud_title
                    }),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val paragraphs = when (page) {
                        WelcomePage.INTRODUCTION -> listOf(R.string.welcome_purpose, R.string.welcome_categories,
                            R.string.welcome_category_list, R.string.welcome_sort_search, R.string.welcome_features)
                        WelcomePage.ADVANCED -> listOf(R.string.welcome_gesture_reorder, R.string.welcome_gesture_delete,
                            R.string.welcome_gesture_swipe, R.string.welcome_gesture_quick_edit)
                        WelcomePage.CONTACT -> listOf(R.string.contact_message, R.string.contact_email)
                        WelcomePage.DRIVE -> listOf(R.string.welcome_drive_save, R.string.welcome_drive_sync)
                    }
                    for (paragraph in paragraphs) {
                        Text(stringResource(paragraph), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (writeFailed) {
                    Text(stringResource(R.string.settings_write_error), color = colors.duplicate,
                        textAlign = TextAlign.Center)
                }
                if (page == WelcomePage.DRIVE && driveContent != null) {
                    // The production slot owns authorization and recovery. No Home content
                    // is composed until the explicit decision is persisted.
                    driveContent(::finish, saving)
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (page == WelcomePage.INTRODUCTION) RatingListButton(
                            label = stringResource(R.string.welcome_advanced_action),
                            onClick = { page = WelcomePage.ADVANCED }, enabled = !saving,
                            modifier = Modifier.weight(1f).testTag("welcomeOpenAdvanced"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        )
                        RatingListButton(
                            label = stringResource(if (page == WelcomePage.DRIVE) R.string.welcome_done else R.string.welcome_next),
                            onClick = {
                                when (page) {
                                    WelcomePage.INTRODUCTION, WelcomePage.ADVANCED -> page = WelcomePage.CONTACT
                                    WelcomePage.CONTACT -> page = WelcomePage.DRIVE
                                    WelcomePage.DRIVE -> finish()
                                }
                            }, enabled = !saving, primary = true,
                            modifier = Modifier.weight(1f).testTag(if (page == WelcomePage.DRIVE) "welcomeDone" else "welcomeNext"),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

/** First-launch choice, shared with the existing Drive controls. */
@Composable
internal fun WelcomeDriveDecision(onLater: () -> Unit, onConnect: () -> Unit,
    enabled: Boolean, connectEnabled: Boolean = enabled) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RatingListButton(stringResource(R.string.welcome_maybe_later), onLater,
            Modifier.weight(1f).testTag("welcomeMaybeLater"), enabled = enabled,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp))
        RatingListButton(stringResource(R.string.welcome_connect_drive), onConnect,
            Modifier.weight(1.4f).testTag("welcomeConnectDrive"), primary = true,
            enabled = enabled && connectEnabled,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp))
    }
}
