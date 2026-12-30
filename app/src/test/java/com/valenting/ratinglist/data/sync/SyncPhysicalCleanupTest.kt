package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.local.FieldValueEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream

class SyncPhysicalCleanupTest {
    private val scope = SyncScope(syncId(1), syncId(2))
    private val target = SyncRemoteTarget("account-A", "debug", scope)
    private val original = byteArrayOf(21, 33, 54)
    private val hash = syncBytesHash(original)
    private val base = syncCollection().let { sample ->
        val image = sample.fields.last().copy(name = "Image", nameKey = "image", type = "IMAGES")
        sample.copy(fields = listOf(sample.fields.first(), image),
            values = listOf(sample.values.first(), FieldValueEntity(sample.cards.single().id, image.id,
                sample.collection.id, textValue = hash)))
    }
    private val root = SyncCommit.create(scope, emptyList(), shared(base))
    private val child = SyncCommit.create(scope, listOf(root.id), shared(base.text(base.fields.last().id, null)))
    private val history = listOf(root, child)
    private val chain = SyncEpochChain.verify(scope, history, emptyList())
    private fun wire(c: SyncCommit) = SyncWireCommit.encode(c, history.associateBy { it.id })

    private class Drive : CloudFiles {
        val entries = linkedMapOf<String, Pair<CloudFile, ByteArray>>()
        val deletes = mutableListOf<String>()
        val reads = mutableListOf<String>()
        var hide: (String) -> Boolean = { false }
        var onList: suspend () -> Unit = {}
        var onRead: suspend (String) -> Unit = {}
        var beforeDelete: suspend (String) -> Unit = {}
        var failAfterDelete = false
        fun add(id: String, name: String, bytes: ByteArray, hash: String = syncBytesHash(bytes), checksum: String? = hash) {
            entries[id] = CloudFile(id, name, bytes.size.toLong(), checksum,
                mapOf("syncWire" to "1", "hash" to hash)) to bytes.copyOf()
        }
        override suspend fun list(): List<CloudFile> = entries.values.map { it.first }.filterNot { hide(it.id) }.reversed()
            .also { onList() }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
            reads += id; onRead(id)
            return entries.getValue(id).second.inputStream().use(read)
        }
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile = error("No upload")
        override suspend fun delete(id: String) {
            beforeDelete(id); deletes += id; entries.remove(id)
            if (failAfterDelete) throw IOException("Lost delete response")
        }
    }
    private fun Drive.commit(id: String, c: SyncCommit = root) = add(id, target.commitName(c.id), wire(c))
    private fun Drive.image(id: String) = add(id, target.imageName(hash), original)
    private suspend fun Drive.clean(account: suspend () -> String = { target.accountId }): Int =
        SyncPhysicalCleanup(this, target, account).removeRedundantCopies(chain)

    @Test fun onlyKnownByteIdenticalCopiesAreRemovedAndHistoricalOriginalSurvives() = runBlocking<Unit> {
        val drive = Drive()
        drive.commit("z"); drive.commit("a"); drive.commit("child", child)
        drive.image("image-z"); drive.image("image-a")
        val orphan = byteArrayOf(1, 2, 3)
        drive.add("orphan", target.imageName(syncBytesHash(orphan)), orphan)
        drive.add("old-backup", "rating-list-v1-debug-backup-legacy.json", byteArrayOf(7))
        drive.add("other-variant", "rating-list-sync-release-image-$hash", original)
        assertEquals(2, drive.clean())
        assertEquals(setOf("a", "child", "image-a", "orphan", "old-backup", "other-variant"), drive.entries.keys)
        assertEquals(setOf("z", "image-z"), drive.deletes.toSet())
        assertEquals(0, drive.clean())
        assertEquals(listOf(root, child).toSet(), SyncRemoteArchive.open(target, target.namespace, drive) { target.accountId }
            .inspect(emptySet()).toSet())
    }

    @Test fun matchingMetadataCannotAuthorizeDeletionOfDifferentBytes() = runBlocking<Unit> {
        val drive = Drive(); drive.commit("a"); drive.commit("b")
        val record = drive.entries.getValue("b")
        drive.entries["b"] = record.first to record.second.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        drive.image("x"); drive.image("y")
        val corrupted = drive.entries.getValue("x")
        drive.entries["x"] = corrupted.first to byteArrayOf(0, 0, 0)
        assertEquals(0, drive.clean()); assertTrue(drive.deletes.isEmpty())
        assertEquals(setOf("a", "b", "x", "y"), drive.entries.keys)
    }

    @Test fun unknownMetadataAndUnrecognizedNamesAreNotDeleted() = runBlocking<Unit> {
        val drive = Drive(); drive.commit("a"); drive.commit("b")
        val old = drive.entries.getValue("b")
        drive.entries["b"] = old.first.copy(properties = old.first.properties + ("syncWire" to "99")) to old.second
        val unknown = target.commitName("f".repeat(64))
        drive.add("x", unknown, wire(root)); drive.add("y", unknown, wire(root))
        assertEquals(0, drive.clean()); assertTrue(drive.reads.isEmpty()); assertTrue(drive.deletes.isEmpty())
    }

    @Test fun changedListingOrAccountPreventsADelete() = runBlocking<Unit> {
        val drive = Drive(); drive.commit("a"); drive.commit("b")
        drive.onRead = { if (it == "b") drive.hide = { id -> id == "a" } }
        assertEquals(0, drive.clean()); assertTrue(drive.deletes.isEmpty())
        drive.hide = { false }; var account = target.accountId
        drive.onRead = { if (it == "b") account = "different-account" }
        assertTrue(runCatching { drive.clean { account } }.isFailure)
        assertTrue(drive.deletes.isEmpty())
    }

    @Test fun overlappingCleanersWithDifferentListingsKeepAStrictlySmallerWitness() = runBlocking<Unit> {
        val drive = Drive(); drive.commit("a"); drive.commit("b"); drive.commit("c")
        // Cleaner one sees b,c; while it is about to delete c, cleaner two
        // sees a,b and deletes b. The first cleaner's witness is gone, but
        // the second's strictly smaller verified copy must still survive.
        drive.hide = { it == "a" }
        drive.beforeDelete = { victim ->
            assertEquals("c", victim)
            drive.hide = { it == "c" }; drive.beforeDelete = {}
            assertEquals(1, drive.clean())
        }
        assertEquals(1, drive.clean())
        assertEquals(setOf("a"), drive.entries.keys)
        assertEquals(listOf("b", "c"), drive.deletes)
    }

    @Test fun lostDeleteResponseAndCancellationNeverRemoveLastCopy() = runBlocking<Unit> {
        val drive = Drive(); drive.commit("a"); drive.commit("b"); drive.commit("c")
        drive.failAfterDelete = true
        assertTrue(runCatching { drive.clean() }.exceptionOrNull() is IOException)
        assertEquals(setOf("a", "c"), drive.entries.keys)
        drive.failAfterDelete = false
        drive.onRead = { if (it == "c") throw CancellationException("Interrupted cleanup") }
        assertTrue(runCatching { drive.clean() }.exceptionOrNull() is CancellationException)
        assertEquals(setOf("a", "c"), drive.entries.keys)
        drive.onRead = {}
        assertEquals(1, drive.clean()); assertEquals(setOf("a"), drive.entries.keys)
    }

    @Test fun competingProfilesBlockCleanupAndVeryLargeDuplicateGroupsAreSkipped() = runBlocking<Unit> {
        val drive = Drive(); repeat(18) { drive.commit("file-$it") }
        assertEquals(0, drive.clean()); assertTrue(drive.reads.isEmpty())
        drive.entries.clear(); drive.commit("a"); drive.commit("b")
        val other = target.copy(scope = SyncScope(syncId(55), syncId(56)))
        drive.add("other", other.commitName(root.id), wire(root))
        assertTrue(runCatching { drive.clean() }.isFailure); assertTrue(drive.deletes.isEmpty())
    }
}
