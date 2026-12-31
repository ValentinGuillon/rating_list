package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.data.local.FieldValueEntity
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class SyncContentCodecTest {
    private val base = syncCollection()

    @Test fun emptyAndPopulatedContentHaveExactDeterministicRoundTrips() {
        for (content in listOf(shared(), shared(base), shared(base, syncCollection(500, 2)))) {
            val bytes = SyncContentCodec.encode(content)
            val decoded = SyncContentCodec.decode(bytes)
            assertEquals(content, decoded)
            assertEquals(content.fingerprint, decoded.fingerprint)
            assertEquals(content.imageHashes, decoded.imageHashes)
            assertTrue(bytes.contentEquals(SyncContentCodec.encode(decoded)))
        }
    }

    @Test fun rowOrderAndDeviceBrowsingDoNotAffectBytes() {
        val alternative = base.copy(collection = base.collection.copy(sortFieldId = base.fields[1].id, descending = true),
            fields = base.fields.reversed(), cards = base.cards.reversed(), values = base.values.reversed())
        assertTrue(SyncContentCodec.encode(shared(base)).contentEquals(SyncContentCodec.encode(shared(alternative))))
    }

    @Test fun unicodeNotepadAndLargeStringsDoNotUseModifiedUtfOrTruncate() {
        val text = "Été\n漢字\u0000😀\n".repeat(30_000)
        val content = shared(base.text(base.fields[1].id, text))
        val encoded = SyncContentCodec.encode(content)
        assertTrue(encoded.size > 300_000)
        val decoded = SyncContentCodec.decode(encoded)
        assertEquals(content, decoded)
        assertEquals(text, decoded.collections.single().values.single { it.fieldId == base.fields[1].id }.textValue)
    }

    @Test fun datesKeepExactOccurrenceIdentityAndReminderWithoutActivation() {
        val dateField = base.fields[1].copy(type = "DATE")
        val reminder = DateReminder(PartialDate.decode("@1/2/29/10/0/0"), true, 3600, true, null)
        val entries = listOf(DateEntryMetadata(syncId(999), reminder, "${syncId(998)}/${syncId(997)}"), DateEntryMetadata(syncId(996)))
        val dateRow = FieldValueEntity(base.cards.single().id, dateField.id, base.collection.id, textValue = "@1/2/29,@1/2/29",
            dateEntryMetadata = DateEntryMetadataCodec.encode(entries))
        val input = base.copy(fields = listOf(base.fields.first(), dateField), values = listOf(base.values.first(), dateRow))
        val decoded = SyncContentCodec.decode(SyncContentCodec.encode(shared(input)))
        val actual = DateEntryMetadataCodec.decode(requireNotNull(decoded.collections.single().values.single { it.fieldId == dateField.id }.dateEntryMetadata))
        assertEquals(entries.map { it.copy(activation = null) }, actual)
    }

    @Test fun unknownAndExactAddedTimestampsRemainUnchanged() {
        for (time in listOf(null, 0L, -1L, Long.MAX_VALUE, Long.MIN_VALUE)) {
            val content = shared(base.copy(cards = listOf(base.cards.single().copy(addedAt = time))))
            assertEquals(time, SyncContentCodec.decode(SyncContentCodec.encode(content)).collections.single().cards.single().addedAt)
        }
    }

    @Test fun rejectsUnknownMagicVersionAndTrailingData() {
        val bytes = SyncContentCodec.encode(shared(base))
        for (offset in listOf(0, 4)) {
            val changed = bytes.copyOf().apply { this[offset] = 127 }
            assertTrue(runCatching { SyncContentCodec.decode(changed) }.isFailure)
        }
        assertTrue(runCatching { SyncContentCodec.decode(bytes + 0.toByte()) }.isFailure)
    }

    @Test fun publicContentDoesNotAcceptDevelopmentLayoutDiscriminators() {
        val content = shared(base)
        val full = SyncContentCodec.encode(content)
        val delta = SyncContentCodec.encodeDelta(content, shared(base.rename("Changed")))
        assertEquals(1, SyncContentCodec.VERSION)
        val oldFull = full.copyOf().also { ByteBuffer.wrap(it).putInt(0x524C5343) }
        val oldDelta = delta.copyOf().also { ByteBuffer.wrap(it).putInt(0x524C5344) }
        assertTrue(runCatching { SyncContentCodec.decode(oldFull) }.isFailure)
        assertTrue(runCatching { SyncContentCodec.decodeDelta(oldDelta, content) }.isFailure)
        assertTrue(runCatching { SyncJournalPayload.unpack(oldFull, oldFull.size.toLong()) }.isFailure)
        assertTrue(runCatching { SyncJournalPayload.unpack(oldDelta, oldDelta.size.toLong()) }.isFailure)
    }

    @Test fun rejectsEveryTruncationOfSmallSnapshot() {
        val bytes = SyncContentCodec.encode(shared(base))
        for (n in bytes.indices) assertTrue("Truncation at $n", runCatching { SyncContentCodec.decode(bytes.copyOf(n)) }.isFailure)
    }

    @Test fun rejectsNegativeAndUnboundedLengthAndRowCountBeforeAllocation() {
        val bytes = SyncContentCodec.encode(shared(base))
        for (offset in listOf(8, 12)) for (invalid in listOf(Int.MAX_VALUE, Int.MIN_VALUE, -2)) {
            val changed = bytes.copyOf()
            ByteBuffer.wrap(changed).putInt(offset, invalid)
            assertTrue(runCatching { SyncContentCodec.decode(changed) }.isFailure)
        }
    }

    @Test fun rejectsMalformedUtf8AndNoncanonicalBoolean() {
        val bytes = SyncContentCodec.encode(shared(base))
        val badText = bytes.copyOf().apply { this[16] = 0xff.toByte() }
        assertTrue(runCatching { SyncContentCodec.decode(badText) }.isFailure)
        val flag = 12 + 4 + base.collection.id.length + 4 + base.collection.name.toByteArray().size
        val badFlag = bytes.copyOf().apply { this[flag] = 2 }
        assertTrue(runCatching { SyncContentCodec.decode(badFlag) }.isFailure)
    }

    @Test fun exactRepresentationsAndOrderedImageHashesRoundTrip() {
        val number = base.fields[0].copy(type = "NUMBER")
        val images = base.fields[1].copy(type = "IMAGES")
        val first = "f".repeat(64); val second = "0".repeat(64)
        val input = base.copy(fields = listOf(number, images), values = listOf(
            base.values[0].copy(textValue = null, numberValue = "0.5,2/4,1/2,2/4"),
            base.values[1].copy(textValue = "$first,$second")))
        val content = shared(input)
        val decoded = SyncContentCodec.decode(SyncContentCodec.encode(content))
        assertEquals(content, decoded)
        assertEquals(setOf(first, second), decoded.imageHashes)
    }
    @Test fun hiddenCollectionIsSharedContentAndFullAndDeltaRoundTrip() {
        val normal = shared(base)
        val hidden = shared(base.copy(collection = base.collection.copy(hidden = true)))
        assertNotEquals(normal.fingerprint, hidden.fingerprint)
        val bytes = SyncContentCodec.encode(hidden)
        assertEquals(hidden, SyncContentCodec.decode(bytes))
        assertEquals(hidden, SyncContentCodec.decodeDelta(SyncContentCodec.encodeDelta(normal, hidden), normal))
        assertTrue(SyncLocalProjection.project(hidden, normal.collections).single().collection.hidden)
        // Missing or malformed hidden flags cannot be decoded as the public layout.
        val flag = 12 + 4 + base.collection.id.length + 4 + base.collection.name.toByteArray().size + 1
        assertTrue(runCatching { SyncContentCodec.decode(bytes.copyOf().apply { this[flag] = 2 }) }.isFailure)
        val withoutHidden = bytes.copyOfRange(0, flag) + bytes.copyOfRange(flag + 1, bytes.size)
        assertTrue(runCatching { SyncContentCodec.decode(withoutHidden) }.isFailure)
    }

}
