package com.valenting.ratinglist.ui.screens.card

import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.FieldValue
import com.valenting.ratinglist.domain.ImageValues
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.screens.collection.CardPreviewContent
import com.valenting.ratinglist.ui.theme.RatingListTheme
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageFieldUiTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var root: File
    private lateinit var store: ImageBlobStore
    private lateinit var hashes: List<String>
    @Before fun setup() {
        root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, CollectionRules.newId())
        store = ImageBlobStore(File(root, "originals"), File(root, "drafts"), AndroidImageStorage::validate)
        val draft = CollectionRules.newId()
        hashes = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, Color.CYAN).map { stageSyntheticImage(store, draft, it) }
        store.install(hashes.toSet(), draft); store.discard(draft)
    }
    @After fun cleanup() { root.deleteRecursively() }

    private fun gifBadgeInside(tag: String) = hasTestTag("gifBadge") and hasAnyAncestor(hasTestTag(tag))

    @Test fun previewUsesFirstImageAndCountInsteadOfSecondaryBadge() {
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    CardPreviewContent("one", "Title", "Images", "", false, false, secondaryImages = hashes)
                }
            } }
        }
        compose.onNodeWithTag("secondaryPreview-one").assertExists()
        compose.onNodeWithTag("secondaryBadge-one").assertDoesNotExist()
        compose.onNodeWithText("+4").assertExists()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Image 1 / 5", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Image 2 / 5", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun detailThumbnailOpensCorrectGalleryEntry() {
        var selected by mutableStateOf<Int?>(null)
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageDetailPanel(hashes, true, { selected = it }, null)
                    selected?.let { ImageGallery("Images", hashes, it) { selected = null } }
                }
            } }
        }
        compose.onNodeWithTag("detailImage-2").performClick()
        compose.runOnIdle { assertEquals(2, selected) }
        val main = compose.onNodeWithTag("imageGalleryMain").getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag("imageGalleryContent").getUnclippedBoundsInRoot()
        assertTrue(kotlin.math.abs((main.left - viewport.left).value) <= 1f)
        assertTrue(kotlin.math.abs((main.right - viewport.right).value) <= 1f)
        compose.onNodeWithText("Image 3 / 5").assertExists()
        compose.onNodeWithTag("galleryImage-0").performClick()
        compose.onNodeWithText("Image 1 / 5").assertExists()
    }

    @Test fun galleryBlockedSwipesFadeAtTheCorrectEdgeWithoutChangingSelection() {
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) { ImageGallery("Images", hashes.take(2), 0) {} }
            } }
        }
        val main = compose.onNodeWithTag("imageGalleryMain")
        compose.mainClock.autoAdvance = false
        try {
            main.performTouchInput { swipeRight() }
            compose.mainClock.advanceTimeBy(32)
            compose.onNodeWithTag("swipeBoundaryLeft").assertExists()
            compose.onNodeWithText("Image 1 / 2").assertExists()
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithTag("swipeBoundaryLeft").assertDoesNotExist()
            main.performTouchInput { swipeLeft() }
            compose.mainClock.advanceTimeBy(32)
            compose.onNodeWithText("Image 2 / 2").assertExists()
            compose.onNodeWithTag("swipeBoundaryRight").assertDoesNotExist()
            main.performTouchInput { swipeLeft() }
            compose.mainClock.advanceTimeBy(32)
            compose.onNodeWithTag("swipeBoundaryRight").assertExists()
            compose.onNodeWithText("Image 2 / 2").assertExists()
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithTag("swipeBoundaryRight").assertDoesNotExist()
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun animatedDetailMainRetainsSingleAndDoubleTapWhileThumbnailsAreStatic() {
        val draft = CollectionRules.newId()
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val gif = assets.open("animated-test.gif").use { store.stage(draft, it) }
        val secondGif = assets.open("animated-test-second.gif").use { store.stage(draft, it) }
        store.install(setOf(gif, secondGif), draft); store.discard(draft)
        // Observe an immutable action history, including any unexpected callbacks.
        var actions by mutableStateOf(emptyList<String>())
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageDetailPanel(listOf(gif, secondGif), true,
                        { actions = actions + "open:$it" }, { actions = actions + "edit" })
                }
            } }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Image 2 / 2", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(gifBadgeInside("detailImage-0"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(gifBadgeInside("detailImage-1"), useUnmergedTree = true).assertTextEquals("GIF").assertIsDisplayed()
        val main = compose.onNodeWithTag("detailImage-0")
        // A combinedClickable single tap is delivered only after the double-tap
        // timeout. Advancing input event timestamps alone does not await it.
        main.performTouchInput { click() }
        compose.waitUntil(5_000) { actions.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf("open:0"), actions) }
        main.performTouchInput { doubleClick() }
        compose.waitUntil(5_000) { actions.size >= 2 }
        compose.runOnIdle { assertEquals(listOf("open:0", "edit"), actions) }
        compose.onNodeWithTag("detailImage-1").performTouchInput { click() }
        compose.waitUntil(5_000) { actions.size >= 3 }
        compose.runOnIdle { assertEquals(listOf("open:0", "edit", "open:1"), actions) }
    }

    @Test fun gifPreviewIsStaticAndAnimatedGalleryStillAcceptsSwipes() {
        val draft = CollectionRules.newId()
        val gif = InstrumentationRegistry.getInstrumentation().context.assets.open("animated-test.gif").use { store.stage(draft, it) }
        store.install(setOf(gif), draft); store.discard(draft)
        var showGallery by mutableStateOf(false)
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImagePreview(listOf(gif, hashes.first()), Modifier.testTag("gifPreview"))
                    if (showGallery) ImageGallery("Images", listOf(gif, hashes.first()), 0) { showGallery = false }
                }
            } }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(gifBadgeInside("gifPreview"), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNode(gifBadgeInside("gifPreview"), useUnmergedTree = true).assertTextEquals("GIF").assertIsDisplayed()
        compose.onNodeWithTag("additionalImages").assertExists()
        compose.onNodeWithText("+1").assertIsDisplayed()
        compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).assertCountEquals(0)
        compose.runOnIdle { showGallery = true }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.waitUntil(10_000) { compose.onAllNodes(gifBadgeInside("galleryImage-0"), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNode(gifBadgeInside("galleryImage-0"), useUnmergedTree = true).assertTextEquals("GIF").assertIsDisplayed()
        compose.onNode(gifBadgeInside("imageGalleryMain"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("imageGalleryMain").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Image 2 / 2").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("Image 2 / 2") and hasAnyAncestor(hasTestTag("imageGalleryMain")),
                useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        compose.onNode(gifBadgeInside("imageGalleryMain"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(gifBadgeInside("galleryImage-1"), useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("galleryImage-0").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Image 1 / 2").assertExists()
        compose.onNode(gifBadgeInside("imageGalleryMain"), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun gifEditorRowsLabelGifsButNotOtherFormats() {
        val draft = CollectionRules.newId()
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val gif = assets.open("animated-test.gif").use { store.stage(draft, it) }
        val webp = assets.open("animated-test.webp").use { store.stage(draft, it) }
        // Exercise both draft files and already saved originals, whose names are hashes.
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageFieldEditor("images", "Images", listOf(gif, hashes.first(), webp), draft, true, {}, {})
                }
            } }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(gifBadgeInside("imageEntry-images-0"), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNode(gifBadgeInside("imageEntry-images-0"), useUnmergedTree = true).assertTextEquals("GIF").assertIsDisplayed()
        compose.onNodeWithTag("imageEntries-images").performScrollToIndex(2)
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Image 3 / 3", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(gifBadgeInside("imageEntry-images-2"), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("imageEntries-images").performScrollToIndex(1)
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Image 2 / 3", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(gifBadgeInside("imageEntry-images-1"), useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("imageEntries-images").performScrollToIndex(0)
        compose.onNodeWithTag("imageRemove-images-0").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(gifBadgeInside("removeImagePreview"), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNode(gifBadgeInside("removeImagePreview"), useUnmergedTree = true).assertTextEquals("GIF").assertIsDisplayed()
    }

    @Test fun singleFrameGifInAnimationEnabledViewStillShowsBadge() {
        val draft = CollectionRules.newId()
        val gif = InstrumentationRegistry.getInstrumentation().context.assets.open("static-test.gif").use { store.stage(draft, it) }
        store.install(setOf(gif), draft); store.discard(draft)
        compose.setContent {
            RatingListTheme(darkTheme = true) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageDetailPanel(listOf(gif), true, {}, null)
                }
            } }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(gifBadgeInside("detailImage-0"), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNode(gifBadgeInside("detailImage-0"), useUnmergedTree = true).assertTextEquals("GIF").assertIsDisplayed()
        compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun imageReorderingKeepsTheMovedArrowInsideItsOwnViewport() {
        var edited by mutableStateOf(hashes)
        val draft = CollectionRules.newId()
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageFieldEditor("images", "Images", edited, draft, true, {}, { edited = it })
                }
            } }
        }
        compose.onNodeWithTag("imageEntries-images").performScrollToIndex(1)
        val arrow = compose.onNodeWithTag("imageUp-images-2").assertIsDisplayed()
        val before = arrow.getUnclippedBoundsInRoot().top
        arrow.performClick()
        val after = compose.onNodeWithTag("imageUp-images-1").assertIsDisplayed().getUnclippedBoundsInRoot().top
        assertTrue("Image arrow drifted: $before -> $after", kotlin.math.abs((before - after).value) <= 2f)
        compose.runOnIdle { assertEquals(listOf(hashes[0], hashes[2], hashes[1], hashes[3], hashes[4]), edited) }
    }

    @Test fun imageReorderingUsesOuterEditorScrollWhenInnerListReachesItsEnd() {
        val fields = listOf(FieldEntity("images", "c", "Images", "images", "IMAGES", 0, true, true)) +
            List(8) { i -> FieldEntity("other-$i", "c", "Other $i", "other $i", "TEXT", i + 1, true) }
        val data = CollectionSnapshot(CollectionEntity("c", "Images", "images"), fields,
            listOf(CardEntity("card", "c")),
            listOf(FieldValueEntity("card", "images", "c", textValue = ImageValues.encode(hashes))), emptyList())
        var saved: Map<String, FieldValue?> = emptyMap()
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    CardEditorScreen(data, "card", {}, { changes -> saved = changes; "card" }, {}, {})
                }
            } }
        }
        val inner = compose.onNodeWithTag("imageEntries-images")
        inner.performScrollToIndex(4)
        val arrow = compose.onNodeWithTag("imageDown-images-3").assertIsDisplayed()
        val before = arrow.getUnclippedBoundsInRoot().top
        arrow.performClick()
        val after = compose.onNodeWithTag("imageDown-images-4").assertIsDisplayed().getUnclippedBoundsInRoot().top
        assertTrue("Outer scroll did not follow image: $before -> $after", kotlin.math.abs((before - after).value) <= 2f)
        compose.onNodeWithTag("confirmCard").performClick()
        compose.onNodeWithTag("confirmCardChanges").performClick()
        compose.runOnIdle {
            assertEquals(mapOf("images" to FieldValue.Images(listOf(hashes[0], hashes[1], hashes[2], hashes[4], hashes[3]))), saved)
        }
    }

    @Test fun editorReordersAndRemovesOnlyAfterConfirmation() {
        var edited by mutableStateOf(hashes.take(2))
        val draft = CollectionRules.newId()
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageFieldEditor("images", "Images", edited, draft, true, {}, { edited = it })
                }
            } }
        }
        compose.onNodeWithTag("imageDown-images-0").performClick()
        compose.runOnIdle { assertEquals(listOf(hashes[1], hashes[0]), edited) }
        compose.onNodeWithTag("imageRemove-images-0").performClick()
        compose.runOnIdle { assertEquals(2, edited.size) }
        compose.onNodeWithTag("confirmRemoveImage").performClick()
        compose.runOnIdle { assertEquals(listOf(hashes[0]), edited); assertNotNull(store.find(hashes[1])) }
        compose.onNodeWithTag("addImage-images").assertExists()
    }
    @Test fun changingDetailImageListClosesGalleryInsteadOfRetargetingItsIndex() {
        val field = FieldEntity("pictures", "album", "Pictures", "pictures", "IMAGES", 0, true, true)
        val title = FieldEntity("title", "album", "Title", "title", "TEXT", 1, true)
        val card = CardEntity("card", "album", 1)
        var shown by mutableStateOf(CollectionSnapshot(
            CollectionEntity("album", "Album", "album", sortFieldId = field.id), listOf(field, title), listOf(card),
            listOf(FieldValueEntity(card.id, field.id, "album", textValue = ImageValues.encode(hashes.take(3))),
                FieldValueEntity(card.id, title.id, "album", textValue = "Saved card")), emptyList()))
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    CardViewScreen(shown, card, {}, {}, {}, {})
                }
            } }
        }
        compose.onNodeWithTag("detailImage-1").performClick()
        compose.onNodeWithTag("imageGalleryMain").assertExists()
        compose.onNodeWithText("Image 2 / 3").assertExists()
        compose.runOnIdle {
            shown = shown.copy(values = shown.values.map { if (it.fieldId == field.id)
                it.copy(textValue = ImageValues.encode(hashes.take(3).reversed())) else it })
        }
        compose.onNodeWithTag("imageGalleryMain").assertDoesNotExist()
        compose.onNodeWithTag("detailImage-0").performClick()
        compose.onNodeWithText("Image 1 / 3").assertExists()
        compose.runOnIdle { shown = shown.copy(values = shown.values.filterNot { it.fieldId == field.id }) }
        compose.onNodeWithTag("imageGalleryMain").assertDoesNotExist()
        compose.onNodeWithTag("detailImage-0").assertDoesNotExist()
        compose.onNodeWithText("Saved card").assertIsDisplayed()
    }

}
