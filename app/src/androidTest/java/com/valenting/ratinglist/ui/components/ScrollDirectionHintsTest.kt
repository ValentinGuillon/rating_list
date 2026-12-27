package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.ui.theme.RatingListTheme
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class ScrollDirectionHintsTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var list: LazyListState
    private val count = mutableIntStateOf(10)
    private var backgroundColor = Color.Unspecified
    private var contentColor = Color.Unspecified
    private var markerColor = Color.Unspecified
    private lateinit var scope: CoroutineScope
    private lateinit var scroll: ScrollState
    private var gapOffset = 0

    private fun openList(dark: Boolean, padded: Boolean, spaced: Boolean = false) {
        compose.setContent {
            RatingListTheme(darkTheme = dark) {
                val colors = RatingListTokens.colors
                // Test against two different real surfaces, rather than a fixed overlay colour.
                backgroundColor = if (padded) colors.background else colors.bar
                contentColor = colors.text
                markerColor = colors.muted
                scope = rememberCoroutineScope()
                gapOffset = with(LocalDensity.current) { 40.dp.roundToPx() }
                list = rememberLazyListState()
                Box(Modifier.size(220.dp, 160.dp).background(backgroundColor).testTag("hintViewport")) {
                    RatingListLazyColumn(
                        modifier = Modifier.fillMaxSize().testTag("hintList"),
                        state = list,
                        contentPadding = PaddingValues(horizontal = if (padded) 22.dp else 0.dp),
                        verticalArrangement = Arrangement.spacedBy(if (spaced) 24.dp else 0.dp),
                    ) {
                        items(count.intValue) {
                            Spacer(Modifier.fillMaxWidth().height(if (spaced) 32.dp else 40.dp).background(contentColor))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun near(a: Color, b: Color): Boolean =
        abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue) < 0.18f

    /** Sample the marker independently from the existing fade, even over blank content. */
    private fun assertMarkers(pixels: PixelMap, up: Boolean, down: Boolean,
        bottomBlank: Boolean = false) {
        val x = pixels.width / 2
        val h = pixels.height
        val y = (h * 6f / 160f).toInt().coerceAtLeast(1)
        assertTrue("Top marker follows backward overflow", near(pixels[x, y], if (up) markerColor else contentColor))
        assertTrue("Bottom marker follows forward overflow", near(pixels[x, h - 1 - y],
            if (down) markerColor else if (bottomBlank) backgroundColor else contentColor))
    }

    /** A blank edge lets us distinguish the broad base from the outward-pointing tip. */
    private fun assertTrianglePointsOutward(pixels: PixelMap, top: Boolean) {
        val scale = pixels.height / 160f
        val x = pixels.width / 2 + (4f * scale).toInt().coerceAtLeast(1)
        fun edgeY(dp: Float): Int {
            val offset = (dp * scale).toInt().coerceAtLeast(1)
            return if (top) offset else pixels.height - 1 - offset
        }
        assertTrue("Triangle has a broad base toward the content",
            near(pixels[x, edgeY(8f)], markerColor))
        assertTrue("Triangle narrows toward the scrollable edge",
            near(pixels[x, edgeY(3f)], backgroundColor))
    }

    /** Away from the marker, the fade still reaches the real surrounding background. */
    private fun assertHints(up: Boolean, down: Boolean, fillsViewport: Boolean = true) {
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(up, list.canScrollBackward)
            assertEquals(down, list.canScrollForward)
        }
        val pixels = compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap()
        val x = pixels.width / 3 // Outside the centered marker.
        val h = pixels.height
        val halfDepth = (h * 12f / 160f).toInt().coerceAtLeast(1)
        assertMarkers(pixels, up, down, bottomBlank = !fillsViewport)
        assertTrue("Unfaded interior", near(pixels[x, h / 2], contentColor))
        assertTrue("Top edge", near(pixels[x, 0], if (up) backgroundColor else contentColor))
        assertTrue("Bottom edge", near(pixels[x, h - 1], if (down || !fillsViewport) backgroundColor else contentColor))
        if (up) {
            val mid = pixels[x, halfDepth]
            assertTrue("Top gradient", !near(mid, backgroundColor) && !near(mid, contentColor))
        }
        if (down) {
            val mid = pixels[x, h - 1 - halfDepth]
            assertTrue("Bottom gradient", !near(mid, backgroundColor) && !near(mid, contentColor))
        }
    }

    @Test fun lightScreenFadesOnlyScrollableEdgesAndStopsWhenListFits() {
        openList(dark = false, padded = true)
        assertHints(up = false, down = true)
        compose.onNodeWithTag("hintList").performScrollToIndex(4)
        assertHints(up = true, down = true)
        compose.onNodeWithTag("hintList").performScrollToIndex(9)
        assertHints(up = true, down = false)
        // Content fits with space remaining, including at fractional screen densities.
        compose.runOnIdle { count.intValue = 3 }
        compose.onNodeWithTag("hintList").performScrollToIndex(0)
        assertHints(up = false, down = false, fillsViewport = false)
    }

    @Test fun lazyListMarkersRemainVisibleWhenNoRowCrossesTheEdge() {
        openList(dark = false, padded = true, spaced = true)
        // 32 dp rows separated by 24 dp gaps. Three whole rows fit, leaving a
        // 16 dp empty bottom edge while the next row is entirely offscreen.
        compose.runOnIdle {
            assertTrue(list.canScrollForward)
            assertTrue(!list.canScrollBackward)
        }
        var pixels = compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap()
        assertMarkers(pixels, up = false, down = true)
        assertTrianglePointsOutward(pixels, top = false)
        val y = (pixels.height * 6f / 160f).toInt().coerceAtLeast(1)
        assertTrue("The bottom edge really is blank outside the marker",
            near(pixels[pixels.width / 3, pixels.height - 1 - y], backgroundColor))
        // Stop in the gap after the first row: the upper edge now has no
        // content to fade either, but backward scrolling is still possible.
        compose.runOnIdle { scope.launch { list.scrollToItem(0, gapOffset) } }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(list.canScrollBackward && list.canScrollForward) }
        pixels = compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap()
        assertMarkers(pixels, up = true, down = true)
        assertTrianglePointsOutward(pixels, top = true)
        assertTrue("The top edge really is blank outside the marker",
            near(pixels[pixels.width / 3, y], backgroundColor))
    }

    @Test fun componentScrollerMarkersRemainVisibleAcrossEmptyGaps() {
        compose.setContent {
            RatingListTheme(darkTheme = true) {
                val colors = RatingListTokens.colors
                backgroundColor = colors.bar
                contentColor = colors.text
                markerColor = colors.muted
                scroll = rememberScrollState()
                scope = rememberCoroutineScope()
                gapOffset = with(LocalDensity.current) { 40.dp.roundToPx() }
                Box(Modifier.size(220.dp, 160.dp).background(backgroundColor).testTag("hintViewport")) {
                    Column(Modifier.fillMaxSize().scrollDirectionHints(scroll).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        repeat(count.intValue) {
                            Spacer(Modifier.fillMaxWidth().height(32.dp).background(contentColor))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(!scroll.canScrollBackward && scroll.canScrollForward) }
        var pixels = compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap()
        assertMarkers(pixels, up = false, down = true)
        assertTrianglePointsOutward(pixels, top = false)
        val y = (pixels.height * 6f / 160f).toInt().coerceAtLeast(1)
        assertTrue(near(pixels[pixels.width / 3, pixels.height - 1 - y], backgroundColor))
        compose.runOnIdle { scope.launch { scroll.scrollTo(gapOffset) } }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(scroll.canScrollBackward && scroll.canScrollForward) }
        pixels = compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap()
        assertMarkers(pixels, up = true, down = true)
        assertTrianglePointsOutward(pixels, top = true)
        assertTrue(near(pixels[pixels.width / 3, y], backgroundColor))
        compose.runOnIdle { scope.launch { scroll.scrollTo(scroll.maxValue) } }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(scroll.canScrollBackward && !scroll.canScrollForward) }
        assertMarkers(compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap(),
            up = true, down = false)
        // Reducing the content to one row removes both hints, without reserving space.
        compose.runOnIdle { count.intValue = 1 }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(!scroll.canScrollBackward && !scroll.canScrollForward) }
        assertMarkers(compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap(),
            up = false, down = false, bottomBlank = true)
    }

    @Test fun darkDialogFadesIntoDialogSurfaceWithoutInterferingWithScroll() {
        openList(dark = true, padded = false)
        assertHints(up = false, down = true)
        compose.onNodeWithTag("hintList").performScrollToIndex(4)
        assertHints(up = true, down = true)
        compose.onNodeWithTag("hintList").performScrollToIndex(9)
        assertHints(up = true, down = false)
    }
}
