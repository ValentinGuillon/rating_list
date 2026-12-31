package com.valenting.ratinglist.data.images

import android.graphics.Bitmap
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidImageStorageTest {
    // Asymmetric dimensions and four distinct quadrants distinguish rotations and reflections.
    private val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
    private val arrangements = listOf(
        listOf(0, 1, 2, 3), // normal
        listOf(1, 0, 3, 2), // horizontal flip
        listOf(3, 2, 1, 0), // 180 degrees
        listOf(2, 3, 0, 1), // vertical flip
        listOf(0, 2, 1, 3), // transpose
        listOf(2, 0, 3, 1), // 90 degrees clockwise
        listOf(3, 1, 2, 0), // transverse
        listOf(1, 3, 0, 2), // 270 degrees clockwise
    )

    @Test fun exifOrientationsPreserveOriginalBytesAndBoundDisplaySize() = withScratch { root ->
        for (orientation in 1..8) {
            // Deliberately use a hash-like filename rather than a JPEG extension.
            val file = File(root, "original-$orientation")
            writeQuadrants(file, Bitmap.CompressFormat.JPEG)
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            val original = file.readBytes()
            assertEquals(orientation, ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            for (maximum in listOf(128, 48)) {
                val width = if (orientation < 5) minOf(96, maximum) else minOf(96, maximum) * 2 / 3
                val height = if (orientation < 5) width * 2 / 3 else minOf(96, maximum)
                verifyBitmap(AndroidImageStorage.decodeWithBitmapFactory(file, maximum), width, height, orientation)
                verifyBitmap(AndroidImageStorage.decode(file, maximum), width, height, orientation)
            }
            AndroidImageStorage.validate(file)
            assertArrayEquals("Original bytes changed for orientation $orientation", original, file.readBytes())
        }
    }

    @Test fun imagesWithoutOrientationRemainReadableAndUnchanged() = withScratch { root ->
        for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG)) {
            val file = File(root, "unoriented-${format.name}")
            writeQuadrants(file, format)
            val original = file.readBytes()
            verifyBitmap(AndroidImageStorage.decodeWithBitmapFactory(file, 48), 48, 32, 1)
            verifyBitmap(AndroidImageStorage.decode(file, 48), 48, 32, 1)
            AndroidImageStorage.validate(file)
            assertArrayEquals(original, file.readBytes())
        }
    }

    private fun writeQuadrants(file: File, format: Bitmap.CompressFormat) {
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(96 * 64) { index ->
                colors[(if (index % 96 < 48) 0 else 1) + (if (index / 96 < 32) 0 else 2)]
            }
            bitmap.setPixels(pixels, 0, 96, 0, 0, 96, 64)
            file.outputStream().use { assertTrue(bitmap.compress(format, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun verifyBitmap(decoded: Bitmap?, width: Int, height: Int, orientation: Int) {
        val bitmap = requireNotNull(decoded) { "Decode failed for orientation $orientation" }
        try {
            assertEquals("Width for orientation $orientation", width, bitmap.width)
            assertEquals("Height for orientation $orientation", height, bitmap.height)
            for ((index, colorIndex) in arrangements[orientation - 1].withIndex()) {
                val actual = bitmap.getPixel(if (index % 2 == 0) width / 4 else width * 3 / 4,
                    if (index < 2) height / 4 else height * 3 / 4)
                val expected = colors[colorIndex]
                // JPEG is lossy; interior samples should remain close to the source colors.
                assertTrue("Orientation $orientation, quadrant $index: expected $expected, got $actual",
                    kotlin.math.abs(Color.red(actual) - Color.red(expected)) <= 32 &&
                    kotlin.math.abs(Color.green(actual) - Color.green(expected)) <= 32 &&
                    kotlin.math.abs(Color.blue(actual) - Color.blue(expected)) <= 32)
            }
        } finally { bitmap.recycle() }
    }

    private fun withScratch(block: (File) -> Unit) {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "exif-test-${java.util.UUID.randomUUID()}")
        check(root.mkdirs())
        try { block(root) } finally { root.deleteRecursively() }
    }
}
