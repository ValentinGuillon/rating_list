package com.valenting.ratinglist.ui.screens.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.getBoundsInRoot
import org.junit.Assert.*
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

    @OptIn(ExperimentalTestApi::class)
    @Test fun firstHomeMenuHighlightUsesContrastingColorsInBothThemes() {
        var dark by mutableStateOf(false)
        compose.setContent {
            RatingListTheme(darkTheme = dark) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(dark, {}, {}, homeMenuRequired = true)
                }
            }
        }
        fun assertHighlight(background: Color, dots: Color) {
            val pixels = compose.onNodeWithTag("homeMenuHighlighted").captureToImage().toPixelMap()
            fun near(actual: Color, expected: Color): Boolean =
                kotlin.math.abs(actual.red - expected.red) < 0.025f &&
                    kotlin.math.abs(actual.green - expected.green) < 0.025f &&
                    kotlin.math.abs(actual.blue - expected.blue) < 0.025f
            // Sample solid interior of the circle and the center of the middle dot.
            assertTrue("Highlight background", near(pixels[pixels.width / 4, pixels.height / 2], background))
            assertTrue("Highlight dots", near(pixels[pixels.width / 2, pixels.height / 2], dots))
        }
        assertHighlight(Color(0xFF3D2B13), Color(0xFFFFF0C2))
        compose.runOnIdle { dark = true }
        assertHighlight(Color(0xFFFFCB05), Color(0xFF382700))
    }

    @Test fun firstHomeMenuHighlightDisablesOtherActionsAndUnlocksOnlyOnce() {
        var required by mutableStateOf(true)
        var acknowledgments = 0
        var opened = 0
        var added = 0
        var archived = 0
        var reminders = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, collections = listOf(HomeCollection("a", "First", 1)),
                        hasArchives = true, onOpenCollection = { opened++ }, onAddCollection = { added++ },
                        onArchives = { archived++ }, onReminders = { reminders++ },
                        onReorderCollections = { _, _ -> error("Unexpected reorder save") },
                        sharedProfile = true, syncConflict = true,
                        homeMenuRequired = required, onAcknowledgeHomeMenu = {
                            acknowledgments++
                            required = false
                        })
                }
            }
        }
        val menu = compose.onNodeWithContentDescription("Home menu")
        val highlighted = compose.onNodeWithTag("homeMenuHighlighted")
        val tile = compose.onNodeWithTag("homeCollectionTile-a")
        val add = compose.onNodeWithText("+ Collection")
        val archives = compose.onNodeWithText("Archives")
        val bell = compose.onNodeWithContentDescription("Reminders")
        val warning = compose.onNodeWithContentDescription("Review conflicts")
        highlighted.assertIsDisplayed().assertIsEnabled()
        for (node in listOf(add, archives, bell, warning)) {
            node.assertIsDisplayed().assertIsNotEnabled()
            node.performTouchInput { click() }
        }
        tile.assertIsNotEnabled().assertHasNoClickAction()
        tile.performTouchInput { click(); longClick() }
        compose.onNodeWithContentDescription("Return").assertDoesNotExist()
        compose.onNodeWithText("Import / Export").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, acknowledgments)
            assertEquals(listOf(0, 0, 0, 0), listOf(opened, added, archived, reminders))
        }
        menu.performClick()
        compose.onNodeWithText("Introduction").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, acknowledgments) }
        // Dismiss by selecting Contact: the first click must open the real menu.
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithText("Close").performClick()
        highlighted.assertDoesNotExist()
        for (node in listOf(add, archives, bell, warning)) node.assertIsEnabled()
        tile.assertIsEnabled().performClick()
        add.performClick(); archives.performClick(); bell.performClick()
        compose.runOnIdle { assertEquals(listOf(1, 1, 1, 1), listOf(opened, added, archived, reminders)) }
        compose.onNodeWithText("First").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Return").performClick()
        menu.performClick()
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithText("Close").performClick()
        highlighted.assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, acknowledgments) }
    }

    @Test fun failedFirstMenuAcknowledgmentAllowsRetryWithoutUnlocking() {
        var required by mutableStateOf(true)
        var writes = 0
        compose.setContent {
            RatingListTheme(darkTheme = true) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(true, {}, {}, onAddCollection = {}, homeMenuRequired = required,
                        onAcknowledgeHomeMenu = {
                            if (++writes == 1) throw java.io.IOException("Simulated write failure")
                            required = false
                        })
                }
            }
        }
        val menu = compose.onNodeWithContentDescription("Home menu")
        val highlighted = compose.onNodeWithTag("homeMenuHighlighted")
        menu.performClick()
        compose.onNodeWithText("Could not save your preference. Please try again.").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        highlighted.assertIsEnabled()
        compose.onNodeWithText("+ Collection").assertIsNotEnabled()
        menu.performClick()
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithText("Close").performClick()
        highlighted.assertDoesNotExist()
        compose.onNodeWithText("+ Collection").assertIsEnabled()
        compose.runOnIdle { assertEquals(2, writes) }
    }

    @Test fun reminderBellHasItsOwnTopLeftAction() {
        var opened = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, onReminders = { opened++ })
                }
            }
        }
        val bell = compose.onNodeWithContentDescription("Reminders")
        val menu = compose.onNodeWithContentDescription("Home menu")
        assertTrue(bell.getBoundsInRoot().right < menu.getBoundsInRoot().left)
        bell.performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun homeBellReflectsActiveReminderStatus() {
        var active by mutableStateOf(false)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, onReminders = {}, hasActiveReminders = active)
                }
            }
        }
        val bell = compose.onNodeWithContentDescription("Reminders")
        bell.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "No active reminders"))
        compose.runOnIdle { active = true }
        bell.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Active reminders"))
        compose.runOnIdle { active = false }
        bell.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "No active reminders"))
    }

    @Test fun localBackupStatusNeverDisplaysAHomeWarning() {
        val clean = com.valenting.ratinglist.data.local.ProfileStateEntity(profileId = "profile", revision = 0,
            stateId = "empty", parentStateId = null)
        val dirty = clean.copy(revision = 1, stateId = "changed", parentStateId = "empty")
        var state by mutableStateOf(clean)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, onImport = {}, onExport = {}, backupState = state)
                }
            }
        }
        val warning = compose.onNodeWithContentDescription("Profile has changes not backed up")
        warning.assertDoesNotExist()
        compose.runOnIdle { state = dirty }
        warning.assertDoesNotExist()
        compose.onNodeWithContentDescription("Synchronization needs attention").assertDoesNotExist()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Import / Export").performClick()
        // The local export/import panel still reports the actual backup status.
        compose.onNodeWithText("Profile has changes not backed up").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
    }

    @Test fun connectedSyncProblemWarningOpensImportExportAndClears() {
        var problem by mutableStateOf(false)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, collections = listOf(HomeCollection("a", "First", 1)),
                        sharedProfile = true, syncProblem = problem, onImport = {}, onExport = {},
                        cloudSection = { _ -> androidx.compose.material3.Text("Shared status") },
                        onReorderCollections = { _, _ -> })
                }
            }
        }
        val warning = compose.onNodeWithContentDescription("Synchronization needs attention")
        warning.assertDoesNotExist()
        compose.runOnIdle { problem = true }
        warning.assertIsDisplayed().assertIsEnabled()
        val menu = compose.onNodeWithContentDescription("Home menu")
        assertTrue(warning.getBoundsInRoot().right.value <= menu.getBoundsInRoot().left.value + 1f)
        warning.performClick()
        compose.onNodeWithText("Shared status").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("First").performTouchInput { longClick() }
        warning.assertDoesNotExist()
        compose.onNodeWithContentDescription("Return").performClick()
        warning.assertIsDisplayed()
        compose.runOnIdle { problem = false }
        warning.assertDoesNotExist()
    }

    @Test fun sharedProfileDoesNotDemandAnAdditionalLocalBackup() {
        val dirty = com.valenting.ratinglist.data.local.ProfileStateEntity(profileId = "profile", revision = 1,
            stateId = "changed", parentStateId = "empty")
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, onImport = {}, onExport = {}, backupState = dirty,
                        sharedProfile = true, cloudSection = { _ -> androidx.compose.material3.Text("Shared status") })
                }
            }
        }
        compose.onNodeWithContentDescription("Profile has changes not backed up").assertDoesNotExist()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Import / Export").performClick()
        compose.onNodeWithText("Profile has changes not backed up").assertDoesNotExist()
        compose.onNodeWithText("Shared status").assertIsDisplayed()
    }

    @Test fun sharedConflictWarningUpdatesLiveOpensImportExportAndHidesDuringReorder() {
        val dirty = com.valenting.ratinglist.data.local.ProfileStateEntity(profileId = "profile", revision = 1,
            stateId = "changed", parentStateId = "empty")
        var conflict by mutableStateOf(false)
        var shared by mutableStateOf(true)
        var language by mutableStateOf(AppLanguage.ENGLISH)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(language) {
                    HomeScreen(false, {}, {}, collections = listOf(HomeCollection("a", "First", 1)),
                        onImport = {}, onExport = {}, onReminders = {}, backupState = dirty,
                        sharedProfile = shared, syncConflict = conflict,
                        cloudSection = { _ -> androidx.compose.material3.Text("Shared status") },
                        onReorderCollections = { _, _ -> })
                }
            }
        }
        val warning = compose.onNodeWithContentDescription("Review conflicts")
        val legacy = compose.onNodeWithContentDescription("Profile has changes not backed up")
        warning.assertDoesNotExist()
        legacy.assertDoesNotExist()
        compose.runOnIdle { conflict = true }
        warning.assertIsDisplayed().assertIsEnabled()
        legacy.assertDoesNotExist()
        val menu = compose.onNodeWithContentDescription("Home menu")
        assertTrue(warning.getBoundsInRoot().right.value <= menu.getBoundsInRoot().left.value + 1f)
        warning.performClick()
        compose.onNodeWithText("Import / Export").assertIsDisplayed()
        compose.onNodeWithText("Shared status").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("First").performTouchInput { longClick() }
        warning.assertDoesNotExist()
        compose.onNodeWithContentDescription("Return").performClick()
        warning.assertIsDisplayed()
        compose.runOnIdle { language = AppLanguage.FRENCH }
        warning.assertDoesNotExist()
        compose.onNodeWithContentDescription("Examiner les conflits").assertIsDisplayed()
        compose.runOnIdle { language = AppLanguage.ENGLISH; conflict = false }
        warning.assertDoesNotExist()
        legacy.assertDoesNotExist()
        compose.runOnIdle { conflict = false; shared = false }
        warning.assertDoesNotExist()
        legacy.assertDoesNotExist()
    }

    @Test fun collectionReorderStagesMovesAndHidesOrdinaryControls() {
        val initial = listOf(HomeCollection("a", "First", 1), HomeCollection("b", "Second", 2))
        var saved by mutableStateOf(initial)
        var writes = 0
        var opened = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, collections = saved, hasArchives = true,
                        onOpenCollection = { opened++ }, onAddCollection = {}, onArchives = {}, onReminders = {},
                        onReorderCollections = { original, ordered ->
                            assertEquals(saved.map { it.id }, original)
                            saved = ordered.map { id -> initial.single { it.id == id } }
                            writes++
                        })
                }
            }
        }
        compose.onNodeWithText("First").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Reminders").assertDoesNotExist()
        compose.onNodeWithContentDescription("Home menu").assertDoesNotExist()
        compose.onNodeWithText("+ Collection").assertDoesNotExist()
        compose.onNodeWithText("Archives").assertDoesNotExist()
        compose.onNodeWithText("Return").assertDoesNotExist()
        val returnArrow = compose.onNodeWithContentDescription("Return").assertIsDisplayed().assertIsEnabled()
        val confirm = compose.onNodeWithContentDescription("Confirm").assertIsDisplayed().assertIsEnabled()
        assertTrue(returnArrow.getBoundsInRoot().right < confirm.getBoundsInRoot().left)
        compose.onNodeWithTag("homeMoveUp-a").assertIsNotEnabled()
        compose.onNodeWithTag("homeMoveDown-b").assertIsNotEnabled()
        compose.onNodeWithTag("homeMoveUp-b").assertIsEnabled().performClick()
        assertTrue(compose.onNodeWithTag("homeCollection-b").getBoundsInRoot().top < compose.onNodeWithTag("homeCollection-a").getBoundsInRoot().top)
        compose.runOnIdle { assertEquals(0, writes); assertEquals(0, opened); assertEquals(initial, saved) }
        compose.onNodeWithContentDescription("Return").performClick()
        compose.onNodeWithText("Discard changes?").assertExists()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithContentDescription("Return").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithContentDescription("Reminders").assertExists()
        assertTrue(compose.onNodeWithTag("homeCollection-a").getBoundsInRoot().top < compose.onNodeWithTag("homeCollection-b").getBoundsInRoot().top)
        compose.onNodeWithText("Second").performTouchInput { longClick() }
        compose.onNodeWithTag("homeMoveUp-b").performClick()
        compose.onNodeWithContentDescription("Confirm").performClick()
        compose.waitUntil(5_000) { writes == 1 }
        compose.onNodeWithContentDescription("Home menu").assertExists()
        compose.runOnIdle { assertEquals(listOf("b", "a"), saved.map { it.id }); assertEquals(0, opened) }
        compose.onNodeWithText("Second").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun movedCollectionKeepsItsViewportPositionWhenScrollAllows() {
        val rows = (0 until 40).map { HomeCollection("$it", "Collection $it", it) }
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, collections = rows, onOpenCollection = {}, onReorderCollections = { _, _ -> })
                }
            }
        }
        val list = compose.onNodeWithTag("homeCollectionList")
        list.performScrollToIndex(19)
        compose.onNodeWithText("Collection 19").performTouchInput { longClick() }
        // Both directions have plenty of available scroll room, independently of screen height.
        list.performScrollToIndex(20)
        val row = compose.onNodeWithTag("homeCollection-20")
        row.assertIsDisplayed()
        val initial = row.getBoundsInRoot().top.value
        compose.onNodeWithTag("homeMoveUp-20").performClick()
        row.assertIsDisplayed()
        assertEquals(initial, row.getBoundsInRoot().top.value, 2f)
        assertTrue(row.getBoundsInRoot().top < compose.onNodeWithTag("homeCollection-19").getBoundsInRoot().top)
        compose.onNodeWithTag("homeMoveDown-20").performClick()
        row.assertIsDisplayed()
        assertEquals(initial, row.getBoundsInRoot().top.value, 2f)
        assertTrue(row.getBoundsInRoot().top < compose.onNodeWithTag("homeCollection-21").getBoundsInRoot().top)
        compose.onNodeWithContentDescription("Return").performClick()
        compose.onNodeWithContentDescription("Home menu").assertExists()
    }

    @Test fun collectionReorderPreservesMiddleRowPositionAndClampsAtTop() {
        val rows = (0 until 40).map { HomeCollection("$it", "Collection $it", it) }
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    HomeScreen(false, {}, {}, collections = rows, onOpenCollection = {}, onReorderCollections = { _, _ -> })
                }
            }
        }
        val list = compose.onNodeWithTag("homeCollectionList")
        compose.onNodeWithText("Collection 0").performTouchInput { longClick() }
        list.performScrollToIndex(19)
        val middle = compose.onNodeWithTag("homeCollection-20").assertIsDisplayed()
        val middleTop = middle.getBoundsInRoot().top.value
        compose.onNodeWithTag("homeMoveUp-20").performClick()
        middle.assertIsDisplayed()
        assertEquals(middleTop, middle.getBoundsInRoot().top.value, 2f)
        compose.onNodeWithTag("homeMoveDown-20").performClick()
        middle.assertIsDisplayed()
        assertEquals(middleTop, middle.getBoundsInRoot().top.value, 2f)

        list.performScrollToIndex(0)
        val first = compose.onNodeWithTag("homeCollection-0").assertIsDisplayed()
        val second = compose.onNodeWithTag("homeCollection-1").assertIsDisplayed()
        val firstTop = first.getBoundsInRoot().top.value
        assertTrue(second.getBoundsInRoot().top.value > firstTop)
        compose.onNodeWithTag("homeMoveUp-1").performClick()
        second.assertIsDisplayed()
        assertEquals(firstTop, second.getBoundsInRoot().top.value, 2f)
        compose.onNodeWithTag("homeMoveUp-1").assertIsNotEnabled()
        compose.onNodeWithTag("homeMoveDown-1").performClick()
        second.assertIsDisplayed()
        assertEquals(firstTop, second.getBoundsInRoot().top.value, 2f)
        list.performScrollToIndex(0)
        first.assertIsDisplayed()
        assertTrue(first.getBoundsInRoot().top.value < second.getBoundsInRoot().top.value)
        compose.onNodeWithContentDescription("Return").performClick()
        compose.onNodeWithContentDescription("Home menu").assertExists()
    }

    private fun assertHomeMenuOrder(vararg labels: String) {
        val tops = labels.map { label ->
            compose.onNodeWithText(label).assertIsDisplayed().getBoundsInRoot().top.value
        }
        assertTrue("Home menu items must be ordered from top to bottom: ${labels.toList()}",
            tops.zipWithNext().all { (above, below) -> above < below })
    }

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
        assertHomeMenuOrder("Dark mode", "EN / FR", "Time: 24h", "Introduction", "Contact", "Import / Export")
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
        assertHomeMenuOrder("Mode clair", "EN / FR", "Heure : 12 h", "Introduction", "Contact", "Importer / Exporter")
        compose.onNodeWithText("Importer / Exporter").performClick()
        compose.onNodeWithText("Importer le profil").assertIsNotEnabled()
        compose.onNodeWithText("Exporter le profil").assertIsNotEnabled()
    }
}
