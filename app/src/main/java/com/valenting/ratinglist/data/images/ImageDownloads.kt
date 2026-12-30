package com.valenting.ratinglist.data.images

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.UUID

/** Explicit export of one original. Does not mutate the library, journal or
 * Drive. A unique generated name is needed because originals have hash names. */
internal object ImageDownloads {
    suspend fun save(context: Context, store: ImageBlobStore, hash: String, draftId: String?): Uri = store.exclusive {
        val source = requireNotNull(store.find(hash, draftId)) { "Missing image" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        val mime = requireNotNull(bounds.outMimeType).also { require(it.startsWith("image/")) }
        val extension = when (mime) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/heif" -> "heif"
            "image/heic" -> "heic"
            "image/avif" -> "avif"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                ?.takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) } ?: "img"
        }
        val name = "RatingList-${UUID.randomUUID()}.$extension"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveModern(context, source, hash, name, mime)
        else saveLegacy(context, source, hash, name, mime)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveModern(context: Context, source: File, hash: String, name: String, mime: String): Uri {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        var published = false
        try {
            requireNotNull(resolver.openOutputStream(uri, "w")).use { output ->
                source.inputStream().use { copyImageDownload(it, output, hash) }
            }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            published = true
            return uri
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }

    @Suppress("DEPRECATION") // API 26-28 only; no broad storage permission on newer Android.
    private fun saveLegacy(context: Context, source: File, hash: String, name: String, mime: String): Uri {
        val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        check(directory.isDirectory || directory.mkdirs())
        val temporary = File.createTempFile(".rating-list-", ".tmp", directory)
        val destination = File(directory, name)
        try {
            FileOutputStream(temporary).use { output ->
                source.inputStream().use { copyImageDownload(it, output, hash) }
                output.fd.sync()
            }
            // No REPLACE_EXISTING: never overwrite another downloaded file.
            Files.move(temporary.toPath(), destination.toPath())
        } finally { temporary.delete() }
        runCatching { MediaScannerConnection.scanFile(context, arrayOf(destination.path), arrayOf(mime), null) }
        return Uri.fromFile(destination)
    }
}
