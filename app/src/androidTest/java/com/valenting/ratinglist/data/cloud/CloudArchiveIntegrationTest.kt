package com.valenting.ratinglist.data.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.backup.*
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/** Fake Drive stores exact bytes and exposes the same immutable file contract.
 * No account, internet connection or real Google files are needed by these tests. */
@RunWith(AndroidJUnit4::class)
class CloudArchiveIntegrationTest {
    private class FakeDrive : CloudFiles {
        val records = linkedMapOf<String, Pair<CloudFile, ByteArray>>()
        val uploads = mutableListOf<String>()
        val deletions = mutableListOf<String>()
        var failManifest = false
        var omitChecksums = false
        override suspend fun list() = records.values.map { it.first }
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            if (failManifest && name.contains("backup-")) throw IOException("Simulated interrupted commit")
            val bytes = file.readBytes()
            val saved = CloudFile(CollectionRules.newId(), name, bytes.size.toLong(),
                sha256(bytes.inputStream(), bytes.size.toLong()).takeUnless { omitChecksums }, properties)
            records[saved.id] = saved to bytes; uploads += name
            return saved
        }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T = requireNotNull(records[id]).second.inputStream().use(read)
        override suspend fun delete(id: String) { deletions += id; records.remove(id) }
    }
    private val prefix = "rating-list-v1-debug-"
    private fun id() = CollectionRules.newId()
    private fun profile(hash: String?, head: ProfileHead = ProfileHead.fresh().next(), previous: String? = null,
        time: Long = 1, name: String = "Collection"): ProfileBackup {
        val collection = CollectionEntity(id(), name, CollectionRules.nameKey(name), creationOrder = 1)
        val field = FieldEntity(id(), collection.id, "Name", "name", if (hash == null) "TEXT" else "IMAGES", 0, true, true)
        val card = CardEntity(id(), collection.id, null)
        val snapshots = listOf(CollectionSnapshot(collection, listOf(field), listOf(card),
            listOf(FieldValueEntity(card.id, field.id, collection.id, textValue = hash ?: "Value")), emptyList()))
        return ProfileBackup(AppPreferences(), snapshots, ProfileBackupMetadata(head, id(), previous, time, ProfileContent.fingerprint(snapshots)))
    }
    private suspend fun withDirectory(block: suspend (File) -> Unit) {
        val root = Files.createTempDirectory("rating-list-cloud-test").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }
    private fun blob(dir: File): String {
        val bytes = byteArrayOf(1, 3, 5, 7, 9)
        val hash = sha256(bytes.inputStream(), bytes.size.toLong())
        File(dir, hash).writeBytes(bytes)
        return hash
    }
    @Test fun commitsManifestAfterBlobsAndReusesImageAcrossProfiles() = runBlocking<Unit> { withDirectory { root ->
        val fake = FakeDrive(); val cloud = CloudArchive(fake, prefix); val hash = blob(root)
        val first = profile(hash)
        val firstCommit = cloud.upload(first, root)
        assertEquals(listOf("${prefix}image-$hash", "${prefix}backup-${first.metadata!!.backupId}.json"), fake.uploads)
        val second = profile(hash)
        val secondCommit = cloud.upload(second, root)
        assertNotEquals(firstCommit.profileId, secondCommit.profileId)
        assertEquals(3, fake.uploads.size)
        assertEquals(1, fake.uploads.count { it.contains("image-") })
        assertEquals(setOf(firstCommit, secondCommit), cloud.inventory().snapshots.toSet())
    } }

    @Test fun failedManifestDoesNotCreateBackupAndRetryReusesVerifiedBlob() = runBlocking<Unit> { withDirectory { root ->
        val fake = FakeDrive(); fake.failManifest = true
        val cloud = CloudArchive(fake, prefix); val hash = blob(root); val incoming = profile(hash)
        assertTrue(runCatching { cloud.upload(incoming, root) }.isFailure)
        assertTrue(cloud.inventory().snapshots.isEmpty()); assertEquals(1, fake.uploads.size)
        fake.failManifest = false
        cloud.upload(incoming, root)
        assertEquals(2, fake.uploads.size); assertEquals(1, cloud.inventory().snapshots.size)
        // Retry of the exact snapshot is also idempotent.
        cloud.upload(incoming, root)
        assertEquals(2, fake.uploads.size)
    } }

    @Test fun stageRestoresExactProfileAndImageEvenWithoutDriveChecksumField() = runBlocking<Unit> { withDirectory { root ->
        val fake = FakeDrive(); fake.omitChecksums = true
        val cloud = CloudArchive(fake, prefix); val hash = blob(root); val incoming = profile(hash)
        val committed = cloud.upload(incoming, root)
        val store = ImageBlobStore(File(root, "originals"), File(root, "drafts")) { }
        val draft = id(); val restored = cloud.stage(committed, store, draft)
        assertEquals(incoming, restored)
        assertArrayEquals(File(root, hash).readBytes(), requireNotNull(store.find(hash, draft)).readBytes())
        assertNull(store.find(hash)) // staging never commits an original
        store.discard(draft)
    } }

    @Test fun corruptedManifestOrMissingImageCannotReachReplacement() = runBlocking<Unit> { withDirectory { root ->
        val fake = FakeDrive(); fake.omitChecksums = true
        val cloud = CloudArchive(fake, prefix); val hash = blob(root); val incoming = profile(hash)
        val committed = cloud.upload(incoming, root)
        val store = ImageBlobStore(File(root, "originals"), File(root, "drafts")) { }
        val manifest = requireNotNull(fake.records[committed.file.id]); val bytes = manifest.second.copyOf()
        bytes[bytes.lastIndex] = 0
        fake.records[committed.file.id] = manifest.first to bytes
        val draft = id()
        assertTrue(runCatching { cloud.stage(committed, store, draft) }.isFailure)
        assertFalse(File(root, "drafts/$draft").exists())
        fake.records[committed.file.id] = manifest
        val image = fake.records.entries.single { it.value.first.name.contains("image-") }
        fake.records.remove(image.key)
        assertTrue(runCatching { cloud.stage(committed, store, draft) }.isFailure)
        assertFalse(File(root, "drafts/$draft").exists())
        assertNull(store.find(hash))
    } }

    @Test fun pruningRetainsFiveLinearSnapshotsOtherProfileAndAllSharedImages() = runBlocking<Unit> { withDirectory { root ->
        val fake = FakeDrive(); val cloud = CloudArchive(fake, prefix); val hash = blob(root)
        val separate = cloud.upload(profile(hash), root)
        var head = ProfileHead.fresh().next()
        var previous: CloudSnapshot? = null
        val history = mutableListOf<CloudSnapshot>()
        repeat(8) { i ->
            val saved = cloud.upload(profile(hash, head, previous?.backupId, i.toLong() + 2), root)
            history += saved; previous = saved; head = head.next()
        }
        cloud.prune(history.last())
        assertEquals((history.takeLast(5) + separate).toSet(), cloud.inventory().snapshots.toSet())
        assertEquals(history.take(3).map { it.file.id }.toSet(), fake.deletions.toSet())
        assertEquals(1, fake.records.values.count { it.first.name.contains("image-") })
        val store = ImageBlobStore(File(root, "originals"), File(root, "drafts")) { }
        assertEquals(separate.backupId, cloud.stage(separate, store, id()).metadata!!.backupId)
    } }

    @Test fun damagedHistoryDoesNotHideIntactBackupsOrLookLikeEmptyAccount() = runBlocking<Unit> { withDirectory { root ->
        val fake = FakeDrive(); val cloud = CloudArchive(fake, prefix)
        val bad = CloudFile(id(), "${prefix}backup-${id()}.json", -1, null)
        fake.records[bad.id] = bad to byteArrayOf()
        val before = cloud.inventory()
        assertTrue(before.hasHistory); assertTrue(before.snapshots.isEmpty()); assertEquals(1, before.unavailable)
        val good = cloud.upload(profile(null), root)
        assertEquals(listOf(good), cloud.inventory().snapshots)
        val store = ImageBlobStore(File(root, "originals"), File(root, "drafts")) { }
        assertEquals(good.backupId, cloud.stage(good, store, id()).metadata!!.backupId)
        cloud.prune(good)
        assertTrue(fake.records.containsKey(bad.id))
        assertTrue(fake.deletions.isEmpty())
    } }

    @Test fun namespaceIsolationAndDamagedBlobNeverCountAsSuccessfulReuse() = runBlocking<Unit> { withDirectory { root ->
        val fake = FakeDrive(); val hash = blob(root)
        val release = CloudArchive(fake, "rating-list-v1-release-")
        val debug = CloudArchive(fake, prefix)
        release.upload(profile(hash), root)
        assertTrue(debug.inventory().snapshots.isEmpty())
        val bad = CloudFile(id(), "${prefix}image-$hash", 5, "f".repeat(64))
        fake.records[bad.id] = bad to byteArrayOf(0, 0, 0, 0, 0)
        debug.upload(profile(hash), root)
        assertEquals(1, release.inventory().snapshots.size); assertEquals(1, debug.inventory().snapshots.size)
        assertEquals(2, fake.uploads.count { it.contains("image-") })
        assertTrue(fake.records.containsKey(bad.id))
    } }
}
