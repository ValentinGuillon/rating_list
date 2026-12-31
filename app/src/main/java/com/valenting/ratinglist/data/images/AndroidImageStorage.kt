package com.valenting.ratinglist.data.images

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.DataInputStream
import java.io.EOFException
import java.io.File

object AndroidImageStorage {
    @Volatile private var instance: ImageBlobStore? = null
    fun get(context: Context): ImageBlobStore = instance ?: synchronized(this) {
        instance ?: ImageBlobStore(File(context.applicationContext.filesDir, "rating-list-images"),
            File(context.applicationContext.cacheDir, "rating-list-image-drafts"), ::validate).also { instance = it }
    }
    fun validate(file: File) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        require(options.outWidth > 0 && options.outHeight > 0 &&
            options.outWidth.toLong() * options.outHeight <= ImageBlobStore.MAX_IMAGE_PIXELS &&
            options.outMimeType?.startsWith("image/") == true) { "Unsupported image" }
        requireNotNull(decode(file, 256)).recycle()
    }
    /** Stored originals have hash-based filenames, so detect GIF by signature. */
    internal fun isGif(file: File): Boolean = DataInputStream(file.inputStream()).use { input ->
        val header = ByteArray(6)
        try { input.readFully(header) } catch (_: EOFException) { return@use false }
        val signature = String(header, Charsets.US_ASCII)
        signature == "GIF87a" || signature == "GIF89a"
    }
    /** Decode bounded display bitmaps, not full-resolution photos in a lazy list.
     * ImageDecoder applies EXIF orientation. Older devices use BitmapFactory with AndroidX EXIF orientation. */
    fun decode(file: File, maximum: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val scale = (maximum.toDouble() / maxOf(info.size.width, info.size.height)).coerceAtMost(1.0)
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        return decodeWithBitmapFactory(file, maximum)
    }

    /** API 26-27 decoder, also exercised directly on newer devices in tests. */
    internal fun decodeWithBitmapFactory(file: File, maximum: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maximum * 2) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val orientation = runCatching {
            ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> matrix.setScale(1f, -1f)
            5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            6 -> matrix.setRotate(90f)
            7 -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            8 -> matrix.setRotate(-90f)
        }
        val rotated = if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
        val scale = (maximum.toDouble() / maxOf(rotated.width, rotated.height)).coerceAtMost(1.0)
        return if (scale == 1.0) rotated else Bitmap.createScaledBitmap(rotated, (rotated.width * scale).toInt().coerceAtLeast(1),
            (rotated.height * scale).toInt().coerceAtLeast(1), true).also { if (it !== rotated) rotated.recycle() }
    }
}
