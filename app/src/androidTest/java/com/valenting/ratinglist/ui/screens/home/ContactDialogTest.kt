package com.valenting.ratinglist.ui.screens.home

import android.content.Intent
import android.content.ClipboardManager
import android.view.ViewConfiguration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactDialogTest {
    @get:Rule val compose = createComposeRule()
    private val address = "support+test@example.com"

    @Test fun homeMenuOpensAndClosesContactInBothLanguages() {
        var language by mutableStateOf(AppLanguage.ENGLISH)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(language) {
                    HomeScreen(false, {}, { language = language.other() })
                }
            }
        }
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithText("Contact").assertExists()
        compose.onNodeWithText("ratinglist.app@gmail.com").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Contact").assertDoesNotExist()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("EN / FR").performClick()
        compose.onNodeWithContentDescription("Menu principal").performClick()
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithText("ratinglist.app@gmail.com").assertExists()
        compose.onNodeWithText("Fermer").performClick()
        compose.onNodeWithText("Contact").assertDoesNotExist()
    }

    @Test fun addressIsClickableAndOpeningFailureCanBeRetried() {
        val opened = mutableListOf<String>()
        var succeeds = false
        var visible by mutableStateOf(true)
        compose.setContent {
            RatingListTheme(darkTheme = true) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    if (visible) ContactDialog(onDismiss = { visible = false }, emailAddress = address,
                        onOpenEmail = { opened += it; succeeds })
                }
            }
        }
        compose.onNodeWithText("Would you like to suggest a feature, request a change, or report a bug? Feel free to contact me at:").assertExists()
        compose.onNodeWithText(address).assertIsEnabled().performClick()
        compose.onNodeWithText("No email application could be opened.").assertExists()
        compose.runOnIdle { assertEquals(listOf(address), opened); succeeds = true }
        compose.onNodeWithText(address).performClick()
        compose.onNodeWithText("No email application could be opened.").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(address, address), opened) }
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText(address).assertDoesNotExist()
    }

    @Test fun holdingContactAddressCopiesItWithoutOpeningEmail() {
        val opened = mutableListOf<String>()
        val clipboard = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java))
        compose.setContent {
            RatingListTheme(darkTheme = true) {
                RatingListLanguage(AppLanguage.FRENCH) {
                    ContactDialog(onDismiss = {}, emailAddress = address,
                        onOpenEmail = { opened += it; true })
                }
            }
        }
        val link = compose.onNodeWithText(address)
        link.performTouchInput { longClick(durationMillis = ViewConfiguration.getLongPressTimeout().toLong() + 150) }
        compose.runOnIdle {
            assertEquals(address, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(opened.isEmpty())
        }
        link.performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(address), opened) }
    }

    @Test fun frenchWordingAndMissingAddressAreLocalized() {
        var configured by mutableStateOf(true)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.FRENCH) {
                    ContactDialog(onDismiss = {}, emailAddress = if (configured) address else "",
                        onOpenEmail = { error("No email should be launched by this test") })
                }
            }
        }
        compose.onNodeWithText("Vous souhaitez proposer une fonctionnalité, suggérer une modification ou signaler un bug ? N'hésitez pas à me contacter à l'adresse suivante :").assertExists()
        compose.onNodeWithText(address).assertExists()
        compose.runOnIdle { configured = false }
        compose.onNodeWithText(address).assertDoesNotExist()
        compose.onNodeWithText("L'adresse e-mail de contact n'a pas encore été configurée.").assertExists()
        compose.onNodeWithText("Fermer").assertIsEnabled()
    }

    @Test fun emailIntentContainsOnlyThePublicRecipient() {
        val intent = requireNotNull(contactEmailIntent(" $address "))
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        assertEquals("mailto", intent.data?.scheme)
        assertEquals(address, intent.data?.schemeSpecificPart)
        assertNull(intent.extras)
        assertNull(intent.component)
        assertNull(contactEmailIntent(""))
        assertNull(contactEmailIntent("not-an-address"))
        assertNull(contactEmailIntent("support@example.com?body=private"))
        assertNull(contactEmailIntent("support@example.com,other@example.com"))
    }
}
