package com.valenting.ratinglist.ui.screens.onboarding

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.LocalAppSettings
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.screens.home.HomeCollection
import com.valenting.ratinglist.ui.screens.home.HomeScreen
import com.valenting.ratinglist.ui.theme.RatingListTheme
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WelcomeMessageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun firstLaunchInFrenchRequiresWelcomeAfterLanguageAndTheme() {
        var settings by mutableStateOf(LocalAppSettings.fromStored(null, null, null))
        var acknowledgments = 0
        compose.setContent {
            RatingListTheme(darkTheme = settings.preferences.darkTheme ?: false) {
                FirstLaunchLanguageHost(settings,
                    onSelectLanguage = { settings = LocalAppSettings.fromStored(it.tag, null, null) },
                    onSelectTheme = { settings = LocalAppSettings.fromStored(settings.preferences.language.tag, it, null) },
                ) { prefs ->
                    RatingListLanguage(prefs.language) {
                        WelcomeMessageHost(settings.welcomeAcknowledged, onAcknowledge = {
                            acknowledgments++
                            settings = settings.copy(welcomeAcknowledged = true)
                        }) { HomeScreen(true, {}, {}) }
                    }
                }
            }
        }
        compose.onNodeWithText("Français").performClick()
        compose.onNodeWithText("Mode sombre").performClick()
        compose.onNodeWithText("Rating List").assertIsDisplayed()
        compose.onNodeWithContentDescription("Menu principal").assertDoesNotExist()
        compose.onNodeWithText("+ Collection").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("welcomeIntroduction").assertIsDisplayed()
        compose.onNodeWithText("Options avancées").performScrollTo().performClick()
        compose.onNodeWithText("Interactions avancées").assertIsDisplayed()
        compose.onNodeWithContentDescription("Menu principal").assertDoesNotExist()
        compose.onNodeWithText("Terminé").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Menu principal").assertIsEnabled()
        compose.onNodeWithTag("welcomeAdvanced").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, acknowledgments) }
    }

    @Test fun doneSkipsOptionalAdvancedPageButWaitsForPersistedAcknowledgment() {
        var acknowledged by mutableStateOf<Boolean?>(false)
        var writes = 0
        compose.setContent {
            RatingListTheme(false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    WelcomeMessageHost(acknowledged, onAcknowledge = { writes++ }) { Text("Normal content") }
                }
            }
        }
        compose.onNodeWithText("Rating List").assertIsDisplayed()
        compose.onNodeWithText("Advanced options").assertIsDisplayed()
        compose.onNodeWithTag("welcomeDone").performScrollTo().performClick()
        compose.onNodeWithTag("welcomeDone").assertIsNotEnabled()
        compose.onNodeWithTag("welcomeOpenAdvanced").assertIsNotEnabled()
        compose.onNodeWithText("Normal content").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, writes); acknowledged = true }
        compose.onNodeWithText("Normal content").assertIsDisplayed()
        compose.onNodeWithTag("welcomeIntroduction").assertDoesNotExist()
        compose.onNodeWithTag("welcomeAdvanced").assertDoesNotExist()
    }

    @Test fun completedWelcomeDoesNotReappearAfterTemporaryReadError() {
        var acknowledged by mutableStateOf<Boolean?>(true)
        var entries = 0
        compose.setContent {
            RatingListTheme(false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    WelcomeMessageHost(acknowledged, onAcknowledge = { error("Unexpected acknowledgment") }) {
                        val entry = remember { ++entries }
                        Text("Content $entry")
                    }
                }
            }
        }
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.runOnIdle { acknowledged = null }
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.runOnIdle { acknowledged = true }
        compose.onNodeWithText("Content 1").assertIsDisplayed()
        compose.onNodeWithTag("welcomeIntroduction").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, entries) }
    }

    @Test fun unreadableSettingsAndFailedWritesNeverBypassWelcome() {
        var acknowledged by mutableStateOf<Boolean?>(null)
        var writes = 0
        compose.setContent {
            RatingListTheme(false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    WelcomeMessageHost(acknowledged, onAcknowledge = {
                        if (++writes == 1) throw IOException("Simulated write failure")
                        acknowledged = true
                    }) { Text("Normal content") }
                }
            }
        }
        compose.onNodeWithText("Could not load preferences. Retrying…").assertIsDisplayed()
        compose.onNodeWithTag("welcomeIntroduction").assertDoesNotExist()
        compose.onNodeWithText("Normal content").assertDoesNotExist()
        compose.runOnIdle { acknowledged = false }
        compose.onNodeWithTag("welcomeDone").performScrollTo().performClick()
        compose.onNodeWithText("Could not save your preference. Please try again.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Normal content").assertDoesNotExist()
        compose.onNodeWithTag("welcomeDone").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Normal content").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, writes) }
    }

    @Test fun homeReplaysBothPagesWithoutExposingUnderlyingControls() {
        var opened = 0
        compose.setContent {
            RatingListTheme(false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, collections = listOf(HomeCollection("one", "My collection", 3)),
                        onOpenCollection = { opened++ }, onAddCollection = {}, onReminders = {},
                        onReorderCollections = { _, _ -> })
                }
            }
        }
        repeat(2) { replay ->
            compose.onNodeWithContentDescription("Home menu").performClick()
            compose.onNodeWithText("Introduction").performScrollTo().performClick()
            compose.onNodeWithTag("welcomeIntroduction").assertIsDisplayed()
            compose.onNodeWithContentDescription("Home menu").assertDoesNotExist()
            compose.onNodeWithContentDescription("Reminders").assertDoesNotExist()
            compose.onNodeWithText("+ Collection").assertDoesNotExist()
            compose.onNodeWithText("My collection").assertDoesNotExist()
            if (replay == 0) {
                compose.onNodeWithTag("welcomeOpenAdvanced").performScrollTo().performClick()
                compose.onNodeWithTag("welcomeAdvanced").assertIsDisplayed()
                for (text in listOf(
                    "Press and hold a collection on Home to reorder your collections.",
                    "Press and hold a card preview to select cards for deletion.",
                    "Swipe left or right in Card View to browse cards.",
                    "Double-tap a field in Card View to edit it directly.",
                )) compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
                compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithTag("welcomeAdvanced").assertIsDisplayed()
            }
            compose.onNodeWithTag("welcomeDone").performScrollTo().performClick()
            compose.onNodeWithText("+ Collection").assertIsEnabled()
            compose.onNodeWithContentDescription("Home menu").assertIsEnabled()
            compose.onNodeWithText("My collection").assertIsDisplayed()
        }
        compose.onNodeWithText("My collection").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }
}
