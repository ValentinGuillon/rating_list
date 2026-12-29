package com.valenting.ratinglist.data.images

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.io.File

/** Rendering only: no conversion or replacement of original image files. */
internal object AnimatedImageDecoder {
    fun decode(file: File, maximum: Int): Drawable? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outMimeType !in setOf("image/gif", "image/webp")) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return modern(file, maximum)
        if (bounds.outMimeType != "image/gif") return null
        return legacyGif(file)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun modern(file: File, maximum: Int): Drawable? {
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val scale = (maximum.toDouble() / maxOf(info.size.width, info.size.height)).coerceAtMost(1.0)
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        return (drawable as? AnimatedImageDrawable)?.apply { repeatCount = AnimatedImageDrawable.REPEAT_INFINITE }
    }

    /** API 26/27 only. Movie cannot downsample its internal decoded frames, so
     * very large legacy GIFs keep their existing bounded still-frame fallback. */
    @Suppress("DEPRECATION")
    internal fun legacyGif(file: File): Drawable? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outMimeType != "image/gif" || bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth.toLong() * bounds.outHeight > 4_000_000L || file.length() > 16L * 1024 * 1024) return null
        val movie = android.graphics.Movie.decodeFile(file.path) ?: return null
        return if (movie.duration() > 0) LegacyGifDrawable(movie) else null
    }
}

/** A legacy Movie needs a software canvas. Frame time comes from uptime, not
 * the Compose animation clock, and all scheduled work stops with playback. */
@Suppress("DEPRECATION")
internal class LegacyGifDrawable(private val movie: android.graphics.Movie) : Drawable(), Animatable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var running = false
    private var started = 0L
    private var frame = 0
    private val tick = Runnable { if (running) invalidateSelf() }

    override fun getIntrinsicWidth(): Int = movie.width()
    override fun getIntrinsicHeight(): Int = movie.height()
    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (running) frame = ((SystemClock.uptimeMillis() - started) % movie.duration()).toInt()
        movie.setTime(frame)
        val saved = canvas.save()
        try {
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(bounds.width().toFloat() / movie.width(), bounds.height().toFloat() / movie.height())
            movie.draw(canvas, 0f, 0f, paint)
        } finally { canvas.restoreToCount(saved) }
        if (running) { unscheduleSelf(tick); scheduleSelf(tick, SystemClock.uptimeMillis() + 16L) }
    }
    override fun start() {
        if (!running) { running = true; started = SystemClock.uptimeMillis(); invalidateSelf() }
    }
    override fun stop() { running = false; unscheduleSelf(tick) }
    override fun isRunning(): Boolean = running
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Drawable opacity is deprecated")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
