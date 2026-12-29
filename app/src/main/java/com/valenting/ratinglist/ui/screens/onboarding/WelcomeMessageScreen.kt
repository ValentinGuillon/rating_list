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
        WelcomeMessageScreen(onFinish = onAcknowledge)
    }
}

/** A short, blocking information screen, not an interactive tutorial.
 * Used both at startup and on explicit replay. No underlying app actions are composed.
 */
@Composable
fun WelcomeMessageScreen(onFinish: suspend () -> Unit) {
    var advanced by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var writeFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler { /* The only exit is Done; Android Home remains available. */ }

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
        .testTag(if (advanced) "welcomeAdvanced" else "welcomeIntroduction"),
        contentAlignment = Alignment.Center) {
        key(advanced) {
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Text(
                    stringResource(if (advanced) R.string.welcome_advanced_title else R.string.welcome_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val paragraphs = if (advanced) listOf(
                        R.string.welcome_gesture_reorder,
                        R.string.welcome_gesture_delete,
                        R.string.welcome_gesture_swipe,
                        R.string.welcome_gesture_quick_edit,
                    ) else listOf(R.string.welcome_purpose, R.string.welcome_features)
                    for (paragraph in paragraphs) {
                        Text(stringResource(paragraph), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (writeFailed) {
                    Text(stringResource(R.string.settings_write_error), color = colors.duplicate,
                        textAlign = TextAlign.Center)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (!advanced) RatingListButton(
                        label = stringResource(R.string.welcome_advanced_action),
                        onClick = { advanced = true }, enabled = !saving,
                        modifier = Modifier.weight(1f).testTag("welcomeOpenAdvanced"),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    )
                    RatingListButton(
                        label = stringResource(R.string.welcome_done),
                        onClick = ::finish, enabled = !saving, primary = true,
                        modifier = Modifier.weight(1f).testTag("welcomeDone"),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}
