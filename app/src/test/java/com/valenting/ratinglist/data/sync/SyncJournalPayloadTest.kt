package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Random
import java.util.zip.Deflater

class SyncJournalPayloadTest {
    private val sample = syncCollection()
    private val notes = sample.fields.last().id
    private val base = shared(sample.text(notes, "Été\n漢字😀\n".repeat(8000)))
    private val target = shared(sample.text(notes, "Changed\n漢字😀\n".repeat(8000)))
    private val full = SyncContentCodec.encode(base)
    private val delta = SyncContentCodec.encodeDelta(base, target)

    @Test fun compactedFullAndDeltaRestoreExactCanonicalBytesAndIdentities() {
        for (raw in listOf(full, delta)) {
            val packed = SyncJournalPayload.pack(raw)
            assertTrue(packed.size < raw.size / 10)
            val decoded = SyncJournalPayload.unpack(packed, raw.size.toLong())
            assertTrue(raw.contentEquals(decoded))
            assertEquals(SyncContentCodec.deltaBase(raw), SyncContentCodec.deltaBase(decoded))
            assertTrue(packed === SyncJournalPayload.compact(packed, raw.size.toLong()))
            val content = if (raw === full) SyncContentCodec.decode(decoded) else SyncContentCodec.decodeDelta(decoded, base)
            assertEquals(if (raw === full) base else target, content)
        }
    }

    @Test fun existingRawRecordsAndUnprofitablePayloadsRemainByteIdentical() {
        val raw = SyncContentCodec.encode(shared(sample))
        assertTrue(raw === SyncJournalPayload.pack(raw))
        assertTrue(raw === SyncJournalPayload.unpack(raw, raw.size.toLong()))
        // Exercise the wrapper's lossless byte boundary independently of the
        // subsequent canonical snapshot parser, with high entropy input.
        val random = ByteArray(16384).also { Random(1872).nextBytes(it); ByteBuffer.wrap(it).putInt(SyncContentCodec.MAGIC) }
        assertTrue(random === SyncJournalPayload.pack(random))
        assertTrue(random === SyncJournalPayload.compact(random, random.size.toLong()))
    }

    @Test fun rejectsEveryTruncationTrailingBytesAndDamagedStream() {
        val packed = SyncJournalPayload.pack(full)
        for (i in packed.indices) {
            assertTrue("Truncation $i", runCatching { SyncJournalPayload.unpack(packed.copyOf(i), Long.MAX_VALUE) }.isFailure)
        }
        assertTrue(runCatching { SyncJournalPayload.unpack(packed + byteArrayOf(0), Long.MAX_VALUE) }.isFailure)
        val damaged = packed.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        assertTrue(runCatching { SyncJournalPayload.unpack(damaged, Long.MAX_VALUE) }.isFailure)
    }

    @Test fun rejectsUnknownVersionInvalidExpansionAndUnrecognizedCanonicalHeader() {
        val packed = SyncJournalPayload.pack(full)
        fun header(offset: Int, value: Int) = packed.copyOf().apply { ByteBuffer.wrap(this).putInt(offset, value) }
        val bad = listOf(header(4, 2), header(8, -1), header(8, 11), header(8, packed.size),
            header(8, full.size - 1), header(8, full.size + 1), header(8, SyncContentCodec.MAX_BYTES + 1),
            ByteArray(16))
        for (bytes in bad) assertTrue(runCatching { SyncJournalPayload.unpack(bytes, Long.MAX_VALUE) }.isFailure)
    }

    @Test fun compressedAndRawPayloadsRespectRemainingDecodedBudgetBeforeAllocation() {
        val packed = SyncJournalPayload.pack(full)
        assertTrue(packed.size < full.size)
        for (payload in listOf(full, packed)) {
            assertTrue(full.contentEquals(SyncJournalPayload.unpack(payload, full.size.toLong())))
            for (limit in listOf(0L, full.size.toLong() - 1))
                assertTrue(runCatching { SyncJournalPayload.unpack(payload, limit) }.exceptionOrNull() is SyncJournalLimit)
        }
        val raw = SyncJournalPayload.unpack(packed, (full.size + delta.size).toLong())
        val remaining = full.size.toLong() + delta.size - raw.size
        assertTrue(delta.contentEquals(SyncJournalPayload.unpack(SyncJournalPayload.pack(delta), remaining)))
        assertTrue(runCatching { SyncJournalPayload.unpack(SyncJournalPayload.pack(delta), remaining - 1) }.exceptionOrNull() is SyncJournalLimit)
    }

    @Test fun rejectsNestedWrapperAndDictionaryStreams() {
        fun wrap(raw: ByteArray, dictionary: Boolean): ByteArray {
            val deflater = Deflater()
            try {
                if (dictionary) deflater.setDictionary("Rating List dictionary".toByteArray())
                deflater.setInput(raw); deflater.finish()
                val buffer = ByteArray(raw.size)
                val n = deflater.deflate(buffer); assertTrue(deflater.finished())
                return ByteBuffer.allocate(12 + n).putInt(SyncJournalPayload.MAGIC).putInt(1).putInt(raw.size).put(buffer, 0, n).array()
            } finally { deflater.end() }
        }
        val nested = full.copyOf().apply { ByteBuffer.wrap(this).putInt(SyncJournalPayload.MAGIC) }
        assertTrue(runCatching { SyncJournalPayload.unpack(wrap(nested, false), Long.MAX_VALUE) }.isFailure)
        assertTrue(runCatching { SyncJournalPayload.unpack(wrap(full, true), Long.MAX_VALUE) }.isFailure)
    }

    @Test fun seededUnicodeFullAndDeltaPayloadsRoundTripWithIdenticalHashes() {
        val random = Random(9322)
        repeat(50) { index ->
            val tokens = List(12) { "${random.nextInt()}\n漢字é😀" }
            val old = shared(sample.text(notes, tokens.joinToString("\n").repeat(10 + random.nextInt(20))))
            val next = shared(sample.text(notes, tokens.shuffled(kotlin.random.Random(index)).joinToString("\n").repeat(10 + random.nextInt(20))))
            val full = SyncContentCodec.encode(old)
            val delta = SyncContentCodec.encodeDelta(old, next)
            val restored = SyncJournalPayload.unpack(SyncJournalPayload.pack(full), full.size.toLong())
            val restoredDelta = SyncJournalPayload.unpack(SyncJournalPayload.pack(delta), delta.size.toLong())
            assertTrue(full.contentEquals(restored)); assertTrue(delta.contentEquals(restoredDelta))
            assertEquals(old, SyncContentCodec.decode(restored))
            assertEquals(next, SyncContentCodec.decodeDelta(restoredDelta, old))
            assertEquals(syncBytesHash(full), syncBytesHash(restored))
        }
    }

    @Test fun physicalCapacityUsesRawUntilNecessaryAndNeverExceedsExactRemainingBytes() {
        val packed = SyncJournalPayload.pack(full)
        assertTrue(full === SyncJournalPayload.fit(full, full.size.toLong()))
        assertTrue(packed.contentEquals(SyncJournalPayload.fit(full, full.size.toLong() - 1)))
        assertTrue(packed.contentEquals(SyncJournalPayload.fit(full, packed.size.toLong())))
        assertTrue(runCatching { SyncJournalPayload.fit(full, packed.size.toLong() - 1) }.exceptionOrNull() is SyncJournalLimit)
    }

}
