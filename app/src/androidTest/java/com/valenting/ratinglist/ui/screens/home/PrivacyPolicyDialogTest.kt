package com.valenting.ratinglist.ui.screens.home

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.view.ViewConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivacyPolicyDialogTest {
    @get:Rule val compose = createComposeRule()
    private val url = "https://valentinguillon.github.io/rating_list/privacy.html"

    @Test fun publicPolicyIsAvailableWithoutDriveInBothLanguages() {
        var language by mutableStateOf(AppLanguage.ENGLISH)
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(language) {
                    CompositionLocalProvider(LocalUriHandler provides handler) {
                        HomeScreen(false, {}, { language = language.other() })
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Privacy policy").performClick()
        compose.onNodeWithText("Privacy policy").assertIsDisplayed()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        compose.onNodeWithText("Read the privacy policy").performClick()
        compose.runOnIdle { assertEquals(listOf(url), opened) }
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Privacy policy").assertDoesNotExist()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("EN / FR").performClick()
        compose.onNodeWithContentDescription("Menu principal").performClick()
        compose.onNodeWithText("Politique de confidentialité").performClick()
        compose.onNodeWithText("Lire la politique de confidentialité").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(url, url), opened) }
        compose.onNodeWithText("Fermer").performClick()
        compose.onNodeWithText("Politique de confidentialité").assertDoesNotExist()
    }

    @Test fun policyLinkHoldCopiesAndFailedOpenCanBeRetried() {
        val opened = mutableListOf<String>()
        var fail = true
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
                if (fail) throw ActivityNotFoundException()
            }
        }
        val clipboard = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java))
        compose.setContent {
            RatingListTheme(darkTheme = true) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CompositionLocalProvider(LocalUriHandler provides handler) {
                        PrivacyPolicyDialog(onDismiss = {})
                    }
                }
            }
        }
        val link = compose.onNodeWithText("Read the privacy policy")
        val message = compose.onNodeWithText("Unable to open the privacy policy. Please try again.")
        link.performTouchInput { longClick(durationMillis = ViewConfiguration.getLongPressTimeout().toLong() + 150) }
        compose.runOnIdle {
            assertEquals(url, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(opened.isEmpty())
        }
        link.performTouchInput { click() }
        message.assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(url), opened); fail = false }
        link.performClick()
        message.assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(url, url), opened) }
    }
}
