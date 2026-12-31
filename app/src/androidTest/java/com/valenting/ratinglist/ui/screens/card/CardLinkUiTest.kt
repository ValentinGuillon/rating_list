package com.valenting.ratinglist.ui.screens.card

import android.content.ClipboardManager
import android.content.ClipData
import android.view.ViewConfiguration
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
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.local.CardEntity
import com.valenting.ratinglist.data.local.CollectionEntity
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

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

    private fun SemanticsNodeInteraction.holdAt(index: Int) {
        val position = layout().getBoundingBox(index).center
        performTouchInput { longClick(position, ViewConfiguration.getLongPressTimeout().toLong() + 150) }
    }

    @Test fun holdsCopyOnlyTheTouchedLinkAndOrdinaryTextRetainsItsGestures() {
        val value = "First: www.example.org\nSecond: https://example.net/wrapped-long-address"
        val refresh = open(value, "LONG_TEXT")
        val clipboard = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java))
        val text = textNode()
        val sentinel = "rating-list-inline-hold-test"
        compose.runOnIdle { clipboard.setPrimaryClip(ClipData.newPlainText("test", sentinel)) }
        val firstGlyph = value.indexOf("www.") + 5
        val initialLayout = text.layout()
        assertEquals("https://www.example.org", linkAtPosition(initialLayout, cardWebLinks(value),
            initialLayout.getBoundingBox(firstGlyph).center))
        text.holdAt(firstGlyph)
        compose.runOnIdle {
            assertEquals("A held inline link must copy instead of opening or editing (opened=$opened, edited=$edited)",
                "https://www.example.org", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(opened.isEmpty()); assertTrue(edited.isEmpty()); assertTrue(swiped.isEmpty())
        }
        text.holdAt(2)
        compose.runOnIdle {
            assertEquals("https://www.example.org", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(opened.isEmpty()); assertTrue(edited.isEmpty())
        }
        // A hold on the last glyph of the second link must copy the whole
        // destination, not the current visual line or the previous link.
        text.holdAt(value.lastIndex)
        compose.runOnIdle {
            assertEquals("https://example.net/wrapped-long-address", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(opened.isEmpty()); assertTrue(edited.isEmpty()); assertTrue(swiped.isEmpty())
        }
        text.tapAt(value.indexOf("www.") + 5)
        val ordinary = text.layout().getBoundingBox(2).center
        text.performTouchInput { doubleClick(ordinary) }
        compose.runOnIdle {
            assertEquals(listOf("https://www.example.org"), opened)
            assertEquals(listOf("title"), edited)
            refresh("Changed: https://example.com/new")
        }
        val changed = textNode()
        changed.holdAt("Changed: https://example.com/new".lastIndex)
        compose.runOnIdle {
            assertEquals("https://example.com/new", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(1, opened.size); assertEquals(1, edited.size)
        }
    }

    @Test fun inlineLinkHitTestingUsesTheTouchedVisualGlyphNotTheNearestLink() {
        val value = "First: www.example.org\nSecond: https://example.net/wrapped-long-address!"
        open(value, "LONG_TEXT")
        val layout = textNode().layout()
        val links = cardWebLinks(value)
        assertEquals(2, links.size)
        for (link in links) {
            // Every nonempty glyph box belongs to its own destination, even at
            // the start/end of a line or an exclusive link boundary.
            for (index in link.start until link.end) {
                val box = layout.getBoundingBox(index)
                if (box.width > 0f && box.height > 0f) {
                    assertEquals("Glyph $index", link.url, linkAtPosition(layout, links, box.center))
                }
            }
        }
        assertNull(linkAtPosition(layout, links, layout.getBoundingBox(2).center))
        assertNull(linkAtPosition(layout, links, layout.getBoundingBox(value.lastIndex).center))
        assertNull(linkAtPosition(layout, links, Offset(-1f, 0f)))
        assertNull(linkAtPosition(layout, links, Offset(layout.size.width.toFloat(), 0f)))
    }

    @Test fun inlineLinkCopiesBeforeReleaseAndTheNextFreshTapOpens() {
        val value = "Read https://example.com/held"
        val url = "https://example.com/held"
        open(value, "TEXT")
        val text = textNode()
        val position = text.layout().getBoundingBox(value.indexOf("https://") + 8).center
        val clipboard = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java))
        val copied = AtomicBoolean(false)
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            if (clipboard.primaryClip?.getItemAt(0)?.text?.toString() == url) copied.set(true)
        }
        compose.runOnIdle {
            clipboard.setPrimaryClip(ClipData.newPlainText("test", "rating-list-inline-before-release"))
            clipboard.addPrimaryClipChangedListener(listener)
        }
        try {
            text.performTouchInput { down(position) }
            try {
                compose.waitUntil(timeoutMillis = ViewConfiguration.getLongPressTimeout().toLong() + 5_000) { copied.get() }
                compose.runOnIdle {
                    assertEquals(url, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                    assertTrue(opened.isEmpty()); assertTrue(edited.isEmpty()); assertTrue(swiped.isEmpty())
                }
            } finally { text.performTouchInput { up() } }
            compose.runOnIdle {
                assertTrue(opened.isEmpty()); assertTrue(edited.isEmpty()); assertTrue(swiped.isEmpty())
            }
        } finally { compose.runOnIdle { clipboard.removePrimaryClipChangedListener(listener) } }
        text.performTouchInput { click(position) }
        compose.runOnIdle { assertEquals(listOf(url), opened); assertTrue(edited.isEmpty()) }
    }

    @Test fun horizontalSwipeBeginningOnLinkDoesNotOpenIt() {
        val value = "https://example.com/long-page"
        open(value, "TEXT")
        val text = textNode()
        val layout = text.layout()
        val clipboard = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java))
        val sentinel = "rating-list-swipe-test"
        compose.runOnIdle { clipboard.setPrimaryClip(ClipData.newPlainText("test", sentinel)) }
        // Choose a point on a glyph well inside the right half of the first line.
        val firstLineEnd = layout.getLineEnd(0, visibleEnd = true)
        val index = (firstLineEnd - 2).coerceAtLeast(0)
        val start = layout.getBoundingBox(index).center
        text.performTouchInput { swipe(start, Offset(1f, start.y), durationMillis = 300) }
        compose.runOnIdle {
            assertEquals(listOf(true), swiped)
            assertTrue(opened.isEmpty())
            assertTrue(edited.isEmpty())
            assertEquals(sentinel, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }
    }
}
