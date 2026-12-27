package com.valenting.ratinglist.ui.screens.collection

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.NumberValues
import com.valenting.ratinglist.domain.ExactNumber
import com.valenting.ratinglist.domain.TagValues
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
    private var savedSort: Triple<String, Boolean, String?>? = null
    private var sortRequests = 0
    private var backRequests = 0
    private var addRequests = 0
    private val initial = CollectionSnapshot(
        CollectionEntity("films", "Films", "films", sortFieldId = "title", secondaryFieldId = "rating"),
        listOf(FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true),
            FieldEntity("rating", "films", "Rating", "rating", "CHOICE", 1, true),
            FieldEntity("year", "films", "Release", "release", "DATE", 2, true),
            FieldEntity("review", "films", "Review", "review", "LONG_TEXT", 3, false),
            FieldEntity("status", "films", "Status", "status", "CHOICE", 4, true),
            FieldEntity("number", "films", "Number", "number", "NUMBER", 5, true)),
        listOf(CardEntity("ete", "films"), CardEntity("alpha", "films"), CardEntity("none", "films")),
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
                            val tagSort = data.fields.single { it.id == field }.type == FieldType.TAGS.name
                            data = data.copy(collection = data.collection.copy(sortFieldId = field, descending = reverse,
                                sortChoiceId = status.takeUnless { tagSort }, sortTagKeys = status.takeIf { tagSort }))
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

    @Test fun resetRestoresPrimaryDefaultAndClearsSearchAndChoice() {
        openBrowser()
        compose.onNodeWithTag("resetBrowsing").assertIsNotEnabled()
        compose.onNodeWithTag("sortValueCount").assertDoesNotExist()
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortChoiceId-status-ONGOING"))
        compose.onNodeWithTag("sortChoiceId-status-ONGOING").performClick()
        compose.onNodeWithTag("sortDirection").performClick()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("ETE")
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
        compose.onNodeWithTag("searchCards").assertIsFocused()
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

    private fun assertCompleteNote(tag: String, expected: String = completeNote, mustWrap: Boolean = false) {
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
        assertCompleteNote("secondaryNotePreview-ete")
        compose.onNodeWithTag("sortPreview-ete", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Review: $completeNote").assertDoesNotExist()
    }

    @Test fun choiceFilterAndClosingSearchRestoreTheExpectedSet() {
        openBrowser()
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortChoiceId-status-ONGOING"))
        compose.onNodeWithTag("sortChoiceId-status-ONGOING").performClick()
        compose.runOnIdle { assertEquals(Triple("status", false, "ONGOING"), savedSort) }
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("status", true, "ONGOING"), savedSort) }
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("none")
        compose.onNodeWithTag("randomCard").assertIsNotEnabled()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("preview-ete").assertExists()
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
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("completed")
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
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortTagPicker-tags"))
        compose.onNodeWithTag("sortTagPicker-tags").performClick()
        compose.onNodeWithTag("tagFilterOptions").performScrollToNode(hasTestTag("tagFilterOption-Horror"))
        compose.onNodeWithTag("tagFilterOption-Horror").performClick()
        compose.onNodeWithTag("tagFilterOptions").performScrollToNode(hasTestTag("tagFilterOption-Comedy"))
        compose.onNodeWithTag("tagFilterOption-Comedy").performClick()
        compose.onNodeWithTag("applyTagFilter").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", false, TagValues.filterToken(setOf("Horror", "Comedy"))), savedSort) }
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortTagPicker-tags"))
        compose.onNodeWithTag("sortTagPicker-tags").performClick()
        compose.onNodeWithTag("tagFilterAny").assertIsSelected()
        compose.onNodeWithTag("tagFilterAll").performClick().assertIsSelected()
        compose.onNodeWithTag("applyTagFilter").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", false, "\nALL\nComedy\nHorror"), savedSort) }
        compose.onNodeWithTag("preview-ete").assertExists()
        compose.onNodeWithTag("preview-alpha").assertDoesNotExist()
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertEquals("ete", opened) }
        compose.onNodeWithTag("sortDirection").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", true, "\nALL\nComedy\nHorror"), savedSort) }
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortOptions").performScrollToNode(hasTestTag("sortTagPicker-tags"))
        compose.onNodeWithTag("sortTagPicker-tags").performClick()
        compose.onNodeWithTag("tagFilterAll").assertIsSelected()
        compose.onNodeWithTag("tagFilterAny").performClick()
        compose.onNodeWithTag("applyTagFilter").performClick()
        compose.runOnIdle { assertEquals(Triple("tags", true, "\nANY\nComedy\nHorror"), savedSort) }
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("resetBrowsing").performClick()
        compose.onNodeWithTag("preview-none").assertExists()
        compose.runOnIdle { assertEquals(Triple("title", false, null), savedSort) }
    }

    @Test fun durationPrimarySearchUsesVisibleUnitsAndRandomRespectsResults() {
        val data = initial.copy(fields = initial.fields + FieldEntity("duration", "films", "Duration", "duration", "DURATION", 6, true),
            values = initial.values + listOf(FieldValueEntity("ete", "duration", "films", textValue = "::::135:"),
                FieldValueEntity("alpha", "duration", "films", textValue = ":::2:15:")))
        openBrowser(data.withPrimary("duration"))
        compose.onNodeWithTag("primaryPreview-ete", useUnmergedTree = true).assertTextEquals("135 minutes")
        compose.onNodeWithTag("primaryPreview-alpha", useUnmergedTree = true).assertTextEquals("2 hours, 15 minutes")
        compose.onNodeWithTag("primaryPreview-none", useUnmergedTree = true).assertTextEquals("-")
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("hours")
        compose.onNodeWithTag("preview-alpha").assertExists()
        compose.onNodeWithTag("preview-ete").assertDoesNotExist()
        compose.onNodeWithTag("randomCard").performClick()
        compose.runOnIdle { assertEquals("alpha", opened) }
        compose.onNodeWithTag("resetBrowsing").performClick()
        compose.onNodeWithTag("preview-none").assertExists()
    }

}
