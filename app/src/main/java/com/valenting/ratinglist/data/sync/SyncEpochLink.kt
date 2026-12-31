package com.valenting.ratinglist.data.sync

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** Immutable one-hop checkpoint link. Two devices checkpointing the same
 * predecessor produce exactly the same successor scope, root and link bytes.
 * A different predecessor is NOT a later winner, but a competing proposal. */
internal class SyncEpochLink private constructor(val source: SyncScope, val predecessorId: String,
    val successorRootId: String) {
    init { require(predecessorId.matches(DIGEST) && successorRootId.matches(DIGEST)) }
    val successor: SyncScope = successorOf(source, predecessorId)
    val id: String get() = syncBytesHash(encode())
    override fun equals(other: Any?): Boolean = other is SyncEpochLink && source == other.source &&
        predecessorId == other.predecessorId && successorRootId == other.successorRootId
    override fun hashCode(): Int = id.hashCode()
    fun encode(): ByteArray = listOf("RLS-EPOCH", VERSION.toString(), SyncCommit.VERSION.toString(),
        source.profileId, source.epochId, predecessorId, successor.epochId, successorRootId).joinToString("\n")
        .toByteArray(Charsets.US_ASCII)

    companion object {
        const val VERSION = 1
        const val MAX_BYTES = 512
        private val DIGEST = Regex("[0-9a-f]{64}")

        fun successorOf(source: SyncScope, predecessorId: String): SyncScope {
            require(predecessorId.matches(DIGEST))
            val bytes = MessageDigest.getInstance("SHA-256").digest(
                "rating-list-sync-epoch-v1\n${source.profileId}\n${source.epochId}\n$predecessorId".toByteArray(Charsets.US_ASCII))
            // Deterministic application-defined UUID. Its namespace is bound
            // to the source and exact predecessor; this is not authentication.
            bytes[6] = ((bytes[6].toInt() and 15) or 128).toByte()
            bytes[8] = ((bytes[8].toInt() and 63) or 128).toByte()
            val buffer = ByteBuffer.wrap(bytes)
            return SyncScope(source.profileId, UUID(buffer.long, buffer.long).toString()).also { require(it != source) }
        }

        fun from(predecessor: SyncCommit): SyncEpochLink {
            val next = successorOf(predecessor.scope, predecessor.id)
            val root = SyncCommit.create(next, emptyList(), predecessor.content)
            return SyncEpochLink(predecessor.scope, predecessor.id, root.id)
        }

        fun decode(bytes: ByteArray): SyncEpochLink {
            require(bytes.size in 1..MAX_BYTES)
            val fields = bytes.toString(Charsets.US_ASCII).split('\n')
            require(fields.size == 8 && fields[0] == "RLS-EPOCH" && fields[1] == VERSION.toString() &&
                fields[2] == SyncCommit.VERSION.toString()) { "Unsupported epoch link" }
            val link = SyncEpochLink(SyncScope(fields[3], fields[4]), fields[5], fields[7])
            require(link.successor.epochId == fields[6] && link.encode().contentEquals(bytes)) { "Invalid epoch link" }
            return link
        }
    }
}
