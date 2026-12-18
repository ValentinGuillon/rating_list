package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.ui.theme.RatingListTheme
import com.valenting.ratinglist.ui.theme.RatingListTokens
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

    private fun openList(dark: Boolean, padded: Boolean) {
        compose.setContent {
            RatingListTheme(darkTheme = dark) {
                val colors = RatingListTokens.colors
                // Test against two different real surfaces, rather than a fixed overlay colour.
                backgroundColor = if (padded) colors.background else colors.bar
                contentColor = colors.text
                list = rememberLazyListState()
                Box(Modifier.size(220.dp, 160.dp).background(backgroundColor).testTag("hintViewport")) {
                    RatingListLazyColumn(
                        modifier = Modifier.fillMaxSize().testTag("hintList"),
                        state = list,
                        contentPadding = PaddingValues(horizontal = if (padded) 22.dp else 0.dp),
                    ) {
                        items(count.intValue) {
                            Spacer(Modifier.fillMaxWidth().height(40.dp).background(contentColor))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Sample the composited viewport: fade reaches its real background, not a tinted overlay. */
    private fun assertHints(up: Boolean, down: Boolean, fillsViewport: Boolean = true) {
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(up, list.canScrollBackward)
            assertEquals(down, list.canScrollForward)
        }
        val pixels = compose.onNodeWithTag("hintViewport").captureToImage().toPixelMap()
        val x = pixels.width / 2
        val h = pixels.height
        val halfDepth = (h * 12f / 160f).toInt().coerceAtLeast(1)
        fun distance(a: Color, b: Color): Float =
            abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
        fun near(a: Color, b: Color) = distance(a, b) < 0.18f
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

    @Test fun darkDialogFadesIntoDialogSurfaceWithoutInterferingWithScroll() {
        openList(dark = true, padded = false)
        assertHints(up = false, down = true)
        compose.onNodeWithTag("hintList").performScrollToIndex(4)
        assertHints(up = true, down = true)
        compose.onNodeWithTag("hintList").performScrollToIndex(9)
        assertHints(up = true, down = false)
    }
}
