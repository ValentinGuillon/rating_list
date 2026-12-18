package com.valenting.ratinglist.ui.screens.collection

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.ItemStatus
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CollectionBrowsingTest {
    @get:Rule val compose = createComposeRule()
    private var opened: String? = null
    private var savedSort: Triple<String, Boolean, ItemStatus?>? = null
    private val initial = CollectionSnapshot(
        CollectionEntity("films", "Films", "films", sortFieldId = "title", secondaryFieldId = "rating"),
        listOf(FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true),
            FieldEntity("rating", "films", "Rating", "rating", "RATING", 1, true),
            FieldEntity("year", "films", "Release", "release", "YEAR", 2, true),
            FieldEntity("review", "films", "Review", "review", "LONG_TEXT", 3, false),
            FieldEntity("status", "films", "Status", "status", "STATUS", 4, true)),
        listOf(CardEntity("ete", "films", "Été", "été"), CardEntity("alpha", "films", "Alpha", "alpha"),
            CardEntity("none", "films", "No date", "no date")),
        listOf(FieldValueEntity("ete", "year", "films", firstYear = 2024),
            FieldValueEntity("alpha", "year", "films", firstYear = 2000),
            FieldValueEntity("ete", "rating", "films", ratingOptionId = "s"),
            FieldValueEntity("ete", "status", "films", statusValue = "ONGOING"),
            FieldValueEntity("alpha", "status", "films", statusValue = "COMPLETED")),
        listOf(RatingOptionEntity("s", "rating", "S", "s", 0)))

    private fun openBrowser() {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    var data by remember { mutableStateOf(initial) }
                    var query by remember { mutableStateOf("") }
                    var expanded by remember { mutableStateOf(false) }
                    CollectionScreen(data, onBack = {}, onArchive = {}, onDelete = {}, onRemoved = {},
                        collections = emptyList(), onEdit = {}, onRename = {}, onRenamed = {},
                        onOpenCard = { opened = it }, query = query, onQueryChange = { query = it },
                        listState = rememberLazyListState(), searchExpanded = expanded,
                        onSearchExpandedChange = { expanded = it }, onSort = { field, reverse, status ->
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
        compose.runOnIdle { assertEquals(Triple("year", false, null), savedSort) }
        compose.onNodeWithTag("preview-none").assertDoesNotExist()
        compose.onNodeWithTag("sortCards").performClick()
        compose.onNodeWithTag("sortDirection").performClick()
        compose.onNodeWithTag("sortOptions").assertDoesNotExist()
        compose.runOnIdle { assertEquals(Triple("year", true, null), savedSort) }
        compose.onNodeWithText("Release: 2024").assertExists()
        compose.onNodeWithText("S").assertExists()
        val first = compose.onNodeWithTag("preview-ete").getUnclippedBoundsInRoot().top
        val second = compose.onNodeWithTag("preview-alpha").getUnclippedBoundsInRoot().top
        assertTrue(first < second)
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
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").performTextInput("none")
        compose.onNodeWithTag("randomCard").assertIsNotEnabled()
        compose.onNodeWithTag("toggleSearch").performClick()
        compose.onNodeWithTag("searchCards").assertDoesNotExist()
        compose.onNodeWithTag("preview-ete").assertExists()
    }

}
