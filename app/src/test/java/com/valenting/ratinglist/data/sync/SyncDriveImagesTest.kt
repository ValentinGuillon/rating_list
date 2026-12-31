package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.data.images.ImageBlobStore
import org.junit.Assert.*
import org.junit.Test

class SyncDriveImagesTest {
    private val target = SyncRemoteTarget("account-A", "debug", manualSyncOrigin(syncId(1)))
    private val first = "a".repeat(64)
    private val second = "b".repeat(64)
    private val third = "c".repeat(64)
    private fun original(id: String, hash: String, name: String = target.imageName(hash)) =
        CloudFile(id, name, 12, hash, mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash))
    private fun prepared(hash: String) = syncPreparedName(target.namespace, "data", "e".repeat(64),
        syncBytesHash(target.imageName(hash).toByteArray(Charsets.UTF_8)))
    private fun observed(files: List<CloudFile>, used: Set<String>) = syncObservedImageHashes(target, files.asSequence(), used)

    @Test fun distinctOriginalsAcrossRawRetiredAndPreparedNamesNotPhysicalCopies() {
        val files = listOf(original("raw", first), original("duplicate", first, prepared(first)),
            original("prepared", second, prepared(second)),
            original("old-stage", third, "${syncSlotPrefix(target.namespace)}staged-${target.imageName(third)}"))
        assertEquals(setOf(first, second, third), observed(files, setOf(first)))
        assertEquals(setOf(first, second, third), observed(files, setOf(first, second, third)))
    }

    @Test fun emptyLibraryAndImagesOutsideCurrentProfileHaveExactHashes() {
        assertEquals(emptySet<String>(), observed(emptyList(), emptySet()))
        assertEquals(setOf(first), observed(listOf(original("unused", first)), emptySet()))
        assertNull(observed(emptyList(), setOf(first)))
    }

    @Test fun commitRegistryPayloadAndOtherVariantAreNotRecognizedAsImages() {
        val record = original("record", first, target.commitName(second))
        val stagedRecord = original("staged-record", first, syncPreparedName(target.namespace, "data", "e".repeat(64),
            syncBytesHash(record.name.toByteArray(Charsets.UTF_8))))
        val payload = original("payload", second, syncPreparedName(target.namespace, "payload", "e".repeat(64), second))
        val other = target.copy(namespace = "release")
        val otherPrepared = original("other-stage", third, syncPreparedName(other.namespace, "data", "e".repeat(64),
            syncBytesHash(other.imageName(third).toByteArray(Charsets.UTF_8))))
        val registry = original("registry", second, "${deviceRegistryPrefix(target.namespace)}event")
        assertEquals(emptySet<String>(), observed(listOf(record, stagedRecord, payload, registry,
            original("other", third, other.imageName(third)), otherPrepared), emptySet()))
    }

    @Test fun recognizedButDamagedImageMetadataBlocksInventoryValidation() {
        val f = original("raw", first)
        for (invalid in listOf(f.copy(size = 0), f.copy(size = ImageBlobStore.MAX_IMAGE_BYTES + 1),
            f.copy(checksum = second), f.copy(properties = mapOf("hash" to first)),
            f.copy(properties = f.properties + ("hash" to second)), f.copy(name = target.imageName("bad")))) {
            assertNull(observed(listOf(invalid), emptySet()))
        }
        assertNull(observed(listOf(original("stage", first, prepared(first)).copy(checksum = second)), emptySet()))
        assertEquals(setOf(first), observed(listOf(f.copy(checksum = null)), setOf(first)))
    }

    @Test fun archivedCollectionsAndFieldsRequireTheirOriginals() {
        fun imageCollection(n: Long, order: Long, archived: Boolean, fieldArchived: Boolean, hash: String) =
            syncCollection(n, order).let { sample ->
                val image = sample.fields.last().copy(name = "Image", nameKey = "image", type = "IMAGES", archived = fieldArchived)
                sample.copy(collection = sample.collection.copy(archived = archived), fields = listOf(sample.fields.first(), image),
                    values = listOf(sample.values.first(), FieldValueEntity(sample.cards.single().id, image.id, sample.collection.id, textValue = hash)))
            }
        val content = shared(imageCollection(100, 1, false, false, first), imageCollection(200, 2, true, false, second),
            imageCollection(300, 3, false, true, first))
        assertEquals(setOf(first, second), content.imageHashes)
        assertEquals(setOf(first, second, third), observed(listOf(original("first", first), original("second", second),
            original("third", third)), content.imageHashes))
    }
}
