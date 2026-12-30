package com.valenting.ratinglist.ui.screens.collection

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.domain.NumberValues
import com.valenting.ratinglist.domain.ExactNumber
import com.valenting.ratinglist.domain.defaultSortDescending
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import java.math.BigDecimal
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CollectionBrowsingTest {
    @get:Rule val compose = createComposeRule()
    private var opened: String? = null
    private var openedOrder = emptyList<String>()
    private var deletedIds = emptySet<String>()
    private var savedSort: Triple<String, Boolean, String?>? = null
    private var savedStrategy = "DEFAULT"
    private var sortRequests = 0
    private var backRequests = 0
    private var addRequests = 0
    private var fontScale = 1f
    private val initial = CollectionSnapshot(
        CollectionEntity("films", "Films", "films", sortFieldId = "title", secondaryFieldId = "rating"),
        listOf(FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true),
            FieldEntity("rating", "films", "Rating", "rating", "CHOICE", 1, true),
            FieldEntity("year", "films", "Release", "release", "DATE", 2, true),
            FieldEntity("review", "films", "Review", "review", "LONG_TEXT", 3, false),
            FieldEntity("status", "films", "Status", "status", "CHOICE", 4, true),
            FieldEntity("number", "films", "Number", "number", "NUMBER", 5, true)),
        listOf(CardEntity("ete", "films", 1), CardEntity("alpha", "films", 2), CardEntity("none", "films", 3)),
        listOf(FieldValueEntity("ete", "title", "films", textValue = "Été"),
            FieldValueEntity("alpha", "title", "films", textValue = "Alpha"),
            FieldValueEntity("none", "title", "films", textValue = "No date"),
            FieldValueEntity("ete", "year", "films", textValue = "2024"),
            FieldValueEntity("alpha", "year", "films", textValue = "2000"),
            FieldValueEntity("ete", "rating", "films", choiceOptionId = "s"),
            FieldValueEntity("ete", "status", "films", choiceOptionId = "ONGOING"),
            FieldValueEntity("alpha", "status", "films", choiceOptionId = "COMPLETED"),
            FieldValueEntity("alpha", "rating", "films", choiceOptionId = "a"),
            FieldValueEntity("ete", "number", "films", numberValue = NumberValues.encode(listOf(ExactNumber.decimal(BigDecimal.TEN)))),
            FieldValueEntity("alpha", "number", "films", numberValue = NumberValues.encode(listOf(ExactNumber.decimal(BigDecimal("2")))))),
        listOf(ChoiceOptionEntity("s", "rating", "S", "s", 0),
            ChoiceOptionEntity("a", "rating", "A", "a", 1),
            ChoiceOptionEntity("COMPLETED", "status", "Completed", "completed", 0),
            ChoiceOptionEntity("ONGOING", "status", "Ongoing", "ongoing", 1)))

    private fun openBrowser(start: CollectionSnapshot = initial,
        beforeSortSave: suspend () -> Unit = {}) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    val currentFontScale = LocalDensity.current.fontScale
                    SideEffect { fontScale = currentFontScale }
                    var data by remember { mutableStateOf(start) }
                    var searchToken by remember { mutableStateOf<String?>(null) }
                    var expanded by remember { mutableStateOf(false) }
                    CollectionScreen(data, onBack = { backRequests++ }, onArchive = {}, onDelete = {}, onRemoved = {},
                        collections = emptyList(), onEdit = {}, onRename = {}, onRenamed = {},
                        onAddCard = { addRequests++ }, onOpenCard = { id, order -> opened = id; openedOrder = order },
                        searchToken = searchToken, onSearchChange = { searchToken = it },
                        listState = rememberLazyListState(), searchExpanded = expanded,
                        onSearchExpandedChange = { expanded = it }, onSort = { field, reverse, strategy, criteria ->
                            sortRequests++
                            beforeSortSave()
                            savedSort = Triple(field, reverse, null)
                            savedStrategy = strategy
                            data = data.copy(collection = data.collection.copy(sortFieldId = field, descending = reverse,
                                sortStrategy = strategy, searchCriteria = criteria, sortChoiceId = null, sortTagKeys = null))
                        }, onSorted = {}, onDeleteCards = { ids ->
                            deletedIds = ids
                            data = data.copy(cards = data.cards.filterNot { it.id in ids }, values = data.values.filterNot { it.cardId in ids })
                        })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertCompactSearchHeight(bounds: DpRect) {
        val height = bounds.bottom.value - bounds.top.value
        assertTrue(height >= 47f)
        // Larger accessibility fonts may expand a labelled input instead of clipping it.
        if (fontScale <= 1f) assertEquals(48f, height, 1f)
    }

    private fun assertExpandedSearchLayout(quickTag: String) {
        val normal = compose.onNodeWithTag("toggleSearch").assertHasClickAction().getUnclippedBoundsInRoot()
        val advanced = compose.onNodeWithTag("openAdvancedSearch").assertHasClickAction()
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        val quick = compose.onNodeWithTag(quickTag).assertIsDisplayed().getUnclippedBoundsInRoot()
        for (bounds in listOf(normal, advanced)) {
            assertEquals(48f, bounds.right.value - bounds.left.value, 1f)
            assertEquals(48f, bounds.bottom.value - bounds.top.value, 1f)
        }
        assertEquals(normal.left.value, advanced.left.value, 1f)
        assertTrue(normal.bottom <= advanced.top)
        assertTrue(advanced.right <= quick.left)
        assertTrue(advanced.top < quick.bottom && quick.top < advanced.bottom)
        if (quickTag == "searchCards") {
            assertCompactSearchHeight(quick)
            val clear = compose.onNodeWithTag("clearSearch").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals(48f, clear.right.value - clear.left.value, 1f)
            assertEquals(48f, clear.bottom.value - clear.top.value, 1f)
            assertTrue(quick.right <= clear.left)
            assertEquals((quick.top.value + quick.bottom.value) / 2f,
                (clear.top.value + clear.bottom.value) / 2f, 1f)
        }
    }

    @Test fun squareSearchControlsAndAlignedAdvancedTextClearActions() {
        openBrowser()
        val toggle = compose.onNodeWithTag("toggleSearch")
        val field = compose.onNodeWithTag("searchCards")
        val activeCount = { count: String ->
            toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, count))
                .assertHasClickAction()
        }
        compose.onNodeWithTag("openAdvancedSearch").assertDoesNotExist()
        activeCount("0").performClick()
        field.assertIsFocused()
        assertExpandedSearchLayout("searchCards")
        val clear = compose.onNodeWithTag("clearSearch").assertIsNotEnabled()
        val emptyFieldBounds = field.getUnclippedBoundsInRoot()
        val emptyClearBounds = clear.getUnclippedBoundsInRoot()
        field.performTextInput("ETE")
        clear.assertIsEnabled().assertHasClickAction()
        assertEquals(emptyFieldBounds, field.getUnclippedBoundsInRoot())
        assertEquals(emptyClearBounds, clear.getUnclippedBoundsInRoot())
        activeCount("1").assertTextEquals("1")
        assertExpandedSearchLayout("searchCards")
        activeCount("1").performClick()
        field.assertDoesNotExist()
        compose.onNodeWithTag("openAdvancedSearch").assertDoesNotExist()
        activeCount("1").performClick()
        assertExpandedSearchLayout("searchCards")
        compose.onNodeWithTag("openAdvancedSearch").assertContentDescriptionEquals("Advanced search").performClick()

        val text = compose.onNodeWithTag("advancedText-title").performScrollTo().assertIsDisplayed()
        val textClear = compose.onNodeWithTag("clear-advancedText-title").assertIsEnabled().assertHasClickAction()
        val select = compose.onNodeWithTag("advancedField-rating").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Rating")
        val selectClear = compose.onNodeWithTag("clear-advancedField-rating").assertIsNotEnabled()
        val textBounds = text.getUnclippedBoundsInRoot()
        val selectBounds = select.getUnclippedBoundsInRoot()
        val textClearBounds = textClear.getUnclippedBoundsInRoot()
        val selectClearBounds = selectClear.getUnclippedBoundsInRoot()
        assertEquals(selectBounds.left.value, textBounds.left.value, 1f)
        assertEquals(selectBounds.right.value, textBounds.right.value, 1f)
        assertCompactSearchHeight(textBounds)
        if (fontScale <= 1f) assertEquals(selectBounds.bottom.value - selectBounds.top.value,
            textBounds.bottom.value - textBounds.top.value, 1f)
        assertEquals(selectClearBounds.left.value, textClearBounds.left.value, 1f)
        for (bounds in listOf(textClearBounds, selectClearBounds)) {
            assertEquals(48f, bounds.right.value - bounds.left.value, 1f)
            assertEquals(48f, bounds.bottom.value - bounds.top.value, 1f)
        }
        assertTrue(textBounds.right <= textClearBounds.left)
        textClear.performScrollTo().performClick()
        textClear.assertIsNotEnabled()
        compose.onNodeWithTag("confirm-advancedSearch").performClick()
        activeCount("0")
        compose.onNodeWithTag("preview-alpha").assertExists()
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

    @Test fun quickTextAndNotepadClearPreserveOtherFieldSearches() {
        val data = withSortableNote(note = "First line")
        openBrowser(data.copy(collection = data.collection.copy(searchCriteria = SearchCodec.encode(
            mapOf("rating" to SearchCriterion.Choices(setOf("s", "a")))))))
        val toggle = compose.onNodeWithTag("toggleSearch")
        val search = compose.onNodeWithTag("searchCards")
        val clear = compose.onNodeWithTag("clearSearch")
        fun assertCount(count: String) = toggle.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, count))
        assertCount("1")
        for (query in listOf("ETE", "First line")) {
            if (query == "First line") {
                toggle.performClick()
                selectField("review")
            }
            search.assertDoesNotExist()
            toggle.performClick()
            search.assertIsFocused()
            clear.assertIsNotEnabled()
            assertExpandedSearchLayout("searchCards")
            search.performTextInput(query)
            assertCount("2")
            clear.assertIsEnabled()
            compose.onNodeWithTag("preview-ete").assertExists()
            compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
            compose.onNodeWithTag("preview-none").assertDoesNotExist()
            clear.performClick()
            search.assertIsFocused()
            clear.assertIsNotEnabled()
            assertCount("1")
            compose.onNodeWithTag("preview-ete").assertExists()
            compose.onNodeWithTag("preview-alpha").assertExists()
            compose.onNodeWithTag("preview-none").assertDoesNotExist()
        }
        compose.onNodeWithTag("openAdvancedSearch").performClick()
        compose.onNodeWithTag("clear-advancedText-title").assertIsNotEnabled()
        compose.onNodeWithTag("clear-advancedField-rating").assertIsEnabled()
        compose.onNodeWithTag("clear-advancedText-review").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("cancel-advancedSearch").performClick()
    }

    @Test fun sortingHidesNonSortableFieldsAndShowsDistinctValue() {
        openBrowser()
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortField-review").assertDoesNotExist()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortField-year"))
        compose.onNodeWithTag("sortField-year").performClick()
        compose.onNodeWithTag("sortOptions").assertDoesNotExist()
        compose.runOnIdle { assertEquals(Triple("year", true, null), savedSort) }
        compose.onNodeWithTag("preview-none").assertExists()
        compose.onNodeWithTag("sortValueCount").assertTextEquals("2 / 3 cards")
        assertBefore("alpha", "none")
        assertDirection(descending = true)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertTextEquals("2024")
        compose.onNodeWithText("Release: 2024").assertDoesNotExist()
        compose.onNodeWithText("S").assertExists()
        assertBefore("ete", "alpha")
        compose.onNodeWithTag("sortDirection").performClick()
        compose.onNodeWithTag("sortOptions").assertDoesNotExist()
        compose.runOnIdle { assertEquals(Triple("year", false, null), savedSort) }
        assertDirection(descending = false)
        assertBefore("alpha", "ete")
        assertBefore("ete", "none")
        compose.onNodeWithTag("sortValueCount").assertTextEquals("2 / 3 cards")
        compose.onNodeWithTag("preview-none").assertExists()
    }

    private fun assertDirection(descending: Boolean): SemanticsNodeInteraction {
        val direction = compose.onNodeWithTag("sortDirection")
        direction.assertContentDescriptionEquals(if (descending)
            "Sort order: descending. Reverse order" else "Sort order: ascending. Reverse order")
        val expected = if (descending) "sortArrowUp" else "sortArrowDown"
        val other = if (descending) "sortArrowDown" else "sortArrowUp"
        compose.onNodeWithTag(expected, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(other, useUnmergedTree = true).assertDoesNotExist()
        return direction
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
        assertDirection(descending = false)
        selectField("number")
        compose.runOnIdle { assertEquals(Triple("number", true, null), savedSort) }
        assertDirection(descending = true)
        assertBefore("ete", "alpha")
        selectField("rating")
        compose.runOnIdle { assertEquals(Triple("rating", false, null), savedSort) }
        assertDirection(descending = true)
        assertBefore("ete", "alpha")
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("rating", true, null), savedSort) }
        assertDirection(descending = false)
        assertBefore("alpha", "ete")
        selectField("title")
        compose.runOnIdle { assertEquals(Triple("title", true, null), savedSort) }
        assertDirection(descending = true)
        assertBefore("ete", "alpha")
        compose.onNodeWithTag("preview-none").assertExists()
        selectField("number")
        compose.runOnIdle { assertEquals(Triple("number", false, null), savedSort) }
        assertDirection(descending = false)
        assertBefore("alpha", "ete")
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("number", true, null), savedSort) }
        selectField("title")
        compose.runOnIdle { assertEquals(Triple("title", false, null), savedSort) }
        assertDirection(descending = false)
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
        val reset = compose.onNodeWithTag("resetBrowsing")
        val resetBounds = reset.getUnclippedBoundsInRoot()
        assertEquals(randomWidth, resetBounds.right.value - resetBounds.left.value, 1f)
        assertEquals(randomHeight, resetBounds.bottom.value - resetBounds.top.value, 1f)
        assertTrue(resetBounds.left.value >= randomBounds.right.value)
        reset.assertContentDescriptionEquals("Reset sorting and filters")
        random.assertContentDescriptionEquals("Random")
        assertDirection(descending = false).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Reverse order"))
        selectField("title")
        assertDirection(descending = true).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Reverse order"))
        compose.runOnIdle { assertEquals(Triple("title", true, null), savedSort) }
        direction.performClick()
        assertDirection(descending = false).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Default order"))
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
            assertDirection(descending = false)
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
        assertDirection(descending = true)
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

    @Test fun renamingToDuplicateRequiresConfirmationAndListsExistingCounts() {
        var renamed: String? = null
        var renameRequests = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    RenameCollectionDialog("current", "Series", listOf(
                        CollectionSummary("current", "Series", "series", false, 1),
                        CollectionSummary("same-active", "Series", "series", false, 2),
                        CollectionSummary("same-archived", "Series", "series", true, 3),
                        CollectionSummary("existing", "Films", "films", false, 8),
                        CollectionSummary("old-films", "Films", "films", true, 6)),
                        onClose = {}, onRename = { renameRequests++; renamed = it }, onRenamed = {})
                }
            }
        }
        val name = compose.onNodeWithTag("renameCollectionName")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasTestTag("renameCollectionName") and isFocused()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("This collection name is already in use.").assertDoesNotExist()
        compose.onNodeWithText("This name is used in the collection archives.", substring = true).assertDoesNotExist()
        name.performTextReplacement("Films")
        compose.onNodeWithText("This collection name is already in use.").assertExists()
        compose.onNodeWithText("This name is used in the collection archives.", substring = true).assertExists()
        compose.onNodeWithTag("confirmRename").performClick()
        compose.onNodeWithText("Duplicate collection name").assertExists()
        compose.onNodeWithText("8 cards").assertExists()
        compose.onNodeWithTag("duplicateCollectionList").performScrollToKey("old-films")
        compose.onNodeWithText("Archived · 6 cards").assertExists()
        compose.onNodeWithText("Restore collection?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, renameRequests) }
        compose.onNodeWithText("Keep editing").performClick()
        compose.runOnIdle { assertEquals(0, renameRequests) }
        compose.onNodeWithTag("confirmRename").performClick()
        compose.onNodeWithTag("confirmDuplicateRename").performClick()
        compose.runOnIdle { assertEquals(1, renameRequests); assertEquals("Films", renamed) }
    }

    @Test fun renamingToArchivedOnlyNameWarnsWithoutOfferingRestore() {
        var renamed: String? = null
        var renameRequests = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    RenameCollectionDialog("current", "Series", listOf(
                        CollectionSummary("current", "Series", "series", false, 1),
                        CollectionSummary("old-anime", "Anime", "anime", true, 6)),
                        onClose = {}, onRename = { renameRequests++; renamed = it }, onRenamed = {})
                }
            }
        }
        val name = compose.onNodeWithTag("renameCollectionName")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasTestTag("renameCollectionName") and isFocused()).fetchSemanticsNodes().size == 1
        }
        name.performTextReplacement("Anime")
        compose.onNodeWithText("This name is used in the collection archives.", substring = true).assertExists()
        compose.onNodeWithText("This name is also used in the collection archives.", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("confirmRename").performClick()
        compose.onNodeWithText("Duplicate collection name").assertExists()
        compose.onNodeWithText("Archived · 6 cards").assertExists()
        compose.onNodeWithText("Restore collection?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, renameRequests) }
        compose.onNodeWithTag("confirmDuplicateRename").performClick()
        compose.runOnIdle { assertEquals(1, renameRequests); assertEquals("Anime", renamed) }
    }

    private fun quickSearch() {
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("quickSearchField").performClick()
    }

    private fun selectChoice(vararg ids: String) {
        ids.forEach { id ->
            compose.onNodeWithTag("choiceSearchOptions").performScrollToNode(hasTestTag("choiceSearchOption-$id"))
            compose.onNodeWithTag("choiceSearchOption-$id").performClick()
        }
        compose.onNodeWithTag("applyChoiceSearch").performClick()
    }

    @Test fun resetRestoresPrimaryDefaultAndClearsSearchAndChoice() {
        openBrowser()
        compose.onNodeWithTag("resetBrowsing").assertIsNotEnabled()
        compose.onNodeWithTag("sortValueCount").assertDoesNotExist()
        selectField("status")
        compose.onNodeWithTag("toggleSearch").performClick()
        assertExpandedSearchLayout("quickSearchField")
        compose.onNodeWithTag("quickSearchField").performClick()
        selectChoice("ONGOING")
        compose.onNodeWithTag("sortDirection").performClick()
        compose.onNodeWithTag("openAdvancedSearch").performClick()
        compose.onNodeWithTag("advancedText-title").performTextInput("ETE")
        compose.onNodeWithTag("confirm-advancedSearch").performClick()
        compose.onNodeWithTag("toggleSearch").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2"))
        compose.onNodeWithTag("sortValueCount").assertTextEquals("With a value: 2 / 3 cards")
        compose.onNodeWithTag("searchCount").assertTextEquals("Matches: 1 / 3 cards")
        compose.onNodeWithTag("resetBrowsing").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(Triple("title", false, null), savedSort) }
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("searchCount").assertDoesNotExist()
        compose.onNodeWithTag("sortValueCount").assertDoesNotExist()
        assertDirection(descending = false)
        compose.onNodeWithTag("resetBrowsing").assertIsNotEnabled()
        assertBefore("alpha", "ete")
        compose.onNodeWithTag("preview-none").assertExists()
    }

    @Test fun resetClearsSearchWithoutWritingUnchangedSorting() {
        openBrowser()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("not found")
        compose.onNodeWithTag("resetBrowsing").performClick()
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("resetBrowsing").assertIsNotEnabled()
        compose.onNodeWithTag("preview-none").assertExists()
        compose.runOnIdle { assertEquals(0, sortRequests) }
    }

    @Test fun emptySearchStaysOpenWhileFocusedButCollapsesOnFocusLoss() {
        openBrowser()
        val toggle = compose.onNodeWithTag("toggleSearch")
        val search = compose.onNodeWithTag("searchCards")
        val reset = compose.onNodeWithTag("resetBrowsing")
        val sort = compose.onNodeWithTag("sortCards")
        toggle.performClick()
        search.assertIsFocused()
        reset.assertIsNotEnabled()
        // Opening the sort dialog explicitly clears focus.
        sort.performClick()
        search.assertDoesNotExist()
        compose.onNodeWithTag("sortOptions").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        toggle.performClick()
        search.assertIsFocused().performTextInput("ETE")
        reset.assertIsEnabled()
        sort.performClick()
        // A nonempty query is not lost when focus is dismissed.
        search.assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        search.performClick().performTextReplacement("")
        search.assertIsFocused()
        reset.assertIsNotEnabled()
        search.performTextInput("   ")
        reset.assertIsNotEnabled()
        sort.performClick()
        search.assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        toggle.performClick()
        search.assertIsFocused()
        reset.assertIsNotEnabled()
        compose.onNodeWithTag("searchCount").assertDoesNotExist()
        // A real tap away from the input also clears focus, without opening a dialog.
        compose.onNodeWithText("Films", substring = false).performTouchInput { click() }
        search.assertDoesNotExist()
        reset.assertIsNotEnabled()
    }

    @Test fun emptySearchDoesNotEnableResetButOtherSortOverridesStillDo() {
        openBrowser()
        selectField("year")
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("quickSearchField").assertExists()
        compose.onNodeWithTag("resetBrowsing").assertIsEnabled().performClick()
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("resetBrowsing").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(Triple("title", false, null), savedSort) }
    }

    private val completeNote = "First line of the note.\nSecond line with more details.\nLast line of the note."

    private fun withSortableNote(secondary: Boolean = false, note: String = completeNote): CollectionSnapshot = initial.copy(
        collection = if (secondary) initial.collection.copy(secondaryFieldId = "review") else initial.collection,
        fields = initial.fields.map { if (it.id == "review") it.copy(sortable = true) else it },
        values = initial.values + FieldValueEntity("ete", "review", "films", textValue = note))

    private fun assertCompleteNote(tag: String, expected: String = completeNote, mustWrap: Boolean = false,
        leftAligned: Boolean = false) {
        val note = compose.onNodeWithTag(tag, useUnmergedTree = true)
        note.assertTextEquals(expected)
        // Semantics text alone would pass even with visual ellipsis. Inspect the
        // actual Compose text layout to prove every line has been laid out.
        val layouts = mutableListOf<TextLayoutResult>()
        note.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            assertTrue(action(layouts))
        }
        assertEquals(1, layouts.size)
        val layout = layouts.single()
        if (leftAligned) {
            assertEquals(TextAlign.Left, layout.layoutInput.style.textAlign)
            for (line in 0 until layout.lineCount) {
                assertEquals("$tag: line $line should start at the left edge", 0f, layout.getLineLeft(line), 1f)
            }
        }
        val explicitLines = expected.count { it == '\n' } + 1
        val diagnostic = "$tag: lines=${layout.lineCount}, size=${layout.size}, " +
            "paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height}, " +
            "horizontalOverflow=${layout.didOverflowWidth}, verticalOverflow=${layout.didOverflowHeight}"
        assertTrue(diagnostic, layout.lineCount >= explicitLines)
        if (mustWrap) assertTrue(diagnostic, layout.lineCount > explicitLines)
        assertFalse(diagnostic, layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("$diagnostic, ellipsized line=$line", layout.isLineEllipsized(line))
        }
        assertEquals(diagnostic, expected.length, layout.getLineEnd(layout.lineCount - 1))
        assertEquals(diagnostic, expected.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    @Test fun sortingByNotepadShowsCompleteMultilineValueWithoutFieldName() {
        openBrowser(withSortableNote())
        selectField("review")
        assertCompleteNote("sortPreview-ete")
        compose.onNodeWithText("Review: $completeNote").assertDoesNotExist()
        compose.onNodeWithText("S").assertExists()
        compose.onNodeWithTag("secondaryNotePreview-ete", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun sortingByNotepadWrapsLongLinesWithoutTruncation() {
        val note = "First line.\n" + "A long sentence with many words. ".repeat(12) + "End of second line.\nFinal line."
        openBrowser(withSortableNote(note = note))
        selectField("review")
        assertCompleteNote("sortPreview-ete", expected = note, mustWrap = true)
        compose.onNodeWithText("Review: $note").assertDoesNotExist()
    }

    @Test fun sortingBySecondaryNotepadShowsCompleteValueWithoutDuplication() {
        openBrowser(withSortableNote(secondary = true))
        selectField("review")
        assertCompleteNote("secondaryNotePreview-ete", leftAligned = true)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Review: $completeNote").assertDoesNotExist()
    }

    @Test fun longSecondaryNotepadIsRightAlignedEvenWhenNotSorted() {
        openBrowser(withSortableNote(secondary = true))
        assertCompleteNote("secondaryNotePreview-ete", leftAligned = true)
        val primary = compose.onNodeWithTag("primaryPreview-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val badge = compose.onNodeWithTag("secondaryBadge-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(badge.top >= primary.bottom)
        assertTrue(badge.left.value >= primary.left.value - 1f)
        assertEquals(primary.right.value, badge.right.value, 1f)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun shortMultilineSecondaryNotepadWrapsContentAtTheBottomRight() {
        val note = "One\nTwo words"
        openBrowser(withSortableNote(secondary = true, note = note))
        assertCompleteNote("secondaryNotePreview-ete", expected = note, leftAligned = true)
        val primary = compose.onNodeWithTag("primaryPreview-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val badge = compose.onNodeWithTag("secondaryBadge-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(badge.top >= primary.bottom)
        assertTrue(badge.left > primary.left)
        assertEquals(primary.right.value, badge.right.value, 1f)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun shortChoiceBadgeRemainsBesidePrimary() {
        openBrowser()
        val primary = compose.onNodeWithTag("primaryPreview-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val badge = compose.onNodeWithTag("secondaryBadge-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(primary.right <= badge.left)
        assertTrue(primary.top < badge.bottom && badge.top < primary.bottom)
        assertCompleteNote("secondaryPreview-ete", expected = "S", leftAligned = true)
    }

    @Test fun longPrimaryAndSecondaryTextAreNeverEllipsized() {
        val title = "A long film title with many words. ".repeat(4).trim()
        val option = "An unusually long choice label. ".repeat(3).trim()
        val data = initial.copy(cards = initial.cards.filter { it.id == "ete" },
            values = initial.values.filter { it.cardId == "ete" }.map {
                if (it.fieldId == "title") it.copy(textValue = title) else it
            }, choiceOptions = initial.choiceOptions.map { if (it.id == "s") it.copy(label = option) else it })
        openBrowser(data)
        assertCompleteNote("primaryPreview-ete", title, mustWrap = true)
        assertCompleteNote("secondaryPreview-ete", option, mustWrap = true, leftAligned = true)
        val primary = compose.onNodeWithTag("primaryPreview-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val badge = compose.onNodeWithTag("secondaryBadge-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(badge.top >= primary.bottom)
        assertTrue(badge.left.value >= primary.left.value - 1f)
        assertEquals(primary.right.value, badge.right.value, 1f)
    }

    @Test fun additionalSortPreviewKeepsAllDatesInSavedOrderRegardlessOfStrategyOrDirection() {
        val data = initial.copy(values = initial.values.map {
            when {
                it.cardId == "ete" && it.fieldId == "year" -> it.copy(textValue = "2010,2005,2020,2010")
                it.cardId == "alpha" && it.fieldId == "year" -> it.copy(textValue = "2012")
                else -> it
            }
        })
        openBrowser(data)
        selectField("year")
        val tag = "sortPreview-ete"
        val expected = "2010\n2005\n2020\n2010"
        assertCompleteNote(tag, expected)
        assertBefore("alpha", "ete") // Earliest: 2012 before 2005 in Default mode.
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-MAXIMUM").performClick()
        assertCompleteNote(tag, expected)
        assertBefore("ete", "alpha") // Latest: 2020 before 2012.
        compose.onNodeWithTag("sortDirection").performClick()
        assertCompleteNote(tag, expected)
        assertBefore("alpha", "ete")
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-FIRST").performClick()
        assertCompleteNote(tag, expected)
        selectField(ADDED_SORT)
        // Added now has its own localized timestamp preview, rather than no extra value.
        compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists()
    }

    @Test fun additionalSortPreviewKeepsEveryNumberEntryAndRepeatedOccurrence() {
        val data = initial.copy(values = initial.values.map {
            if (it.cardId == "ete" && it.fieldId == "number") it.copy(numberValue = "1/2,2/4,0.5,1/2") else it
        })
        openBrowser(data)
        selectField("number")
        val expected = "1/2\n2/4\n0.5\n1/2"
        assertCompleteNote("sortPreview-ete", expected)
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-MINIMUM").performClick()
        assertCompleteNote("sortPreview-ete", expected)
    }

    @Test fun additionalSortPreviewKeepsEveryTagInSavedOrder() {
        val field = FieldEntity("genres", "films", "Genres", "genres", "TAGS", 6, true)
        val data = initial.copy(fields = initial.fields + field,
            values = initial.values + FieldValueEntity("ete", field.id, "films", textValue = "Drama\nAdventure\ncom\nCom"))
        openBrowser(data)
        selectField(field.id)
        val expected = "Drama\nAdventure\ncom\nCom"
        assertCompleteNote("sortPreview-ete", expected)
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-FIRST").performClick()
        assertCompleteNote("sortPreview-ete", expected)
    }

    @Test fun additionalSortPreviewKeepsEveryDurationWithOriginalUnitsAndZeros() {
        val field = FieldEntity("runtime", "films", "Runtime", "runtime", "DURATION", 6, true)
        val data = initial.copy(fields = initial.fields + field,
            values = initial.values + FieldValueEntity("ete", field.id, "films", textValue = "::::90:,:::1:30:,:::::0,::::90:"))
        openBrowser(data)
        selectField(field.id)
        val expected = "90 minutes\n1 hour, 30 minutes\n0 seconds\n90 minutes"
        assertCompleteNote("sortPreview-ete", expected)
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-MAXIMUM").performClick()
        assertCompleteNote("sortPreview-ete", expected)
    }

    @Test fun selectedSecondarySortKeepsTheEntireOrderedValueWithoutDuplication() {
        val data = initial.copy(collection = initial.collection.copy(secondaryFieldId = "number"),
            values = initial.values.map {
                if (it.cardId == "ete" && it.fieldId == "number") it.copy(numberValue = "1/2,2/4,0.5") else it
            })
        openBrowser(data)
        selectField("number")
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-MINIMUM").performClick()
        assertCompleteNote("secondaryPreview-ete", "1/2\n2/4\n0.5", leftAligned = true)
        val primary = compose.onNodeWithTag("primaryPreview-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val badge = compose.onNodeWithTag("secondaryBadge-ete", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(badge.top >= primary.bottom)
        assertTrue(badge.left > primary.left)
        assertEquals(primary.right.value, badge.right.value, 1f)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun selectedPrimarySortKeepsTheEntireOrderedValueWithoutDuplication() {
        val data = initial.copy(values = initial.values.map {
            if (it.cardId == "ete" && it.fieldId == "year") it.copy(textValue = "2010,2005,2020") else it
        }).withPrimary("year")
        openBrowser(data)
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-MAXIMUM").performClick()
        assertCompleteNote("primaryPreview-ete", "2010\n2005\n2020")
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun unavailablePeriodDurationPreviewDoesNotMuteAPopulatedCard() {
        val field = FieldEntity("filming", "films", "Filming", "filming", "PERIOD", 6, true)
        val data = initial.copy(fields = initial.fields + field,
            values = initial.values + FieldValueEntity("ete", "filming", "films", textValue = "@0/1000000000:PRESENT"))
        openBrowser(data)
        selectField("filming")
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortAxis-DURATION").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-sortStrategy").performClick()
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertTextEquals("1,000,000,000 – Present (Duration unavailable)")
        compose.onNodeWithTag("randomCard").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("ete", opened) }
    }

    @Test fun periodPreviewKeepsEveryEndpointAndDurationForAllSortAxes() {
        val field = FieldEntity("filming", "films", "Filming", "filming", "PERIOD", 6, true)
        val data = initial.copy(fields = initial.fields + field,
            values = initial.values + FieldValueEntity("ete", "filming", "films", textValue = "@1/2/1:@1/3,@3/23:@3/2"))
        openBrowser(data)
        selectField("filming")
        val expected = "February 1 – March (28 to 29 days)\n23 h – 02 h (3 hours)"
        val tag = "sortPreview-ete"
        assertCompleteNote(tag, expected)
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortAxis-END").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-sortStrategy").performClick()
        assertCompleteNote(tag, expected)
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortAxis-DURATION").performScrollTo().performClick()
        compose.onNodeWithTag("sortEntry-MAXIMUM").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-sortStrategy").performClick()
        assertCompleteNote(tag, expected)
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-MINIMUM").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-sortStrategy").performClick()
        assertCompleteNote(tag, expected)
    }

    @Test fun primaryAndSecondaryPeriodPreviewsAlsoIncludeEveryDuration() {
        val primary = FieldEntity("filming", "films", "Filming", "filming", "PERIOD", 6, true)
        val secondary = FieldEntity("holiday", "films", "Holiday", "holiday", "PERIOD", 7, true)
        val data = initial.copy(collection = initial.collection.copy(secondaryFieldId = secondary.id),
            fields = initial.fields + listOf(primary, secondary),
            values = initial.values + listOf(
                FieldValueEntity("ete", primary.id, "films", textValue = "2000:2010,2024:2024,2000:2010"),
                FieldValueEntity("ete", secondary.id, "films", textValue = "@1/2/1:@1/3,@3/23:@3/2")))
            .withPrimary(primary.id)
        openBrowser(data)
        assertCompleteNote("primaryPreview-ete", "2000 – 2010 (10 years)\n2024 – 2024 (0 seconds)\n2000 – 2010 (10 years)")
        assertCompleteNote("secondaryPreview-ete", "February 1 – March (28 to 29 days)\n23 h – 02 h (3 hours)", leftAligned = true)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
        selectField(secondary.id)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
        assertCompleteNote("secondaryPreview-ete", "February 1 – March (28 to 29 days)\n23 h – 02 h (3 hours)", leftAligned = true)
    }

    @Test fun periodPreviewUsesTheProvidedClockAndLocalizedTimeFormat() {
        val field = FieldEntity("filming", "films", "Filming", "filming", "PERIOD", 6, true)
        val clock = java.time.LocalDateTime.of(2026, 1, 1, 0, 0)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH, use24HourClock = false) {
                    CardPreviewContent("clock", previewValue(field, "2024:PRESENT,@3/23:@3/2",
                        emptyList(), clock), "", "", secondaryIsNotepad = false, muted = false)
                }
            }
        }
        assertCompleteNote("primaryPreview-clock", "2024 – Present (2 years)\n11 PM – 2 AM (3 hours)")
    }

    @Test fun choiceSearchPersistsAcrossDirectionAndClosingAndSupportsMultipleOptions() {
        openBrowser()
        selectField("status")
        quickSearch(); selectChoice("ONGOING")
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("status", true, null), savedSort) }
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("quickSearchField").assertDoesNotExist()
        compose.onNodeWithTag("preview-ete").assertExists()
        quickSearch(); selectChoice("COMPLETED")
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("toggleSearch").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1"))
        compose.onNodeWithTag("clear-quickSearchField").performClick()
        compose.onNodeWithTag("preview-none").assertExists()
    }

    private fun CollectionSnapshot.withPrimary(id: String): CollectionSnapshot {
        val promoted = fields.single { it.id == id }
        val ordered = listOf(promoted) + fields.filterNot { it.id == id }
        return copy(collection = collection.copy(sortFieldId = id,
            descending = FieldType.valueOf(promoted.type).defaultSortDescending(), secondaryFieldId = collection.secondaryFieldId.takeUnless { it == id }, sortChoiceId = null),
            fields = ordered.mapIndexed { index, f -> f.copy(position = index, isPrimary = index == 0, sortable = index == 0 || f.sortable) })
    }

    @Test fun statusPrimaryDisplaysAndSearchesLocalizedValuesAndEmptyPreviewIsDash() {
        openBrowser(initial.withPrimary("status"))
        compose.onNodeWithTag("primaryPreview-alpha", useUnmergedTree = true).assertTextEquals("Completed")
        compose.onNodeWithTag("primaryPreview-none", useUnmergedTree = true).assertTextEquals("-")
        compose.onNodeWithTag("sortValueCount").assertDoesNotExist()
        quickSearch(); selectChoice("COMPLETED")
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("preview-ete").assertDoesNotExist()
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertEquals("alpha", opened) }
        compose.onNodeWithTag("resetBrowsing").performClick()
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("preview-none").assertExists()
        compose.onNodeWithTag("sortValueCount").assertDoesNotExist()
    }

    @Test fun notepadPrimaryShowsCompleteMultilineValue() {
        openBrowser(withSortableNote().withPrimary("review"))
        assertCompleteNote("primaryPreview-ete")
        compose.onNodeWithTag("sortValueCount").assertDoesNotExist()
    }

    @Test fun tagFilterSelectsMultipleLabelsAndResetRestoresAllCards() {
        val tags = FieldEntity("tags", "films", "Genres", "genres", "TAGS", 6, true)
        val data = initial.copy(fields = initial.fields + tags, values = initial.values + listOf(
            FieldValueEntity("ete", tags.id, "films", textValue = "Horror\nDrama\nComedy"),
            FieldValueEntity("alpha", tags.id, "films", textValue = "Comedy\nhorror")))
        openBrowser(data)
        selectField("tags")
        quickSearch()
        compose.onNodeWithTag("tagFilterOptions").performScrollToNode(hasTestTag("tagFilterOption-Horror"))
        compose.onNodeWithTag("tagFilterOption-Horror").performClick()
        compose.onNodeWithTag("tagFilterOptions").performScrollToNode(hasTestTag("tagFilterOption-Comedy"))
        compose.onNodeWithTag("tagFilterOption-Comedy").performClick()
        compose.onNodeWithTag("applyTagFilter").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", false, null), savedSort) }
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("quickSearchField").performClick()
        compose.onNodeWithTag("tagFilterAny").assertIsSelected()
        compose.onNodeWithTag("tagFilterAll").performClick().assertIsSelected()
        compose.onNodeWithTag("applyTagFilter").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", false, null), savedSort) }
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertEquals("ete", opened) }
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", true, null), savedSort) }
        compose.onNodeWithTag("quickSearchField").performClick()
        compose.onNodeWithTag("tagFilterAll").assertIsSelected()
        compose.onNodeWithTag("tagFilterAny").performClick()
        compose.onNodeWithTag("applyTagFilter").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", true, null), savedSort) }
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("resetBrowsing").performClick()
        compose.onNodeWithTag("preview-none").assertExists()
        compose.runOnIdle { assertEquals(Triple("title", false, null), savedSort) }
    }

    @Test fun durationPrimarySearchUsesExactMagnitudeAndRandomRespectsResults() {
        val data = initial.copy(fields = initial.fields + FieldEntity("duration", "films", "Duration", "duration", "DURATION", 6, true),
            values = initial.values + listOf(FieldValueEntity("ete", "duration", "films", textValue = "::::135:"),
                FieldValueEntity("alpha", "duration", "films", textValue = ":::2:15:")))
        openBrowser(data.withPrimary("duration"))
        compose.onNodeWithTag("primaryPreview-ete", useUnmergedTree = true).assertTextEquals("135 minutes")
        compose.onNodeWithTag("primaryPreview-alpha", useUnmergedTree = true).assertTextEquals("2 hours, 15 minutes")
        compose.onNodeWithTag("primaryPreview-none", useUnmergedTree = true).assertTextEquals("-")
        quickSearch()
        compose.onNodeWithTag("durationSearchLower").performClick()
        compose.onNodeWithTag("durationInput-4").performScrollTo().performTextInput("135")
        compose.onNodeWithTag("confirmDurationEntry").performClick()
        compose.onNodeWithTag("confirm-durationSearch").performClick()
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertTrue(opened in setOf("alpha", "ete")) }
        compose.onNodeWithTag("resetBrowsing").performClick()
        compose.onNodeWithTag("preview-none").assertExists()
    }

    @Test fun addedOrderOptionsAndEmptyValueCardsStayIndependentOfSearch() {
        openBrowser()
        selectField(ADDED_SORT)
        assertBefore("none", "alpha")
        assertBefore("alpha", "ete")
        assertDirection(descending = true)
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("sortValueCount").assertDoesNotExist()
        compose.onNodeWithTag("sortStrategyButton").assertDoesNotExist()
        compose.onNodeWithTag("sortDirection").performClick()
        assertBefore("ete", "alpha")
        assertBefore("alpha", "none")
        selectField("year")
        compose.onNodeWithTag("sortStrategyButton").assertExists()
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("confirm-sortStrategy").assertDoesNotExist()
        compose.onNodeWithTag("sortEntry-LAST").performClick()
        compose.onNodeWithTag("sortStrategy").assertDoesNotExist()
        compose.runOnIdle { assertEquals("START:LAST", savedStrategy) }
        compose.onNodeWithTag("preview-none").assertIsEnabled().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Empty sorting value"))
        repeat(5) {
            compose.onNodeWithTag("randomCard").performClick()
            compose.runOnIdle { assertTrue(opened in setOf("ete","alpha")) }
        }
        compose.onNodeWithTag("preview-none").performClick()
        compose.runOnIdle { assertEquals("none", opened) }
    }

    @Test fun primaryOnlySearchClearsOnSortChangeButMultipleFieldSearchSurvives() {
        openBrowser(withSortableNote())
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("ETE")
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        selectField("year")
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("openAdvancedSearch").performClick()
        compose.onNodeWithTag("advancedText-title").performTextInput("ETE")
        compose.onNodeWithTag("advancedText-review").performScrollTo()
        compose.onNodeWithTag("advancedText-review").performTextInput("First line")
        compose.onNodeWithTag("confirm-advancedSearch").performClick()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("toggleSearch").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"2"))
        selectField("number")
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertEquals("ete", opened) }
    }

    private fun chooseSearchYear2024(rowTag: String) {
        compose.onNodeWithTag(rowTag).performScrollTo().performClick()
        val input = compose.onNodeWithTag("dateYearInput")
        input.performClick()
        input.performTextReplacement("2024")
        input.performImeAction()
        compose.onNodeWithTag("valueChoices").assertDoesNotExist()
    }

    @Test fun dateSearchStopsAfterEachComponentAndCombinesWithAdvancedCriteria() {
        val extra = CardEntity("other", "films", 4)
        val values = initial.values.filterNot { it.fieldId == "year" } + listOf(
            FieldValueEntity("ete", "year", "films", textValue = "2024-01-02"),
            FieldValueEntity("alpha", "year", "films", textValue = "2024-02-01"),
            FieldValueEntity("other", "year", "films", textValue = "2024-03-01"),
            FieldValueEntity("other", "title", "films", textValue = "Other"),
            FieldValueEntity("other", "rating", "films", choiceOptionId = "s"),
            FieldValueEntity("none", "rating", "films", choiceOptionId = "s"),
            FieldValueEntity("ete", "review", "films", textValue = "Café mystery"),
            FieldValueEntity("alpha", "review", "films", textValue = "Cafe mystery"),
            FieldValueEntity("none", "review", "films", textValue = "Cafe mystery"),
            FieldValueEntity("other", "review", "films", textValue = "Another note"))
        openBrowser(initial.copy(cards = initial.cards + extra, values = values))
        selectField("year")
        quickSearch()
        compose.onNodeWithTag("dateSearchLower").performScrollTo().performClick()
        chooseSearchYear2024("dateComponent-search-date-0-YEAR")
        compose.onNodeWithTag("confirmDateEntry").assertExists()
        compose.onNodeWithTag("dateComponent-search-date-0-MONTH").performScrollTo().performClick()
        compose.onNodeWithTag("valueChoice-1").performClick()
        compose.onNodeWithTag("valueChoices").assertDoesNotExist()
        compose.onNodeWithTag("dateComponent-search-date-0-DAY").performScrollTo()
            .assertTextContains("-", substring = true)
        // Confirming a preselected month must also return without opening Day.
        compose.onNodeWithTag("dateComponent-search-date-0-MONTH").performScrollTo().performClick()
        compose.onNodeWithTag("confirmValueChoice").performClick()
        compose.onNodeWithTag("valueChoices").assertDoesNotExist()
        compose.onNodeWithTag("confirmDateEntry").performClick()
        compose.onNodeWithTag("confirm-dateSearch").performClick()
        compose.onNodeWithTag("searchCount").assertTextEquals("Matches: 3 / 4 cards")
        compose.onNodeWithTag("openAdvancedSearch").performClick()
        compose.onNodeWithTag("advancedField-rating").performScrollTo().performClick()
        selectChoice("s")
        compose.onNodeWithTag("advancedText-review").performScrollTo().performTextInput("CAFE")
        compose.onNodeWithTag("confirm-advancedSearch").performClick()
        compose.onNodeWithTag("toggleSearch").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "3"))
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("preview-other").assertDoesNotExist()
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertEquals("ete", opened) }
    }

    @Test fun periodSearchStopsAtOverviewAndTwoPartSortingStaysStaged() {
        val filming = FieldEntity("filming", "films", "Filming", "filming", "PERIOD", 6, true)
        openBrowser(initial.copy(fields = initial.fields + filming, values = initial.values + listOf(
            FieldValueEntity("ete", "filming", "films", textValue = "2024-02:2024-05"),
            FieldValueEntity("alpha", "filming", "films", textValue = "2000:2001"))))
        selectField("filming")
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortAxis-END").performScrollTo().performClick()
        compose.onNodeWithTag("cancel-sortStrategy").performClick()
        compose.runOnIdle { assertEquals("DEFAULT", savedStrategy) }
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortAxis-DURATION").performScrollTo().performClick()
        compose.onNodeWithTag("sortEntry-MAXIMUM").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-sortStrategy").assertExists()
        compose.runOnIdle { assertEquals("DEFAULT", savedStrategy) }
        compose.onNodeWithTag("confirm-sortStrategy").performClick()
        compose.runOnIdle { assertEquals("DURATION:MAXIMUM", savedStrategy) }

        quickSearch()
        compose.onNodeWithTag("periodSearchInterval").performScrollTo().performClick()
        chooseSearchYear2024("periodComponent-search-period-0-start-YEAR")
        compose.onNodeWithTag("confirmPeriodEntry").assertIsNotEnabled()
        compose.onNodeWithTag("periodComponent-search-period-0-start-MONTH").performScrollTo().performClick()
        compose.onNodeWithTag("valueChoice-1").performClick()
        compose.onNodeWithTag("valueChoices").assertDoesNotExist()
        compose.onNodeWithTag("periodEnd-search-period-0").performClick()
        chooseSearchYear2024("periodComponent-search-period-0-end-YEAR")
        compose.onNodeWithTag("confirmPeriodEntry").assertIsEnabled()
        compose.onNodeWithTag("periodComponent-search-period-0-end-MONTH").performScrollTo().performClick()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-3"))
        compose.onNodeWithTag("valueChoice-3").performClick()
        compose.onNodeWithTag("valueChoices").assertDoesNotExist()
        compose.onNodeWithTag("confirmPeriodEntry").assertIsEnabled().performClick()
        compose.onNodeWithTag("periodRelation-OVERLAPS").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("confirm-periodSearch").performClick()
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
    }

    @Test fun unknownAddedCardsStayMutedClickableAndOutsideRandom() {
        openBrowser(initial.copy(cards = initial.cards.map { if (it.id == "none") it.copy(addedAt = null) else it }))
        selectField(ADDED_SORT)
        val unknown = compose.onNodeWithTag("preview-none")
        val muted = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Empty sorting value")
        assertBefore("alpha", "ete")
        assertBefore("ete", "none")
        unknown.assertIsEnabled().assert(muted)
        compose.onNodeWithTag("sortDirection").performClick()
        assertBefore("ete", "alpha")
        assertBefore("alpha", "none")
        unknown.assertIsEnabled().assert(muted)
        repeat(5) {
            compose.onNodeWithTag("randomCard").performClick()
            compose.runOnIdle { assertTrue(opened in setOf("alpha", "ete")) }
        }
        unknown.performClick()
        compose.runOnIdle { assertEquals("none", opened) }
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("No date")
        compose.onNodeWithTag("randomCard").assertIsNotEnabled()
        unknown.assertIsEnabled().assert(muted)
        selectField("title")
        unknown.assertIsEnabled().assert(!muted)
        compose.onNodeWithTag("randomCard").assertIsEnabled()
    }

    @Test fun multiDeletionSelectsWithoutOpeningAndKeepsZeroCount() {
        openBrowser()
        compose.onNodeWithTag("preview-alpha").performTouchInput { longClick() }
        compose.onNodeWithTag("selectedCardCount").assertTextEquals("1")
        compose.onNodeWithTag("sortCards").assertDoesNotExist()
        compose.onNodeWithTag("randomCard").assertDoesNotExist()
        compose.onNodeWithTag("resetBrowsing").assertDoesNotExist()
        compose.onNodeWithTag("preview-alpha").performClick()
        compose.onNodeWithTag("selectedCardCount").assertTextEquals("0")
        compose.onNodeWithTag("deleteSelectedCards").assertIsNotEnabled()
        compose.onNodeWithTag("preview-alpha").performClick()
        compose.onNodeWithTag("preview-ete").performClick()
        compose.onNodeWithTag("selectedCardCount").assertTextEquals("2")
        compose.onNodeWithTag("deleteSelectedCards").performClick()
        compose.onNodeWithTag("deleteSelected-alpha").assertTextEquals("Alpha")
        compose.onNodeWithTag("deleteSelected-ete").assertTextEquals("Été")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("selectedCardCount").assertTextEquals("2")
        compose.runOnIdle { assertTrue(deletedIds.isEmpty()); assertNull(opened) }
        compose.onNodeWithTag("deleteSelectedCards").performClick()
        compose.onNodeWithTag("confirmDeleteSelectedCards").performClick()
        compose.runOnIdle { assertEquals(setOf("alpha", "ete"), deletedIds) }
        compose.onNodeWithTag("preview-none").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("sortCards").assertExists()
    }

    @Test fun deletionMenuEntersAtZeroAndBackRestoresBrowsing() {
        openBrowser()
        compose.onNodeWithContentDescription("Collection menu").performClick()
        compose.onNodeWithText("Delete cards").performClick()
        compose.onNodeWithTag("selectedCardCount").assertTextEquals("0")
        compose.onNodeWithTag("deleteSelectedCards").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("sortCards").assertExists()
        compose.runOnIdle { assertEquals(0, backRequests); assertTrue(deletedIds.isEmpty()) }
    }

    @Test fun openingPreviewCapturesAllVisibleIdsIncludingMuted() {
        openBrowser()
        selectField("year")
        compose.onNodeWithTag("preview-alpha").performClick()
        compose.runOnIdle {
            assertEquals("alpha", opened)
            assertEquals(listOf("ete", "alpha", "none"), openedOrder)
        }
    }


    @Test fun relativeDateSortKeepsFullPreviewsAndMutesOnlyIneligibleCards() {
        val data = initial.copy(values = initial.values.map {
            when {
                it.cardId == "ete" && it.fieldId == "year" -> it.copy(textValue = "9000,9002,9000")
                it.cardId == "alpha" && it.fieldId == "year" -> it.copy(textValue = "9001,1900")
                else -> it
            }
        })
        openBrowser(data)
        selectField("year")
        fun choose(entry: String) {
            compose.onNodeWithTag("sortStrategyButton").performClick()
            compose.onNodeWithTag("sortEntry-$entry").performScrollTo().performClick()
            compose.onNodeWithTag("sortStrategy").assertDoesNotExist()
            compose.runOnIdle { assertEquals("START:$entry", savedStrategy) }
        }
        val muted = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Empty sorting value")
        val noPastDate = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "No qualifying past date")
        val direction = compose.onNodeWithTag("sortDirection")
        choose("FUTURE")
        direction.assertContentDescriptionEquals("Closest first. Reverse order")
        compose.onNodeWithTag("sortArrowDown", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("sortValueCount").assertTextEquals("2 / 3 cards")
        assertBefore("ete", "alpha")
        assertBefore("alpha", "none")
        assertCompleteNote("sortPreview-ete", "9000\n9002\n9000")
        direction.performClick()
        direction.assertContentDescriptionEquals("Farthest first. Reverse order")
        compose.onNodeWithTag("sortArrowUp", useUnmergedTree = true).assertExists()
        assertBefore("alpha", "ete")
        assertBefore("ete", "none")
        choose("PAST")
        compose.onNodeWithTag("sortValueCount").assertTextEquals("1 / 3 cards")
        assertBefore("alpha", "ete")
        compose.onNodeWithTag("preview-ete").assertIsEnabled().assert(noPastDate)
        compose.onNodeWithTag("preview-none").assertIsEnabled().assert(muted)
        assertCompleteNote("sortPreview-ete", "9000\n9002\n9000")
        repeat(3) {
            compose.onNodeWithTag("randomCard").performClick()
            compose.runOnIdle { assertEquals("alpha", opened) }
        }
        compose.onNodeWithTag("preview-ete").performClick()
        compose.runOnIdle { assertEquals("ete", opened); assertEquals(3, openedOrder.size) }
        compose.onNodeWithTag("sortStrategyButton").performClick()
        compose.onNodeWithTag("sortEntry-MINIMUM").performScrollTo().performClick()
        compose.onNodeWithTag("preview-ete").assertIsEnabled().assert(!noPastDate).assert(!muted)
    }

    @Test fun changedContentCannotReuseRestoredBulkDeletionConfirmation() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        var version by mutableStateOf("profile/old")
        var data by mutableStateOf(initial)
        restoration.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CollectionScreen(data, onBack = {}, onArchive = {}, onDelete = {}, onRemoved = {},
                    collections = emptyList(), onEdit = {}, onRename = {}, onRenamed = {}, searchToken = null,
                    onSearchChange = {}, listState = rememberLazyListState(), searchExpanded = false,
                    onSearchExpandedChange = {}, onSort = { _, _, _, _ -> }, onSorted = {},
                    onDeleteCards = { ids -> deletedIds = ids }, confirmationStamp = version)
            } }
        }
        compose.onNodeWithTag("preview-alpha").performTouchInput { longClick() }
        compose.onNodeWithTag("deleteSelectedCards").performClick()
        compose.onNodeWithTag("confirmDeleteSelectedCards").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("confirmDeleteSelectedCards").assertExists()
        compose.runOnIdle {
            version = "profile/new"
            data = data.copy(values = data.values.map { if (it.cardId == "alpha" && it.fieldId == data.primaryField().id)
                it.copy(textValue = "Alpha updated") else it })
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Content changed").assertIsDisplayed()
        compose.onNodeWithTag("confirmDeleteSelectedCards").assertDoesNotExist()
        compose.runOnIdle { assertTrue(deletedIds.isEmpty()) }
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("selectedCardCount").assertTextEquals("1")
        compose.onNodeWithTag("deleteSelectedCards").performClick()
        compose.onNodeWithTag("deleteSelected-alpha").assertTextEquals("Alpha updated")
        compose.onNodeWithTag("confirmDeleteSelectedCards").performClick()
        compose.runOnIdle { assertEquals(setOf("alpha"), deletedIds) }
    }

    @Test fun archivedDeletionMustBeReconfirmedAfterHiddenContentChanges() {
        var stamp by mutableStateOf("profile/old")
        var deleted: String? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                ArchivedCollectionsScreen(listOf(CollectionSummary("archive", "Archived library", "archived library", true, 1)),
                    onBack = {}, onRestore = {}, onDelete = { deleted = it }, onRestored = {}, confirmationStamp = stamp)
            } }
        }
        compose.onNodeWithTag("deleteArchived-archive").performClick()
        compose.onNodeWithTag("confirmArchivedAction").assertExists()
        compose.runOnIdle { stamp = "profile/new" }
        compose.onNodeWithText("Content changed").assertIsDisplayed()
        compose.onNodeWithTag("confirmArchivedAction").assertDoesNotExist()
        compose.runOnIdle { assertNull(deleted) }
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("deleteArchived-archive").performClick()
        compose.onNodeWithTag("confirmArchivedAction").performClick()
        compose.runOnIdle { assertEquals("archive", deleted) }
    }

}
