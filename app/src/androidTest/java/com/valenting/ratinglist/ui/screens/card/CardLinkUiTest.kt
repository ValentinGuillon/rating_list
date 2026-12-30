package com.valenting.ratinglist.ui.screens.card

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.CardEntity
import com.valenting.ratinglist.data.local.CollectionEntity
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardLinkUiTest {
    @get:Rule val compose = createComposeRule()
    private val opened = mutableListOf<String>()
    private val edited = mutableListOf<String>()
    private val swiped = mutableListOf<Boolean>()
    private val handler = object : UriHandler {
        override fun openUri(uri: String) { opened += uri }
    }

    private fun open(value: String, type: String): (String) -> Unit {
        val card = CardEntity("existing", "films")
        val snapshot = CollectionSnapshot(
            CollectionEntity("films", "Films", "films"),
            listOf(FieldEntity("title", "films", "Title", "title", type, 0, true, true)),
            listOf(card), listOf(FieldValueEntity(card.id, "title", "films", textValue = value)), emptyList(),
        )
        val data = mutableStateOf(snapshot)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CompositionLocalProvider(LocalUriHandler provides handler) {
                        CardViewScreen(data.value, card, {}, {}, {}, {},
                            onQuickEdit = { edited += it }, onSwipe = { swiped += it })
                    }
                }
            }
        }
        return { next -> data.value = snapshot.copy(values = listOf(snapshot.values.single().copy(textValue = next))) }
    }

    private fun textNode() = compose.onNodeWithTag("cardViewText-title", useUnmergedTree = true).assertIsDisplayed()

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> assertTrue(action(results)) }
        return results.single()
    }

    private fun SemanticsNodeInteraction.tapAt(index: Int) {
        val position = layout().getBoundingBox(index).center
        performTouchInput { click(position) }
    }

    @Test fun textLinkOpensWithoutQuickEditAndOrdinaryTextStillDoubleTaps() {
        val value = "Read the original page: https://example.com"
        open(value, "TEXT")
        val text = textNode()
        assertEquals(value, text.layout().layoutInput.text.text)
        text.tapAt(value.indexOf("https://") + 8)
        compose.runOnIdle {
            assertEquals(listOf("https://example.com"), opened)
            assertTrue(edited.isEmpty())
        }
        val ordinaryText = text.layout().getBoundingBox(2).center
        text.performTouchInput { doubleClick(ordinaryText) }
        compose.runOnIdle {
            assertEquals(listOf("title"), edited)
            assertEquals(1, opened.size)
        }
    }

    @Test fun notepadLinksKeepLineBreaksAndRefreshWithSavedContent() {
        val value = "First: www.example.org\nSecond: http://example.net/a"
        val refresh = open(value, "LONG_TEXT")
        val text = textNode()
        assertEquals(value, text.layout().layoutInput.text.text)
        text.tapAt(value.indexOf("www.") + 5)
        text.tapAt(value.indexOf("http://") + 7)
        compose.runOnIdle {
            assertEquals(listOf("https://www.example.org", "http://example.net/a"), opened)
            assertTrue(edited.isEmpty())
            refresh("Changed: https://example.com/new")
        }
        compose.waitForIdle()
        val refreshed = textNode()
        val annotated = refreshed.layout().layoutInput.text
        assertEquals("Changed: https://example.com/new", annotated.text)
        assertEquals(listOf("https://example.com/new"), annotated.getLinkAnnotations(0, annotated.length)
            .map { (it.item as LinkAnnotation.Url).url })
        refreshed.tapAt(annotated.text.indexOf("https://") + 8)
        compose.runOnIdle { assertEquals("https://example.com/new", opened.last()); assertTrue(edited.isEmpty()) }
    }

    @Test fun horizontalSwipeBeginningOnLinkDoesNotOpenIt() {
        val value = "https://example.com/long-page"
        open(value, "TEXT")
        val text = textNode()
        val layout = text.layout()
        // Choose a point on a glyph well inside the right half of the first line.
        val firstLineEnd = layout.getLineEnd(0, visibleEnd = true)
        val index = (firstLineEnd - 2).coerceAtLeast(0)
        val start = layout.getBoundingBox(index).center
        text.performTouchInput { swipe(start, Offset(1f, start.y), durationMillis = 300) }
        compose.runOnIdle {
            assertEquals(listOf(true), swiped)
            assertTrue(opened.isEmpty())
            assertTrue(edited.isEmpty())
        }
    }
}
