package com.valenting.ratinglist.ui.screens.card

import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.images.AnimatedImageDecoder
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.domain.CollectionRules
import java.io.File
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnimatedImagePlaybackTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var root: File
    private lateinit var store: ImageBlobStore

    @Before fun setup() {
        root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, CollectionRules.newId())
        store = ImageBlobStore(File(root, "originals"), File(root, "drafts"), AndroidImageStorage::validate)
    }
    @After fun cleanup() { root.deleteRecursively() }

    private fun original(name: String): File {
        val draft = CollectionRules.newId()
        val hash = InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { store.stage(draft, it) }
        store.install(setOf(hash), draft); store.discard(draft)
        return requireNotNull(store.find(hash))
    }

    @Test fun gifLoopsAndStopsWhenPausedOrRemoved() {
        val file = original("animated-test.gif")
        val bytes = file.readBytes()
        val drawable = requireNotNull(AnimatedImageDecoder.decode(file, 64))
        val animation = drawable as Animatable
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            assertEquals(AnimatedImageDrawable.REPEAT_INFINITE, (drawable as AnimatedImageDrawable).repeatCount)
        }
        var playing by mutableStateOf(true)
        var showing by mutableStateOf(true)
        compose.setContent { if (showing) AnimatedStoredImage(drawable, "GIF", playing, Modifier.size(160.dp)) }
        compose.waitUntil(10_000) { animation.isRunning }
        compose.runOnIdle { playing = false }
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(animation.isRunning); playing = true }
        compose.waitUntil(10_000) { animation.isRunning }
        compose.runOnIdle { showing = false }
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(animation.isRunning) }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun webpUsesNativeAnimationWhereSupportedAndOriginalRemainsUnchanged() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        val file = original("animated-test.webp")
        val bytes = file.readBytes()
        val drawable = AnimatedImageDecoder.decode(file, 32)
        // The assume guard skips old devices; the explicit SDK check also guards lint.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            assertTrue(drawable is AnimatedImageDrawable)
            val native = drawable as AnimatedImageDrawable
            assertEquals(AnimatedImageDrawable.REPEAT_INFINITE, native.repeatCount)
            assertEquals(32, native.intrinsicWidth)
            assertEquals(20, native.intrinsicHeight)
        }
        val still = requireNotNull(AndroidImageStorage.decode(file, 32))
        still.recycle()
        assertArrayEquals(bytes, file.readBytes())
    }
}
