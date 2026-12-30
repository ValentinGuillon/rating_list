package com.valenting.ratinglist.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Independent, versioned wire envelope. Neither a portable backup nor the
 * local journal's storage representation. A logical commit has exactly one
 * canonical wire encoding, including when two replicas publish it concurrently. */
internal object SyncWireCommit {
    const val VERSION = 1
    const val MAX_BYTES = SyncContentCodec.MAX_BYTES + 8192
    private const val MAGIC = 0x524C5357 // RLSW
    private val digest = Regex("[0-9a-f]{64}")

    fun encode(commit: SyncCommit, known: Map<String, SyncCommit>): ByteArray {
        require(commit.parents.size <= SyncGraph.MAX_FRONTIER)
        val parents = commit.parents.map { id ->
            requireNotNull(known[id]).also { require(it.id == id && it.scope == commit.scope) }
        }
        // Deterministic independent of journal layout or receipt order. The
        // first sorted causal parent is the only permitted delta base. A
        // root always contains a full snapshot; other commits use a full
        // checkpoint when their exact delta is not smaller. Replay is iterative.
        val full = SyncContentCodec.encode(commit.content)
        val delta = parents.firstOrNull()?.let {
            try { SyncContentCodec.encodeDelta(it.content, commit.content) }
            catch (_: SyncEncodingLimit) { null }
        }
        val payload = if (delta != null && delta.size < full.size) delta else full
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(SyncCommit.VERSION)
            out.writeUTF(commit.scope.profileId)
            out.writeUTF(commit.scope.epochId)
            out.writeUTF(commit.kind.name)
            out.writeUTF(commit.resolutionOf.orEmpty())
            out.writeInt(commit.parents.size)
            commit.parents.forEach(out::writeUTF)
            out.writeUTF(commit.content.fingerprint)
            out.writeInt(payload.size)
            out.write(payload)
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    internal class Record private constructor(val scope: SyncScope, val kind: SyncCommitKind,
        val resolutionOf: String?, val parents: List<String>, val fingerprint: String,
        private val bytes: ByteArray, private val offset: Int) {
        fun materialize(expectedId: String, known: Map<String, SyncCommit>): SyncCommit {
            require(parents.all { known[it]?.scope == scope }) { "Missing wire parent" }
            val payload = bytes.copyOfRange(offset, bytes.size)
            val dependency = SyncContentCodec.deltaBase(payload)
            val content = if (dependency == null) SyncContentCodec.decode(payload) else {
                val parent = parents.firstOrNull()?.let(known::get)
                require(parent != null && parent.content.fingerprint == dependency) { "Wrong wire delta base" }
                SyncContentCodec.decodeDelta(payload, parent.content)
            }
            require(content.fingerprint == fingerprint) { "Wrong wire content identity" }
            val commit = SyncCommit.create(scope, parents, content, kind, resolutionOf)
            require(commit.id == expectedId && encode(commit, known).contentEquals(bytes)) { "Invalid or noncanonical wire commit" }
            return commit
        }
        companion object {
            fun parse(bytes: ByteArray): Record {
                require(bytes.size in 12..MAX_BYTES)
                val input = DataInputStream(ByteArrayInputStream(bytes))
                require(input.readInt() == MAGIC && input.readInt() == VERSION && input.readInt() == SyncCommit.VERSION) {
                    "Unsupported synchronization wire protocol"
                }
                val scope = SyncScope(input.readUTF(), input.readUTF())
                val kind = SyncCommitKind.valueOf(input.readUTF())
                val resolution = input.readUTF().takeIf { it.isNotEmpty() }
                require(if (kind == SyncCommitKind.RESOLUTION || kind == SyncCommitKind.RECOVERY) resolution?.matches(digest) == true else resolution == null)
                val count = input.readInt()
                require(count in 0..SyncGraph.MAX_FRONTIER && when (kind) {
                    SyncCommitKind.ROOT -> count == 0
                    SyncCommitKind.EDIT, SyncCommitKind.RECOVERY -> count == 1
                    SyncCommitKind.MERGE, SyncCommitKind.RESOLUTION -> count >= 2
                })
                val parents = List(count) { input.readUTF().also { require(digest.matches(it)) } }
                require(parents == parents.distinct().sorted()) { "Invalid wire parent order" }
                val fingerprint = input.readUTF().also { require(digest.matches(it)) }
                val size = input.readInt()
                require(size in 12..SyncContentCodec.MAX_BYTES && size == input.available()) { "Wrong wire payload size" }
                return Record(scope, kind, resolution, frozen(parents), fingerprint, bytes, bytes.size - size)
            }
        }
    }

    fun parse(bytes: ByteArray): Record = Record.parse(bytes)
}
