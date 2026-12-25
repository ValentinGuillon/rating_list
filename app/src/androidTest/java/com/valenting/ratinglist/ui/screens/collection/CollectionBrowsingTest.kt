package com.valenting.ratinglist.ui.screens.collection

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.ItemStatus
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CollectionBrowsingTest {
    @get:Rule val compose = createComposeRule()
    private var opened: String? = null
    private var savedSort: Triple<String, Boolean, ItemStatus?>? = null
    private var sortRequests = 0
    private var backRequests = 0
    private var addRequests = 0
    private val initial = CollectionSnapshot(
        CollectionEntity("films", "Films", "films", sortFieldId = "title", secondaryFieldId = "rating"),
        listOf(FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true),
            FieldEntity("rating", "films", "Rating", "rating", "RATING", 1, true),
            FieldEntity("year", "films", "Release", "release", "YEAR", 2, true),
            FieldEntity("review", "films", "Review", "review", "LONG_TEXT", 3, false),
            FieldEntity("status", "films", "Status", "status", "STATUS", 4, true),
            FieldEntity("number", "films", "Number", "number", "NUMBER", 5, true)),
        listOf(CardEntity("ete", "films", "Été", "été"), CardEntity("alpha", "films", "Alpha", "alpha"),
            CardEntity("none", "films", "No date", "no date")),
        listOf(FieldValueEntity("ete", "year", "films", firstYear = 2024),
            FieldValueEntity("alpha", "year", "films", firstYear = 2000),
            FieldValueEntity("ete", "rating", "films", ratingOptionId = "s"),
            FieldValueEntity("ete", "status", "films", statusValue = "ONGOING"),
            FieldValueEntity("alpha", "status", "films", statusValue = "COMPLETED"),
            FieldValueEntity("alpha", "rating", "films", ratingOptionId = "a"),
            FieldValueEntity("ete", "number", "films", numberValue = "10"),
            FieldValueEntity("alpha", "number", "films", numberValue = "2")),
        listOf(RatingOptionEntity("s", "rating", "S", "s", 0),
            RatingOptionEntity("a", "rating", "A", "a", 1)))

    private fun openBrowser(start: CollectionSnapshot = initial,
        beforeSortSave: suspend () -> Unit = {}) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    var data by remember { mutableStateOf(start) }
                    var query by remember { mutableStateOf("") }
                    var expanded by remember { mutableStateOf(false) }
                    CollectionScreen(data, onBack = { backRequests++ }, onArchive = {}, onDelete = {}, onRemoved = {},
                        collections = emptyList(), onEdit = {}, onRename = {}, onRenamed = {},
                        onAddCard = { addRequests++ }, onOpenCard = { opened = it },
                        query = query, onQueryChange = { query = it },
                        listState = rememberLazyListState(), searchExpanded = expanded,
                        onSearchExpandedChange = { expanded = it }, onSort = { field, reverse, status ->
                            sortRequests++
                            beforeSortSave()
                            savedSort = Triple(field, reverse, status)
                            data = data.copy(collection = data.collection.copy(sortFieldId = field, descending = reverse, sortStatus = status?.name))
                        }, onSorted = {})
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun liveSearchAndRandomRespectTheVisibleSet() {
        openBrowser()
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").assertIsFocused().performTextInput("ETE")
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("searchCount").assertTextEquals("1 / 3 cards")
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertEquals("ete", opened) }
        compose.onNodeWithTag("searchCards").performTextReplacement("nothing")
        compose.onNodeWithTag("randomCard").assertIsNotEnabled()
        compose.onNodeWithText("No matching cards.").assertExists()
        compose.onNodeWithTag("clearSearch").performClick()
        compose.onNodeWithTag("randomCard").assertIsEnabled()
    }

    @Test fun sortingHidesNonSortableFieldsAndShowsDistinctValue() {
        openBrowser()
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortField-review").assertDoesNotExist()
        compose.onNodeWithTag("sortField-year").performClick()
        compose.onNodeWithTag("sortOptions").assertDoesNotExist()
        compose.runOnIdle { assertEquals(Triple("year", true, null), savedSort) }
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("sortDirection").assertTextEquals("↑")
        compose.onNodeWithText("Release: 2024").assertExists()
        compose.onNodeWithText("S").assertExists()
        assertBefore("ete", "alpha")
        compose.onNodeWithTag("sortDirection").performClick()
        compose.onNodeWithTag("sortOptions").assertDoesNotExist()
        compose.runOnIdle { assertEquals(Triple("year", false, null), savedSort) }
        compose.onNodeWithTag("sortDirection").assertTextEquals("↓")
        assertBefore("alpha", "ete")
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
    }

    private fun assertBefore(firstId: String, secondId: String) {
        val first = compose.onNodeWithTag("preview-$firstId").getUnclippedBoundsInRoot().top
        val second = compose.onNodeWithTag("preview-$secondId").getUnclippedBoundsInRoot().top
        assertTrue(first < second)
    }

    private fun selectField(id: String) {
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortField-$id"))
        compose.onNodeWithTag("sortField-$id").performClick()
    }

    @Test fun defaultAndReverseModesFollowEveryFieldSelection() {
        openBrowser()
        compose.onNodeWithTag("sortDirection").assertTextEquals("↓")
        selectField("number")
        compose.runOnIdle { assertEquals(Triple("number", true, null), savedSort) }
        compose.onNodeWithTag("sortDirection").assertTextEquals("↑")
        assertBefore("ete", "alpha")
        selectField("rating")
        compose.runOnIdle { assertEquals(Triple("rating", false, null), savedSort) }
        compose.onNodeWithTag("sortDirection").assertTextEquals("↑")
        assertBefore("ete", "alpha")
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("rating", true, null), savedSort) }
        compose.onNodeWithTag("sortDirection").assertTextEquals("↓")
        assertBefore("alpha", "ete")
        selectField("title")
        compose.runOnIdle { assertEquals(Triple("title", true, null), savedSort) }
        compose.onNodeWithTag("sortDirection").assertTextEquals("↑")
        assertBefore("ete", "alpha")
        compose.onNodeWithTag("preview-none").assertExists()
        selectField("number")
        compose.runOnIdle { assertEquals(Triple("number", false, null), savedSort) }
        compose.onNodeWithTag("sortDirection").assertTextEquals("↓")
        assertBefore("alpha", "ete")
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("number", true, null), savedSort) }
        selectField("title")
        compose.runOnIdle { assertEquals(Triple("title", false, null), savedSort) }
        compose.onNodeWithTag("sortDirection").assertTextEquals("↓")
        assertBefore("alpha", "ete")
    }

    @Test fun squareControlsAndSavedReverseMode() {
        openBrowser(initial.copy(collection = initial.collection.copy(sortFieldId = "number", descending = false)))
        val direction = compose.onNodeWithTag("sortDirection")
        val random = compose.onNodeWithTag("randomCard")
        val directionBounds = direction.getUnclippedBoundsInRoot()
        val randomBounds = random.getUnclippedBoundsInRoot()
        val directionWidth = directionBounds.right.value - directionBounds.left.value
        val directionHeight = directionBounds.bottom.value - directionBounds.top.value
        val randomWidth = randomBounds.right.value - randomBounds.left.value
        val randomHeight = randomBounds.bottom.value - randomBounds.top.value
        assertEquals(48f, directionWidth, 1f)
        assertEquals(directionWidth, directionHeight, 1f)
        assertEquals(directionWidth, randomWidth, 1f)
        assertEquals(directionHeight, randomHeight, 1f)
        assertEquals((directionBounds.top.value + directionBounds.bottom.value) / 2,
            (randomBounds.top.value + randomBounds.bottom.value) / 2, 1f)
        random.assertContentDescriptionEquals("Random")
        direction.assertTextEquals("↓").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Reverse order"))
        selectField("title")
        direction.assertTextEquals("↑").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Reverse order"))
        compose.runOnIdle { assertEquals(Triple("title", true, null), savedSort) }
        direction.performClick()
        direction.assertTextEquals("↓").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Default order"))
    }

    @Test fun sortSaveKeepsControlsVisuallyEnabledWithoutOverlappingWrites() {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        openBrowser(beforeSortSave = {
            started.complete(Unit)
            release.await()
        })
        val direction = compose.onNodeWithTag("sortDirection")
        val sort = compose.onNodeWithTag("sortCards")
        val random = compose.onNodeWithTag("randomCard")
        val search = compose.onNodeWithTag("toggleSearch")
        val back = compose.onNodeWithContentDescription("Back")
        val menu = compose.onNodeWithContentDescription("Collection menu")
        val add = compose.onNodeWithText("+ Add Card")
        val controls = listOf(direction, sort, random, search, back, menu, add)
        controls.forEach { it.assertIsEnabled() }
        val before = controls.map { it.getUnclippedBoundsInRoot() }
        direction.performClick()
        try {
            compose.waitUntil { started.isCompleted }
            // Inspect an actual intermediate composition while the write is suspended.
            controls.forEach { it.assertIsEnabled() }
            assertEquals(before, controls.map { it.getUnclippedBoundsInRoot() })
            direction.assertTextEquals("↓")
            assertBefore("alpha", "ete")
            // Keep the existing safety guard without temporarily greying out buttons.
            direction.performClick()
            sort.performClick()
            random.performClick()
            back.performClick()
            menu.performClick()
            add.performClick()
            compose.onNodeWithTag("sortOptions").assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(1, sortRequests)
                assertNull(savedSort)
                assertNull(opened)
                assertEquals(0, backRequests)
                assertEquals(0, addRequests)
            }
        } finally {
            release.complete(Unit)
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(Triple("title", true, null), savedSort) }
        direction.assertTextEquals("↑")
        assertBefore("ete", "alpha")
        controls.forEach { it.assertIsEnabled() }
        // The guard is released after persistence and actions work normally again.
        random.performClick()
        back.performClick()
        add.performClick()
        compose.runOnIdle {
            assertNotNull(opened)
            assertEquals(1, backRequests)
            assertEquals(1, addRequests)
        }
    }

    @Test fun statusFilterAndClosingSearchRestoreTheExpectedSet() {
        openBrowser()
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortStatus-status-ONGOING"))
        compose.onNodeWithTag("sortStatus-status-ONGOING").performClick()
        compose.runOnIdle { assertEquals(Triple("status", false, ItemStatus.ONGOING), savedSort) }
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("status", true, ItemStatus.ONGOING), savedSort) }
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("none")
        compose.onNodeWithTag("randomCard").assertIsNotEnabled()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("preview-ete").assertExists()
    }

}
