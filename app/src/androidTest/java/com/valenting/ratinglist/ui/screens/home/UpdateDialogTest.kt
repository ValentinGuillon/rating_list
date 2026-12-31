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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class UpdateDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun homeUpdateIsLocalizedAndOpensOnlyTheOfficialReleasesOnRequest() {
        var language by mutableStateOf(AppLanguage.ENGLISH)
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(language) {
                    CompositionLocalProvider(LocalUriHandler provides handler) {
                        HomeScreen(false, {}, { language = language.other() },
                            onReminders = {}, onEnableHiddenMode = { error("Unexpected shortcut activation") })
                    }
                }
            }
        }
        compose.onNodeWithTag("homeHiddenModeTarget").assertExists()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Update").performClick()
        compose.onNodeWithText("Update").assertIsDisplayed()
        compose.onNodeWithText("Rating List does not update automatically.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Do not uninstall Rating List first.", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("homeHiddenModeTarget").assertDoesNotExist()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        compose.onNodeWithText("Latest release on GitHub").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("https://github.com/ValentinGuillon/rating_list/releases/latest"), opened) }
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Update").assertDoesNotExist()
        compose.onNodeWithTag("homeHiddenModeTarget").assertExists()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("EN / FR").performClick()
        compose.onNodeWithContentDescription("Menu principal").performClick()
        compose.onNodeWithText("Mise à jour").performClick()
        compose.onNodeWithText("Rating List ne se met pas à jour automatiquement.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Ne désinstallez pas Rating List au préalable.", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Dernière version sur GitHub").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(List(2) { "https://github.com/ValentinGuillon/rating_list/releases/latest" }, opened) }
        compose.onNodeWithText("Fermer").performClick()
        compose.onNodeWithText("Mise à jour").assertDoesNotExist()
    }

    @Test fun holdingReleaseLinkCopiesItWithoutOpeningAndNextTapStillOpens() {
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }
        val clipboard = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java))
        val url = "https://github.com/ValentinGuillon/rating_list/releases/latest"
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CompositionLocalProvider(LocalUriHandler provides handler) {
                        UpdateDialog(onDismiss = {})
                    }
                }
            }
        }
        val link = compose.onNodeWithText("Latest release on GitHub").performScrollTo()
        val copied = AtomicBoolean(false)
        val listener = ClipboardManager.OnPrimaryClipChangedListener { copied.set(true) }
        compose.runOnIdle { clipboard.addPrimaryClipChangedListener(listener) }
        try {
            link.performTouchInput { down(center) }
            try {
                // The clipboard must change before the finger is released.
                compose.waitUntil(timeoutMillis = ViewConfiguration.getLongPressTimeout().toLong() + 5_000) { copied.get() }
                compose.runOnIdle {
                    assertEquals(url, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                    assertTrue(opened.isEmpty())
                }
            } finally { link.performTouchInput { up() } }
            compose.runOnIdle { assertTrue(opened.isEmpty()) }
        } finally { compose.runOnIdle { clipboard.removePrimaryClipChangedListener(listener) } }
        link.assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(url), opened) }
    }

    @Test fun linkLaunchFailureIsLocalizedAndCanBeRetried() {
        var failure: RuntimeException? = ActivityNotFoundException()
        var attempts = 0
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                assertEquals("https://github.com/ValentinGuillon/rating_list/releases/latest", uri)
                attempts++
                failure?.let { throw it }
            }
        }
        compose.setContent {
            RatingListTheme(darkTheme = true) {
                RatingListLanguage(AppLanguage.FRENCH) {
                    CompositionLocalProvider(LocalUriHandler provides handler) {
                        UpdateDialog(onDismiss = {})
                    }
                }
            }
        }
        val link = compose.onNodeWithText("Dernière version sur GitHub")
        val message = compose.onNodeWithText("Impossible d’ouvrir la page de publication GitHub. Veuillez réessayer.")
        compose.runOnIdle { assertEquals(0, attempts) }
        message.assertDoesNotExist()
        link.performScrollTo().performClick()
        message.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { failure = IllegalArgumentException(); assertEquals(1, attempts) }
        link.performScrollTo().performClick()
        message.assertExists()
        compose.runOnIdle { failure = SecurityException(); assertEquals(2, attempts) }
        link.performScrollTo().performClick()
        message.assertExists()
        compose.runOnIdle { failure = null; assertEquals(3, attempts) }
        link.performScrollTo().performClick()
        message.assertDoesNotExist()
        compose.runOnIdle { assertEquals(4, attempts) }
    }
}
