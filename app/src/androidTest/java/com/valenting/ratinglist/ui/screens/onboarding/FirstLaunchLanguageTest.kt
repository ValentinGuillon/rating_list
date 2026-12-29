package com.valenting.ratinglist.ui.screens.onboarding

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.LocalAppSettings
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FirstLaunchLanguageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun firstLaunchShowsBothLanguagesThenThemeInSelectedLanguage() {
        var settings by mutableStateOf(LocalAppSettings.fromStored(null, null, null))
        var languageWrites = 0
        var themeWrites = 0
        compose.setContent {
            RatingListTheme(darkTheme = settings.preferences.darkTheme ?: false) {
                FirstLaunchLanguageHost(settings, onSelectLanguage = {
                    languageWrites++
                    settings = LocalAppSettings.fromStored(it.tag, null, null)
                }, onSelectTheme = {
                    themeWrites++
                    settings = LocalAppSettings.fromStored(settings.preferences.language.tag, it, null)
                }) { prefs ->
                    RatingListLanguage(prefs.language) { Text(stringResource(R.string.home_empty)) }
                }
            }
        }
        compose.onNodeWithText("Choose your language").assertIsDisplayed()
        compose.onNodeWithText("Choisissez votre langue").assertIsDisplayed()
        compose.onNodeWithText("Français").assertIsEnabled().performClick()
        compose.onNodeWithText("Choisissez votre thème").assertIsDisplayed()
        compose.onNodeWithText("Aucune collection pour le moment.").assertDoesNotExist()
        compose.onNodeWithText("Mode sombre").assertIsEnabled().performClick()
        compose.onNodeWithText("Aucune collection pour le moment.").assertIsDisplayed()
        compose.onNodeWithText("Choisissez votre thème").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, languageWrites); assertEquals(1, themeWrites)
            assertEquals(AppLanguage.FRENCH, settings.preferences.language)
            assertEquals(true, settings.preferences.darkTheme)
        }
    }

    @Test fun existingThemeChoiceIsPreservedWhenLanguageIsSelected() {
        var settings by mutableStateOf(LocalAppSettings.fromStored(null, true, true))
        compose.setContent {
            RatingListTheme(darkTheme = true) {
                FirstLaunchLanguageHost(settings, onSelectLanguage = {
                    settings = LocalAppSettings.fromStored(it.tag, true, true)
                }, onSelectTheme = { error("Unexpected theme write") }) { prefs ->
                    RatingListLanguage(prefs.language) { Text(stringResource(R.string.home_empty)) }
                }
            }
        }
        compose.onNodeWithText("English").performClick()
        compose.onNodeWithText("No collections yet.").assertIsDisplayed()
        compose.onNodeWithText("Choose your color theme").assertDoesNotExist()
        compose.runOnIdle { assertEquals(true, settings.languageSelected); assertEquals(true, settings.themeSelected) }
    }

    @Test fun existingSelectionsSkipChoosersAndReadFailureDoesNotDisposeContent() {
        var settings by mutableStateOf(LocalAppSettings.fromStored("fr", null, null, themeChosen = true))
        var compositions = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                FirstLaunchLanguageHost(settings, onSelectLanguage = { error("Unexpected language write") },
                    onSelectTheme = { error("Unexpected theme write") }) { prefs ->
                    val entry = remember { ++compositions }
                    RatingListLanguage(prefs.language) { Text("Content $entry") }
                }
            }
        }
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.onNodeWithText("Choose your language").assertDoesNotExist()
        compose.runOnIdle { settings = LocalAppSettings.readFailure() }
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.onNodeWithText("English").assertDoesNotExist()
        compose.runOnIdle { settings = LocalAppSettings.fromStored("fr", null, null, themeChosen = true) }
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, compositions) }
    }

    @Test fun unreadableSettingsNeverImplyFirstLaunchAndFailedWritesAllowRetry() {
        var settings by mutableStateOf(LocalAppSettings.readFailure())
        var languageWrites = 0
        var themeWrites = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                FirstLaunchLanguageHost(settings, onSelectLanguage = {
                    languageWrites++
                    if (languageWrites == 1) throw IOException("Simulated write failure")
                    settings = LocalAppSettings.fromStored(it.tag, null, null)
                }, onSelectTheme = {
                    themeWrites++
                    if (themeWrites == 1) throw IOException("Simulated theme write failure")
                    settings = LocalAppSettings.fromStored("en", it, null)
                }) { Text("Home content") }
            }
        }
        compose.onNodeWithText("Could not load preferences. Retrying…").assertIsDisplayed()
        compose.onNodeWithText("English").assertIsNotEnabled()
        compose.onNodeWithText("Français").assertIsNotEnabled()
        compose.onNodeWithText("Home content").assertDoesNotExist()
        compose.runOnIdle { settings = LocalAppSettings.fromStored(null, null, null) }
        compose.onNodeWithText("English").performClick()
        compose.onNodeWithText("Could not save your preference. Please try again.").assertIsDisplayed()
        compose.onNodeWithText("English").performClick()
        compose.onNodeWithText("Choose your color theme").assertIsDisplayed()
        compose.runOnIdle { settings = LocalAppSettings.readFailure() }
        compose.onNodeWithText("Light mode").assertIsNotEnabled()
        compose.onNodeWithText("English").assertDoesNotExist()
        compose.runOnIdle { settings = LocalAppSettings.fromStored("en", null, null) }
        compose.onNodeWithText("Light mode").performClick()
        compose.onNodeWithText("Could not save your preference. Please try again.").assertIsDisplayed()
        compose.onNodeWithText("Home content").assertDoesNotExist()
        compose.onNodeWithText("Light mode").performClick()
        compose.onNodeWithText("Home content").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, languageWrites); assertEquals(2, themeWrites) }
    }
}
