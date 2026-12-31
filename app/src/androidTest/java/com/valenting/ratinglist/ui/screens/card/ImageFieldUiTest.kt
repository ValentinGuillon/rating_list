package com.valenting.ratinglist.ui.screens.card

import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toPixelMap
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

    /** Check the actual popup anchor in screen coordinates, not only that a
     * menu appeared. Compare the item across popup/activity/dialog roots too:
     * the press must be beside the visible item, allowing Material edge fitting
     * and menu content padding. */
    private fun assertDownloadMenuAt(image: SemanticsNodeInteraction, x: Float, y: Float,
        allowBottomEdgeFit: Boolean = false) {
        val node = image.fetchSemanticsNode()
        val local = Offset(node.size.width * x, node.size.height * y)
        val expected = node.positionOnScreen + local
        image.performTouchInput { longClick(position = local) }
        val item = compose.onNodeWithTag("downloadImage").assertIsDisplayed().fetchSemanticsNode()
        val anchor = compose.onNodeWithTag("downloadMenuAnchor", useUnmergedTree = true)
            .fetchSemanticsNode().positionOnScreen
        assertTrue("Expected anchor at $expected, got $anchor", (expected - anchor).getDistance() <= 3f)
        val start = item.positionOnScreen
        val end = start + Offset(item.size.width.toFloat(), item.size.height.toFloat())
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val margin = 24f * density
        // The thumbnail row is near the bottom of the full-screen dialog.
        // Material3 can move the menu above the anchor to honor its 48 dp
        // vertical window margin. The item itself has another 8 dp of menu
        // padding. Allow this upward fitting only for that edge case, with
        // three pixels for rounding. The exact anchor check above still applies.
        val bottomEdgeMargin = 56f * density + 3f
        val besideVertically = expected.y >= start.y - margin && expected.y <= end.y + margin
        val fittedAbove = allowBottomEdgeFit && expected.y >= end.y &&
            expected.y - end.y <= bottomEdgeMargin
        assertTrue("Menu $start to $end is not beside touch $expected",
            expected.x >= start.x - margin && expected.x <= end.x + margin &&
                (besideVertically || fittedAbove))
    }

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

    @Test fun holdingPreviewImageDoesNotSelectCardAndOrdinaryTapsStillOpen() {
        var opened by mutableStateOf(0)
        var selected by mutableStateOf(0)
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    com.valenting.ratinglist.ui.components.RatingListCard(onClick = { opened++ },
                        onLongClick = { selected++ }) {
                        androidx.compose.foundation.layout.Column {
                            androidx.compose.material3.Text("Select card", Modifier.testTag("previewText"))
                            ImagePreview(hashes, Modifier.testTag("downloadPreview"), onClick = { opened++ })
                        }
                    }
                }
            } }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Image 1 / 5", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val image = compose.onNodeWithTag("downloadPreview", useUnmergedTree = true)
        assertDownloadMenuAt(image, 0.25f, 0.25f)
        compose.runOnIdle { assertEquals(0, opened); assertEquals(0, selected) }
        compose.dismissDownloadMenuWithSystemBack()
        // A second hold at another point must move the menu, not reuse the
        // previous touch or fall back to the image's fixed corner.
        assertDownloadMenuAt(image, 0.65f, 0.7f)
        compose.runOnIdle { assertEquals(0, opened); assertEquals(0, selected) }
        compose.dismissDownloadMenuWithSystemBack()
        compose.onNodeWithTag("downloadImage").assertDoesNotExist()
        image.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, opened); assertEquals(0, selected) }
        compose.onNodeWithTag("previewText", useUnmergedTree = true).performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(1, opened); assertEquals(1, selected) }
        compose.onNodeWithTag("downloadImage").assertDoesNotExist()
    }

    @Test fun holdingGalleryMainAndThumbnailDoesNotZoomOrChangeSelection() {
        val draft = CollectionRules.newId()
        val gif = InstrumentationRegistry.getInstrumentation().context.assets.open("animated-test.gif").use { store.stage(draft, it) }
        store.install(setOf(gif), draft); store.discard(draft)
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) { ImageGallery("Images", listOf(gif, hashes.first()), 0) {} }
            } }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("animatedImage", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        val main = compose.onNodeWithTag("imageGalleryMain")
        val zoomKey = androidx.compose.ui.semantics.SemanticsProperties.StateDescription
        assertDownloadMenuAt(main, 0.2f, 0.3f)
        compose.dismissDownloadMenuWithSystemBack()
        main.assert(SemanticsMatcher.expectValue(zoomKey, "Zoom: 100%"))
        assertDownloadMenuAt(compose.onNodeWithTag("galleryImage-1"), 0.65f, 0.4f,
            allowBottomEdgeFit = true)
        compose.dismissDownloadMenuWithSystemBack()
        compose.onNodeWithTag("galleryImage-0").assertIsSelected()
        main.performTouchInput { doubleClick() }
        main.assert(SemanticsMatcher.expectValue(zoomKey, "Zoom: 200%"))
        assertDownloadMenuAt(main, 0.7f, 0.65f)
        compose.dismissDownloadMenuWithSystemBack()
        main.assert(SemanticsMatcher.expectValue(zoomKey, "Zoom: 200%"))
        main.performTouchInput { doubleClick() }
        main.assert(SemanticsMatcher.expectValue(zoomKey, "Zoom: 100%"))
        main.performTouchInput { swipeLeft() }
        compose.onNodeWithTag("galleryImage-1").assertIsSelected()
    }

    @Test fun editorAndRemovalPreviewExposeDownloadWithoutEditing() {
        val draft = CollectionRules.newId()
        var edited by mutableStateOf(hashes.take(1))
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageFieldEditor("images", "Images", edited, draft, true, {}, { edited = it })
                }
            } }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Image 1 / 1", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertDownloadMenuAt(compose.onNodeWithTag("editorImage-images-0"), 0.35f, 0.65f)
        compose.dismissDownloadMenuWithSystemBack()
        compose.onNodeWithTag("imageGalleryContent").assertDoesNotExist()
        compose.onNodeWithTag("imageRemove-images-0").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Image") and hasAnyAncestor(hasTestTag("removeImagePreview")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertDownloadMenuAt(compose.onNodeWithTag("removeImagePreview"), 0.7f, 0.3f)
        compose.dismissDownloadMenuWithSystemBack()
        compose.onNodeWithTag("confirmRemoveImage").assertExists()
        compose.runOnIdle { assertEquals(hashes.take(1), edited) }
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
        compose.onNodeWithTag("galleryImage-2").assertIsSelected()
        compose.onNodeWithTag("galleryImage-0").assertIsNotSelected().performClick()
        compose.onNodeWithTag("galleryImage-0").assertIsSelected()
        compose.onNodeWithTag("galleryImage-2").assertIsNotSelected()
        compose.onNodeWithText("Image 1 / 5").assertExists()
    }

    private fun manyGalleryImages(): List<String> {
        val draft = CollectionRules.newId()
        val images = List(32) { stageSyntheticImage(store, draft, Color.rgb(it * 7, 120, 200)) }
        store.install(images.toSet(), draft); store.discard(draft)
        assertEquals(32, images.toSet().size)
        return images
    }

    private fun assertGalleryThumbnailCentered(index: Int, count: Int) {
        compose.onNodeWithText("Image ${index + 1} / $count").assertExists()
        val strip = compose.onNodeWithTag("imageGalleryThumbnails").getUnclippedBoundsInRoot()
        val image = compose.onNodeWithTag("galleryImage-$index").assertIsSelected().assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Thumbnail $index is not centered: $image in $strip",
            kotlin.math.abs((image.left.value + image.right.value - strip.left.value - strip.right.value) / 2f) <= 1f)
    }

    @Test fun galleryThumbnailsFollowInitialSelectionAndSwipesInBothDirections() {
        val images = manyGalleryImages()
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) { ImageGallery("Images", images, 14) {} }
            } }
        }
        assertGalleryThumbnailCentered(14, images.size)
        val main = compose.onNodeWithTag("imageGalleryMain")
        for (index in 15..20) {
            main.performTouchInput { swipeLeft() }
            assertGalleryThumbnailCentered(index, images.size)
        }
        for (index in 19 downTo 16) {
            main.performTouchInput { swipeRight() }
            assertGalleryThumbnailCentered(index, images.size)
        }
    }

    @Test fun galleryThumbnailTapsCenterAndClampAtBothEndsWithoutPreventingManualScroll() {
        val images = manyGalleryImages()
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) { ImageGallery("Images", images, 0) {} }
            } }
        }
        val strip = compose.onNodeWithTag("imageGalleryThumbnails")
        strip.performScrollToIndex(14)
        compose.onNodeWithText("Image 1 / 32").assertExists()
        compose.onNodeWithTag("galleryImage-14").assertIsDisplayed().performTouchInput { click() }
        assertGalleryThumbnailCentered(14, images.size)
        strip.performScrollToIndex(images.lastIndex)
        compose.onNodeWithText("Image 15 / 32").assertExists()
        val last = compose.onNodeWithTag("galleryImage-${images.lastIndex}")
        last.performTouchInput { click() }.assertIsSelected()
        compose.onNodeWithText("Image 32 / 32").assertExists()
        assertTrue(kotlin.math.abs((last.getUnclippedBoundsInRoot().right - strip.getUnclippedBoundsInRoot().right).value) <= 1f)
        strip.performScrollToIndex(0)
        compose.onNodeWithText("Image 32 / 32").assertExists()
        val first = compose.onNodeWithTag("galleryImage-0")
        first.performTouchInput { click() }.assertIsSelected()
        compose.onNodeWithText("Image 1 / 32").assertExists()
        assertTrue(kotlin.math.abs((first.getUnclippedBoundsInRoot().left - strip.getUnclippedBoundsInRoot().left).value) <= 1f)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun gallerySelectionUnderlineContrastsInBothThemes() {
        var dark by mutableStateOf(false)
        compose.setContent {
            RatingListTheme(darkTheme = dark) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) {
                    ImageGallery("Images", hashes.take(2), 0) {}
                }
            } }
        }
        fun assertUnderline(index: Int, expected: ComposeColor) {
            // The marker is the bottom 2 dp of the selectable thumbnail.
            val pixels = compose.onNodeWithTag("galleryImage-$index").captureToImage().toPixelMap()
            val actual = pixels[pixels.width / 2, pixels.height - 1]
            assertTrue("Unexpected underline for image $index in dark=$dark: $actual",
                kotlin.math.abs(actual.red - expected.red) < 0.025f &&
                    kotlin.math.abs(actual.green - expected.green) < 0.025f &&
                    kotlin.math.abs(actual.blue - expected.blue) < 0.025f)
        }
        assertUnderline(0, ComposeColor(0xFF3D2B13))
        assertUnderline(1, ComposeColor(0xFFFFF0C2))
        compose.onNodeWithTag("galleryImage-1").performClick().assertIsSelected()
        assertUnderline(0, ComposeColor(0xFFFFF0C2))
        assertUnderline(1, ComposeColor(0xFF3D2B13))
        compose.runOnIdle { dark = true }
        assertUnderline(0, ComposeColor(0xFF2C2116))
        assertUnderline(1, ComposeColor(0xFFFFCB05))
    }

    @Test fun galleryDoubleTapZoomsAndResetsWithoutChangingImage() {
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                CompositionLocalProvider(LocalImageStore provides store) { ImageGallery("Images", hashes.take(2), 0) {} }
            } }
        }
        val main = compose.onNodeWithTag("imageGalleryMain")
        val zoomKey = androidx.compose.ui.semantics.SemanticsProperties.StateDescription
        fun assertZoom(percent: Int) {
            main.assert(SemanticsMatcher.expectValue(zoomKey, "Zoom: $percent%"))
        }
        assertZoom(100)
        main.performTouchInput { doubleClick() }
        assertZoom(200)
        main.performTouchInput { swipeLeft() }
        assertZoom(200)
        compose.onNodeWithTag("galleryImage-0").assertIsSelected()
        main.performTouchInput { doubleClick() }
        assertZoom(100)
        main.performTouchInput { swipeLeft() }
        compose.onNodeWithTag("galleryImage-1").assertIsSelected()
        assertZoom(100)
        main.performTouchInput { doubleClick() }
        assertZoom(200)
        compose.onNodeWithTag("galleryImage-0").performClick()
        assertZoom(100)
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
        main.performTouchInput { longClick() }
        compose.onNodeWithTag("downloadImage").assertIsDisplayed()
        compose.dismissDownloadMenuWithSystemBack()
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
        val main = compose.onNodeWithTag("imageGalleryMain")
        val zoomKey = androidx.compose.ui.semantics.SemanticsProperties.StateDescription
        main.performTouchInput { doubleClick() }
        main.assert(SemanticsMatcher.expectValue(zoomKey, "Zoom: 200%"))
        main.performTouchInput { doubleClick() }
        main.assert(SemanticsMatcher.expectValue(zoomKey, "Zoom: 100%"))
        main.performTouchInput { swipeLeft() }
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
