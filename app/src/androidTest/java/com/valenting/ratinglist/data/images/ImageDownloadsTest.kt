package com.valenting.ratinglist.data.images

import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.local.stageSyntheticImage
import com.valenting.ratinglist.domain.CollectionRules
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ImageDownloadsTest {
    @Test fun downloadsKeepOriginalDraftAndAnimatedBytesWithoutOverwriting() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val root = File(context.cacheDir, CollectionRules.newId())
        val store = ImageBlobStore(File(root, "originals"), File(root, "drafts"), AndroidImageStorage::validate)
        val draft = CollectionRules.newId()
        val downloads = mutableListOf<Uri>()
        try {
            val png = stageSyntheticImage(store, draft, Color.GREEN)
            val gif = instrumentation.context.assets.open("animated-test.gif").use { store.stage(draft, it) }
            store.install(setOf(gif), draft)
            suspend fun verify(hash: String, extension: String, draftId: String?): Uri {
                val bytes = requireNotNull(store.find(hash, draftId)).readBytes()
                val uri = ImageDownloads.save(context, store, hash, draftId).also { downloads += it }
                assertArrayEquals(bytes, requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.IS_PENDING), null, null, null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertTrue(it.getString(0).endsWith(".$extension"))
                    assertEquals(Environment.DIRECTORY_DOWNLOADS + "/", it.getString(1))
                    assertEquals(0, it.getInt(2))
                }
                assertArrayEquals(bytes, requireNotNull(store.find(hash, draftId)).readBytes())
                return uri
            }
            verify(png, "png", draft)
            val first = verify(gif, "gif", null)
            val second = verify(gif, "gif", null)
            assertNotEquals(first, second)
            assertTrue(resolver.openInputStream(first)!!.use { it.readBytes() }.contentEquals(store.requireOriginal(gif).readBytes()))
        } finally {
            downloads.forEach { resolver.delete(it, null, null) }
            root.deleteRecursively()
        }
        Unit
    }
}
