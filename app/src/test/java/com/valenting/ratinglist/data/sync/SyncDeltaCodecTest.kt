package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class SyncDeltaCodecTest {
    private val sample = syncCollection()
    private val title = sample.fields.first().id
    private val notes = sample.fields.last().id

    private fun roundTrip(base: SyncContent, target: SyncContent): ByteArray {
        val patch = SyncContentCodec.encodeDelta(base, target)
        assertEquals(base.fingerprint, SyncContentCodec.deltaBase(patch))
        val reconstructed = SyncContentCodec.decodeDelta(patch, base)
        assertEquals(target, reconstructed)
        assertEquals(target.fingerprint, reconstructed.fingerprint)
        assertEquals(target.imageHashes, reconstructed.imageHashes)
        assertEquals(SyncContentCodec.encode(target).size, SyncContentCodec.encodedSize(reconstructed))
        assertTrue(patch.contentEquals(SyncContentCodec.encodeDelta(base, reconstructed)))
        return patch
    }

    @Test fun changingOneValueDoesNotRewriteLargeUnchangedNotepad() {
        val large = sample.text(notes, "Été\n漢字😀\n".repeat(30_000))
        val base = shared(large)
        val target = shared(large.text(title, "Another title"))
        val patch = roundTrip(base, target)
        assertTrue(patch.size < 512)
        assertTrue(patch.size < SyncContentCodec.encode(target).size / 100)
        val decoded = SyncContentCodec.decodeDelta(patch, base)
        assertTrue(base.collections.single().values.single { it.fieldId == notes } ===
            decoded.collections.single().values.single { it.fieldId == notes })
        assertEquals("Title", base.collections.single().values.single { it.fieldId == title }.textValue)
    }

    @Test fun fullCheckpointAndDeltaAreDistinctAndSizeCountingIsExact() {
        for (content in listOf(shared(), shared(sample), shared(sample, syncCollection(500, 2)))) {
            val bytes = SyncContentCodec.encode(content)
            assertNull(SyncContentCodec.deltaBase(bytes))
            assertEquals(bytes.size, SyncContentCodec.encodedSize(content))
            assertEquals(content, SyncContentCodec.decode(bytes))
        }
        // Produced by the actual R5 codec before this storage revision.
        assertEquals("d5069493e76de1aea08e66dcdb3ef3fd9ae4028f9db38fd132481f199e898757",
            syncBytesHash(SyncContentCodec.encode(shared(sample))))
        val patch = roundTrip(shared(sample), shared(sample.rename("Other")))
        assertTrue(runCatching { SyncContentCodec.decode(patch) }.isFailure)
        assertTrue(runCatching { SyncContentCodec.decodeDelta(SyncContentCodec.encode(shared(sample)), shared(sample)) }.isFailure)
    }

    @Test fun collectionsCanBeAddedArchivedReorderedAndExplicitlyRemoved() {
        val second = syncCollection(500, 2)
        val third = syncCollection(900, 3)
        val base = shared(sample, second)
        val archived = second.copy(collection = second.collection.copy(archived = true, creationOrder = 1))
        val target = shared(archived, third.copy(collection = third.collection.copy(creationOrder = 2)))
        roundTrip(base, target)
        roundTrip(base, shared())
        roundTrip(shared(), target)
    }

    @Test fun deltaContainsExplicitRowDeletionAndNewRowsWithoutLosingStableIds() {
        val oldCard = sample.cards.single()
        val added = oldCard.copy(id = syncId(400), addedAt = 123)
        val newField = FieldEntity(syncId(401), sample.collection.id, "Rating", "rating", "CHOICE", 1, true)
        val option = ChoiceOptionEntity(syncId(402), newField.id, "A", "a", 0)
        val target = sample.copy(fields = listOf(sample.fields.first(), newField), cards = listOf(added),
            choiceOptions = listOf(option), values = listOf(sample.values.first().copy(cardId = added.id),
                FieldValueEntity(added.id, newField.id, sample.collection.id, choiceOptionId = option.id)))
        roundTrip(shared(sample), shared(target))
        roundTrip(shared(target), shared(sample)) // storage delta alone is not causal authorization
    }

    @Test fun changedChoiceScaleAndValueReferenceReconstructTogether() {
        val field = sample.fields.last().copy(type = "CHOICE")
        val a = ChoiceOptionEntity(syncId(700), field.id, "A", "a", 0)
        val b = ChoiceOptionEntity(syncId(701), field.id, "B", "b", 1)
        val value = sample.values.last().copy(textValue = null, choiceOptionId = a.id)
        val base = sample.copy(fields = listOf(sample.fields.first(), field), choiceOptions = listOf(a,b), values = listOf(sample.values.first(), value))
        val target = base.copy(choiceOptions = listOf(b.copy(label = "Best", labelKey = "best", position = 0)), values = listOf(sample.values.first(), value.copy(choiceOptionId = b.id)))
        roundTrip(shared(base), shared(target))
    }

    @Test fun exactNumberDateAndImagePayloadsSurviveDelta() {
        val n = sample.fields.first().copy(type = "NUMBER")
        val d = sample.fields.last().copy(type = "DATE")
        val i = FieldEntity(syncId(750), sample.collection.id, "Images", "images", "IMAGES", 2, true)
        val date = sample.values.last().copy(textValue = "@1/2/29,@1/2/29", dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(DateEntryMetadata(syncId(751)), DateEntryMetadata(syncId(752)))))
        val number = sample.values.first().copy(textValue = null, numberValue = "0.5,2/4,1/2,2/4")
        val image = FieldValueEntity(sample.cards.single().id, i.id, sample.collection.id, textValue = "${"f".repeat(64)},${"0".repeat(64)}")
        val base = sample.copy(fields = listOf(n,d,i), values = listOf(number,date,image))
        val target = base.copy(values = listOf(number.copy(numberValue = "2/4,0.5,1/2"), date.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(DateEntryMetadataCodec.decode(requireNotNull(date.dateEntryMetadata)).reversed())), image.copy(textValue = "0".repeat(64))))
        roundTrip(shared(base), shared(target))
    }

    @Test fun wrongBaseVersionTruncationAndTrailingBytesAreRejected() {
        val base = shared(sample)
        val patch = roundTrip(base, shared(sample.rename("Other")))
        assertTrue(runCatching { SyncContentCodec.decodeDelta(patch, shared(sample.rename("Wrong"))) }.isFailure)
        for (n in patch.indices) assertTrue("Truncation at $n", runCatching { SyncContentCodec.decodeDelta(patch.copyOf(n), base) }.isFailure)
        assertTrue(runCatching { SyncContentCodec.decodeDelta(patch + 0.toByte(), base) }.isFailure)
        for (offset in listOf(0,4,8)) {
            val damaged = patch.copyOf().apply { this[offset] = 127 }
            assertTrue(runCatching { SyncContentCodec.deltaBase(damaged) }.isFailure)
        }
    }

    @Test fun rejectsUnknownAndDuplicateRemovalsAndImpossibleCounts() {
        val base = shared(sample)
        val patch = roundTrip(base, shared())
        // Header: magic, version, base hash length and 64 ASCII bytes.
        val removeCount = 76
        val unknown = patch.copyOf().apply { this[removeCount + 4 + 4 + 35] = 'f'.code.toByte() }
        assertTrue(runCatching { SyncContentCodec.decodeDelta(unknown, base) }.isFailure)
        for (n in listOf(-1, Int.MAX_VALUE)) {
            val damaged = patch.copyOf().apply { ByteBuffer.wrap(this).putInt(removeCount, n) }
            assertTrue(runCatching { SyncContentCodec.decodeDelta(damaged, base) }.isFailure)
        }
        val keyStart = removeCount + 4
        val keyEnd = keyStart + 40
        val duplicate = patch.copyOfRange(0, keyEnd) + patch.copyOfRange(keyStart, keyEnd) + patch.copyOfRange(keyEnd, patch.size)
        ByteBuffer.wrap(duplicate).putInt(removeCount, 2)
        assertTrue(runCatching { SyncContentCodec.decodeDelta(duplicate, base) }.isFailure)
    }
}
