package com.valenting.ratinglist.data.local

import android.graphics.Bitmap
import android.graphics.Color
import com.valenting.ratinglist.data.images.ImageBlobStore
import java.io.ByteArrayOutputStream

internal fun syntheticImageBytes(color: Int = Color.GREEN): ByteArray = ByteArrayOutputStream().use { out ->
    val bitmap = Bitmap.createBitmap(12, 18, Bitmap.Config.ARGB_8888)
    try { bitmap.eraseColor(color); check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)); out.toByteArray() }
    finally { bitmap.recycle() }
}

internal fun stageSyntheticImage(store: ImageBlobStore, draft: String, color: Int = Color.GREEN): String =
    syntheticImageBytes(color).inputStream().use { store.stage(draft, it) }
