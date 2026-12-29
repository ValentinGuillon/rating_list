package com.valenting.ratinglist.data.local

import android.graphics.Color
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.backup.BackupSizeLimitExceeded
import com.valenting.ratinglist.data.backup.PortableProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupCodec
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageStorageIntegrationTest {
    private lateinit var db: RatingListDatabase
    private lateinit var repo: CollectionRepository
    private lateinit var root: File
    private lateinit var store: ImageBlobStore
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun storeAt(name: String) = ImageBlobStore(File(root, "$name/originals"), File(root, "$name/drafts"), AndroidImageStorage::validate)
    @Before fun setup() {
        root = File(context.cacheDir, "image-integration-${CollectionRules.newId()}")
        store = storeAt("one")
        db = Room.inMemoryDatabaseBuilder(context, RatingListDatabase::class.java).build()
        repo = CollectionRepository(db, store)
    }
    @After fun close() { db.close(); root.deleteRecursively() }

    @Test fun archivedReferencesKeepSharedOriginalsUntilFinalDeletion() = runBlocking<Unit> {
        val id = repo.createCollection("Shared", listOf(FieldDraft("Name", FieldType.TEXT, isPrimary = true), FieldDraft("Images", FieldType.IMAGES)))
        val snapshot = repo.snapshot(id)!!
        val image = snapshot.fields.last().id
        val draft = CollectionRules.newId(); val hash = stageSyntheticImage(store, draft)
        val first = repo.createCard(id, mapOf(image to FieldValue.Images(listOf(hash))), draft)
        val second = repo.createCard(id, mapOf(image to FieldValue.Images(listOf(hash))))
        store.discard(draft)
        assertEquals(1, File(root, "one/originals").listFiles()!!.size)
        repo.setFieldArchived(id, image, true)
        repo.deleteCard(first)
        assertNotNull(store.find(hash))
        assertEquals(1, repo.snapshot(id)!!.cards.size)
        repo.setCollectionArchived(id, true)
        assertNotNull(store.find(hash))
        repo.restoreArchivedCollection(id)
        repo.deleteCard(second)
        assertNull(store.find(hash))
    }

    @Test fun failedSaveAndMissingBlobNeverChangeExistingCard() = runBlocking<Unit> {
        val id = repo.createCollection("Keep", listOf(FieldDraft("Images", FieldType.IMAGES, isPrimary = true)))
        val field = repo.snapshot(id)!!.primaryField().id
        val draft = CollectionRules.newId(); val hash = stageSyntheticImage(store, draft)
        val card = repo.createCard(id, mapOf(field to FieldValue.Images(listOf(hash))), draft)
        store.discard(draft)
        val before = repo.snapshot(id)!!
        assertTrue(runCatching { repo.updateCard(card, mapOf(field to FieldValue.Images(listOf("f".repeat(64))))) }.isFailure)
        val invalidDraft = CollectionRules.newId(); val extra = stageSyntheticImage(store, invalidDraft, Color.RED)
        assertTrue(runCatching { repo.updateCard(card, mapOf("missing field" to FieldValue.Images(listOf(extra))), invalidDraft) }.isFailure)
        assertNull(store.find(extra)); assertNotNull(store.find(extra, invalidDraft)); store.discard(invalidDraft)
        assertEquals(before, repo.snapshot(id)); assertNotNull(store.find(hash))
    }

    @Test fun imageFixtureRoundTripsAllNineTypesAndOriginalFiles() = runBlocking<Unit> {
        val draft = CollectionRules.newId()
        val profile = InstrumentationRegistry.getInstrumentation().context.assets.open("rating-list-test-profile-images.zip")
            .use { PortableProfileBackup.read(it, store, draft) }
        assertEquals(14, profile.collections.size); assertEquals(125, profile.cardCount); assertEquals(6, profile.imageHashes.size)
        assertEquals(FieldType.selectable.toSet(), profile.collections.filter { !it.collection.archived && it.cards.isNotEmpty() }
            .map { FieldType.valueOf(it.primaryField().type) }.toSet())
        assertTrue(profile.imageHashes.all { store.find(it) == null && store.find(it, draft) != null })
        repo.replaceProfileWithTestBackup(profile, draft); store.discard(draft)
        val original = repo.exportProfile(profile.preferences)
        assertSameProfileContent(profile, original)
        val bytes = ByteArrayOutputStream().also { PortableProfileBackup.write(original, store, it) }.toByteArray()
        val names = mutableListOf<String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; names += entry.name; zip.closeEntry() }
        }
        assertEquals(7, names.size)
        val restoredStore = storeAt("two"); val restoreDraft = CollectionRules.newId()
        val restored = PortableProfileBackup.read(bytes.inputStream(), restoredStore, restoreDraft)
        assertEquals(original, restored)
        restoredStore.install(restored.imageHashes, restoreDraft); restoredStore.discard(restoreDraft)
        for (hash in restored.imageHashes) assertArrayEquals(store.requireOriginal(hash).readBytes(), restoredStore.requireOriginal(hash).readBytes())
        // A metadata-only JSON cannot be imported as a complete profile with images.
        assertTrue(runCatching { PortableProfileBackup.read(ProfileBackupCodec.encode(original).inputStream(), restoredStore, CollectionRules.newId()) }.isFailure)
    }

    @Test fun invalidZipIsRejectedBeforeReplacingDataOrInstallingAnyImages() = runBlocking<Unit> {
        val id = repo.createCollection("Keep", listOf(FieldDraft("Name", FieldType.TEXT, isPrimary = true)))
        repo.createNamedCard(id, "Keep me")
        val before = repo.exportProfile(AppPreferences())
        fun archive(entries: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
            } }
        }.toByteArray()
        val json = ProfileBackupCodec.encode(before)
        val invalid = listOf(archive(listOf("profile.json" to json, "../escape" to byteArrayOf(1))),
            archive(listOf("profile.json" to json, "images/${"a".repeat(64)}" to syntheticImageBytes())),
            archive(listOf("images/${"b".repeat(64)}" to syntheticImageBytes())))
        for (bytes in invalid) {
            val draft = CollectionRules.newId()
            assertTrue(runCatching { PortableProfileBackup.read(bytes.inputStream(), store, draft) }.isFailure)
            assertFalse(File(root, "one/drafts/$draft").exists())
        }
        assertSameProfileContent(before, repo.exportProfile(AppPreferences()))
        assertTrue(File(root, "one/originals").listFiles().orEmpty().isEmpty())
    }

    @Test fun oversizedExpandedImageRejectedBeforeAnyReplacement() = runBlocking<Unit> {
        val id = repo.createCollection("Keep", listOf(FieldDraft("Name", FieldType.TEXT, isPrimary = true)))
        repo.createNamedCard(id, "Keep me")
        val before = repo.exportProfile(AppPreferences())
        // A tiny compressed archive advertises a real expanded image over the
        // per-image bound. The larger total allowance must not weaken this guard.
        val archive = File(root, "oversized.zip")
        check(root.isDirectory || root.mkdirs())
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("profile.json")); zip.write(ProfileBackupCodec.encode(before)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("images/${"a".repeat(64)}"))
            val block = ByteArray(64 * 1024)
            repeat((ImageBlobStore.MAX_IMAGE_BYTES / block.size).toInt()) { zip.write(block) }
            zip.write(0)
            zip.closeEntry()
        }
        val draft = CollectionRules.newId()
        val failure = runCatching { archive.inputStream().use { PortableProfileBackup.read(it, store, draft) } }.exceptionOrNull()
        assertTrue(failure is BackupSizeLimitExceeded)
        assertFalse(File(root, "one/drafts/$draft").exists())
        assertTrue(File(root, "one/drafts").listFiles().orEmpty().isEmpty())
        assertSameProfileContent(before, repo.exportProfile(AppPreferences()))
    }

}
