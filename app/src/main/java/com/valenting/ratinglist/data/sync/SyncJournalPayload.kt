package com.valenting.ratinglist.data.sync

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Optional local-only, lossless wrapper for RPSC/RPSD payloads.
 * It never changes a canonical content fingerprint, delta dependency, causal
 * commit, portable backup, or Drive wire bytes. Raw public payloads remain valid.
 * Do not use compressed length as a bound on decoded or reconstructed work. */
internal object SyncJournalPayload {
    internal const val MAGIC = 0x5250535A // RPSZ
    private const val VERSION = 1
    private const val HEADER = 12
    private const val MIN_SAVING = 64
    private const val BUFFER = 16 * 1024
    private const val MIN_COMPRESS = 1024

    private fun canonicalHeader(bytes: ByteArray): Boolean = bytes.size >= 12 &&
        ByteBuffer.wrap(bytes).int in setOf(SyncContentCodec.MAGIC, SyncContentCodec.DELTA_MAGIC)

    /** The caller supplies verified canonical raw bytes. If compression does
     * not make a meaningful saving, keep the exact existing representation. */
    fun pack(raw: ByteArray): ByteArray {
        require(raw.size in 12..SyncContentCodec.MAX_BYTES && canonicalHeader(raw))
        if (raw.size < MIN_COMPRESS) return raw
        val limit = raw.size - MIN_SAVING
        val out = ByteArrayOutputStream(minOf(raw.size, BUFFER))
        out.write(ByteBuffer.allocate(HEADER).putInt(MAGIC).putInt(VERSION).putInt(raw.size).array())
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            deflater.setInput(raw)
            deflater.finish()
            val buffer = ByteArray(BUFFER)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                check(count > 0 || deflater.finished()) { "Stalled sync compression" }
                if (count > limit - out.size()) return raw
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        } finally { deflater.end() }
    }

    /** Strict single zlib stream, exact declared expansion and no trailing
     * bytes, nested wrapper, dictionary, or unbounded allocation. The caller
     * still verifies the actual canonical content and its original pins. */
    fun unpack(stored: ByteArray, remaining: Long): ByteArray {
        require(stored.size in 12..SyncContentCodec.MAX_BYTES)
        val header = ByteBuffer.wrap(stored)
        if (header.int != MAGIC) {
            if (stored.size > remaining) throw SyncJournalLimit()
            require(canonicalHeader(stored)) { "Unknown sync storage encoding" }
            return stored
        }
        require(header.int == VERSION) { "Unknown compressed sync storage version" }
        val size = header.int
        require(size in 12..SyncContentCodec.MAX_BYTES && stored.size < size) { "Invalid compressed sync storage size" }
        if (size > remaining) throw SyncJournalLimit()
        val raw = ByteArray(size)
        val inflater = Inflater()
        try {
            inflater.setInput(stored, HEADER, stored.size - HEADER)
            var offset = 0
            while (offset < size && !inflater.finished()) {
                val count = inflater.inflate(raw, offset, size - offset)
                require(count > 0 || inflater.finished()) { "Incomplete compressed sync storage" }
                offset += count
            }
            require(offset == size) { "Short compressed sync storage" }
            if (!inflater.finished()) {
                // Consume a possible final checksum without allowing any
                // additional expanded byte past the declared allocation.
                require(inflater.inflate(ByteArray(1)) == 0) { "Excess compressed sync storage" }
            }
            require(inflater.finished() && inflater.remaining == 0 && canonicalHeader(raw)) { "Invalid compressed sync storage" }
            return raw
        } finally { inflater.end() }
    }

    /** Preserve ordinary raw writes unless physical capacity requires a
     * smaller representation. This is not a relaxation of logical limits. */
    fun fit(raw: ByteArray, physicalRemaining: Long): ByteArray {
        if (raw.size <= physicalRemaining) return raw
        val packed = pack(raw)
        if (packed.size > physicalRemaining) throw SyncJournalLimit()
        return packed
    }

    fun compact(stored: ByteArray, remaining: Long): ByteArray {
        val raw = unpack(stored, remaining)
        // Already compacted data is immutable; do not make platform-specific
        // compression differences cause repeated rewrites.
        return if (raw === stored) pack(raw) else stored
    }
}
