package com.valenting.ratinglist.ui.screens.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.data.preferences.LocalAppSettings
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import java.io.IOException
import kotlinx.coroutines.launch

/** Do not enter normal navigation until both explicit startup choices have been saved. */
@Composable
fun FirstLaunchLanguageHost(
    settings: LocalAppSettings?,
    onSelectLanguage: suspend (AppLanguage) -> Unit,
    onSelectTheme: suspend (Boolean) -> Unit,
    content: @Composable (AppPreferences) -> Unit,
) {
    // A transient read error after startup must not dispose an open editor/navigation session.
    var previouslyComplete by rememberSaveable { mutableStateOf(false) }
    var chosenLanguage by rememberSaveable { mutableStateOf<AppLanguage?>(null) }
    val selected = settings?.languageSelected
    val themeSelected = settings?.themeSelected
    SideEffect {
        if (selected == true && settings != null) chosenLanguage = settings.preferences.language
        if (selected == true && themeSelected == true) previouslyComplete = true
    }
    when {
        settings == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        (selected == true && themeSelected == true) || previouslyComplete -> content(settings.preferences)
        selected == true || (selected == null && chosenLanguage != null) -> RatingListLanguage(
            if (selected == true) settings.preferences.language else requireNotNull(chosenLanguage)) {
            ThemeSelectionScreen(settings.preferences.readFailed, onSelectTheme)
        }
        else -> LanguageSelectionScreen(readFailed = settings.preferences.readFailed, onSelectLanguage = onSelectLanguage)
    }
}

@Composable
private fun LanguageSelectionScreen(
    readFailed: Boolean,
    onSelectLanguage: suspend (AppLanguage) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var writeFailed by remember { mutableStateOf(false) }
    fun select(language: AppLanguage) {
        if (saving || readFailed) return
        saving = true
        writeFailed = false
        scope.launch {
            try {
                onSelectLanguage(language)
                // Keep both buttons disabled until the saved preference is observed by the host.
            } catch (_: IOException) {
                writeFailed = true
                saving = false
            }
        }
    }
    Box(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 360.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BilingualText(R.string.choose_language, heading = true)
            RatingListButton(
                label = stringResource(R.string.language_english),
                onClick = { select(AppLanguage.ENGLISH) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !saving && !readFailed,
            )
            RatingListButton(
                label = stringResource(R.string.language_french),
                onClick = { select(AppLanguage.FRENCH) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !saving && !readFailed,
            )
            if (readFailed || writeFailed) {
                BilingualText(if (readFailed) R.string.settings_read_error else R.string.settings_write_error)
            }
        }
    }
}

@Composable
private fun BilingualText(@androidx.annotation.StringRes resource: Int, heading: Boolean = false) {
    val style = if (heading) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        RatingListLanguage(AppLanguage.ENGLISH) {
            Text(stringResource(resource), textAlign = TextAlign.Center, style = style)
        }
        RatingListLanguage(AppLanguage.FRENCH) {
            Text(stringResource(resource), textAlign = TextAlign.Center, style = style)
        }
    }
}


@Composable
private fun ThemeSelectionScreen(readFailed: Boolean, onSelectTheme: suspend (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var writeFailed by remember { mutableStateOf(false) }
    fun select(dark: Boolean) {
        if (saving || readFailed) return
        saving = true
        writeFailed = false
        scope.launch {
            try { onSelectTheme(dark) }
            catch (_: IOException) { writeFailed = true; saving = false }
        }
    }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.choose_theme), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
            RatingListButton(stringResource(R.string.light_mode), { select(false) }, Modifier.fillMaxWidth(),
                enabled = !saving && !readFailed, leadingIcon = R.drawable.ic_light_mode)
            RatingListButton(stringResource(R.string.dark_mode), { select(true) }, Modifier.fillMaxWidth(),
                enabled = !saving && !readFailed, leadingIcon = R.drawable.ic_dark_mode)
            if (readFailed || writeFailed) Text(stringResource(if (readFailed) R.string.settings_read_error else R.string.settings_write_error),
                textAlign = TextAlign.Center)
        }
    }
}
