package com.valenting.ratinglist.ui.screens.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun menuTogglesLanguageAndThemeIndependently() {
        compose.setContent {
            var dark by remember { mutableStateOf(false) }
            var language by remember { mutableStateOf(AppLanguage.ENGLISH) }
            var use24 by remember { mutableStateOf(true) }
            RatingListTheme(darkTheme = dark) {
                RatingListLanguage(language, use24) {
                    HomeScreen(
                        darkTheme = dark,
                        onToggleTheme = { dark = !dark },
                        onToggleLanguage = { language = language.other() },
                        onToggleTimeFormat = { use24 = !use24 },
                        collections = listOf(HomeCollection("1", "Steins;Gate", 2)),
                    )
                }
            }
        }
        compose.onNodeWithText("Rating List").assertDoesNotExist()
        compose.onNodeWithText("Rating List (debug)").assertDoesNotExist()
        compose.onNodeWithText("Archives").assertDoesNotExist()
        compose.onNodeWithText("2 cards").assertExists()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Time: 24h").performClick()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Time: 12h").assertExists()
        compose.onNodeWithText("Dark mode").performClick()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Light mode").assertExists()
        compose.onNodeWithText("EN / FR").performClick()
        compose.onNodeWithText("Steins;Gate").assertExists()
        compose.onNodeWithText("2 fiches").assertExists()
        compose.onNodeWithText("Rating List").assertDoesNotExist()
        compose.onNodeWithText("Rating List (debug)").assertDoesNotExist()
        compose.onNodeWithContentDescription("Menu principal").performClick()
        compose.onNodeWithText("Mode clair").assertExists()
        compose.onNodeWithText("Heure : 12 h").assertExists()
        compose.onNodeWithText("Importer / Exporter").performClick()
        compose.onNodeWithText("Importer le profil").assertIsNotEnabled()
        compose.onNodeWithText("Exporter le profil").assertIsNotEnabled()
    }
}
