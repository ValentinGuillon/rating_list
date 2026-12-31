package com.valenting.ratinglist.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Collections
import java.util.UUID

/** A compact proposed successor, NOT an applied epoch, backup, or deletion
 * receipt. Unlike the old archival prototype this contains only the current
 * root and bounded evidence about the exact predecessor and registrations.
 * Old ancestry is required to PREPARE it, not to decode its successor root.
 * The future writer fence must accept it before a reader can use that root. */
internal class SyncCompactCheckpoint private constructor(val target: SyncRemoteTarget,
    val sourceManifestHash: String, val registryHash: String, val link: SyncEpochLink,
    val root: SyncCommit, acknowledgements: Map<String, String>, private val bytes: ByteArray) {
    val acknowledgements: Map<String, String> = Collections.unmodifiableMap(acknowledgements.toSortedMap())
    val id: String = syncBytesHash(bytes)
    val successorManifestHash: String = syncManifestHash(SyncEpochChain.verify(root.scope, listOf(root)))
    val currentImages: Set<String> get() = root.content.imageHashes
    fun encode(): ByteArray = bytes.copyOf()

    companion object {
        const val VERSION = 1
        const val MAX_DEVICES = 4096
        const val MAX_BYTES = SyncWireCommit.MAX_BYTES + 512 * 1024
        private const val MAGIC = 0x524c534b // RLSK
        private val digest = Regex("[0-9a-f]{64}")
        private fun uuid(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
        private fun targetHash(target: SyncRemoteTarget): String {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeUTF("RLS-COMPACT-CHECKPOINT-TARGET-1")
                out.writeUTF(target.accountId); out.writeUTF(target.namespace)
                out.writeUTF(target.scope.profileId); out.writeUTF(target.scope.epochId)
            }
            return syncBytesHash(bytes.toByteArray())
        }
        private fun DataOutputStream.blob(bytes: ByteArray) { writeInt(bytes.size); write(bytes) }
        private fun DataInputStream.blob(max: Int): ByteArray {
            val size = readInt(); require(size in 1..max && size <= available())
            return ByteArray(size).also(::readFully)
        }
        private fun canonical(target: SyncRemoteTarget, sourceHash: String, registryHash: String,
            link: SyncEpochLink, root: SyncCommit, acks: Map<String, String>): ByteArray {
            require(sourceHash.matches(digest) && registryHash.matches(digest))
            require(link.source.profileId == target.scope.profileId && root.scope == link.successor &&
                root.kind == SyncCommitKind.ROOT && root.parents.isEmpty() && root.id == link.successorRootId)
            require(acks.size in 1..MAX_DEVICES && acks.keys.all(::uuid) && acks.values.all(digest::matches))
            val output = ByteArrayOutputStream()
            DataOutputStream(output).use { out ->
                out.writeInt(MAGIC); out.writeInt(VERSION); out.writeInt(SyncCommit.VERSION); out.writeInt(SyncWireCommit.VERSION)
                out.writeUTF(targetHash(target)); out.writeUTF(sourceHash); out.writeUTF(registryHash)
                out.blob(link.encode()); out.writeInt(acks.size)
                acks.toSortedMap().forEach { (replica, event) -> out.writeUTF(replica); out.writeUTF(event) }
                out.blob(SyncWireCommit.encode(root, emptyMap()))
            }
            return output.toByteArray().also { require(it.size <= MAX_BYTES) }
        }

        /** Exact active acknowledgement coverage, including the identity and
         * disposition of every observed registration. Liveness by itself is
         * insufficient. The inventory is already account-verified by the
         * registry, and this calculation does not make it transactional. */
        fun prepare(target: SyncRemoteTarget, chain: SyncEpochChain,
            inventory: SyncDeviceInventory): SyncRetirementPreparation? {
            require(target.scope == chain.origin)
            val head = chain.readyHead() ?: return null
            val history = chain.activeHistory
            val graph = SyncGraph.build(history.associateBy { it.id }) ?: return null
            if (history.any { !graph.isAncestor(it.id, head.id) }) return null
            if (history.isEmpty() || (history.size == 1 && inventory.devices.values.none { it.status != SyncDeviceStatus.ACTIVE })) return null
            val registryHash = syncRetirementRegistryHash(target, inventory) ?: return null
            val active = inventory.devices.values.filter { it.status == SyncDeviceStatus.ACTIVE }
            if (active.size !in 1..MAX_DEVICES) return null // only currently active acknowledgements are bounded
            val acks = linkedMapOf<String, String>()
            for (device in active) {
                val receipt = device.acknowledgement ?: return null
                val event = receipt.event
                if (event.kind != SyncDeviceEventKind.ACKNOWLEDGED || event.epochId != head.scope.epochId ||
                    event.commitId != head.id) return null
                acks[device.replicaId] = event.id
            }
            val link = SyncEpochLink.from(head)
            val root = SyncCommit.create(link.successor, emptyList(), head.content)
            val source = syncManifestHash(chain)
            val checkpoint = SyncCompactCheckpoint(target, source, registryHash, link, root, acks,
                canonical(target, source, registryHash, link, root, acks))
            return SyncRetirementPreparation(checkpoint, history.map { it.id }.toSet(), chain.requiredImageHashes - root.content.imageHashes, inventory.observedAt)
        }

        /** Self-contained successor validation. This is intentionally NOT an
         * authorization to select it in place of the currently accepted
         * generation. A slot winner and authenticated object verification are
         * separate from decoding. */
        fun decode(target: SyncRemoteTarget, bytes: ByteArray): SyncCompactCheckpoint {
            require(bytes.size in 1..MAX_BYTES)
            val input = DataInputStream(ByteArrayInputStream(bytes))
            require(input.readInt() == MAGIC && input.readInt() == VERSION && input.readInt() == SyncCommit.VERSION &&
                input.readInt() == SyncWireCommit.VERSION && input.readUTF() == targetHash(target))
            val source = input.readUTF(); val registry = input.readUTF()
            val link = SyncEpochLink.decode(input.blob(SyncEpochLink.MAX_BYTES))
            val count = input.readInt(); require(count in 1..MAX_DEVICES)
            val acks = linkedMapOf<String, String>()
            repeat(count) { require(acks.put(input.readUTF(), input.readUTF()) == null) }
            val root = SyncWireCommit.parse(input.blob(SyncWireCommit.MAX_BYTES)).materialize(link.successorRootId, emptyMap())
            require(input.available() == 0 && canonical(target, source, registry, link, root, acks).contentEquals(bytes))
            return SyncCompactCheckpoint(target, source, registry, link, root, acks, bytes.copyOf())
        }
    }
}

/** Candidate sets are computed from the verified old graph and current root.
 * They are NOT deletion lists. Unobserved publications, legacy clients and
 * in-flight writers still need a separate, accepted generation fence. */
internal class SyncRetirementPreparation(val checkpoint: SyncCompactCheckpoint, oldIds: Set<String>, images: Set<String>, val observedAt: Long) {
    val coveredCommitIds: Set<String> = Collections.unmodifiableSet(oldIds.toSet())
    val historicalOnlyImages: Set<String> = Collections.unmodifiableSet(images.toSet())
}

internal fun syncManifestHash(chain: SyncEpochChain): String =
    syncBytesHash(SyncChainManifest.from(chain).encode().toByteArray(Charsets.US_ASCII))

/** Stable hash of selected registry evidence, not the current clock value.
 * Expiry changes the disposition and therefore the digest. Missing/invalid
 * receipts cannot be interpreted as expired, acknowledged, or disconnected. */
internal fun syncRetirementRegistryHash(target: SyncRemoteTarget, inventory: SyncDeviceInventory): String? {
    if (inventory.observedAt <= 0 || inventory.devices.isEmpty()) return null
    // Hash the complete observed disposition, even if many inactive
    // identities have accumulated since a prior transition. Only active
    // acknowledgement evidence is subject to MAX_DEVICES.
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    val sink = object : java.io.OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }
    DataOutputStream(java.security.DigestOutputStream(sink, digest)).use { out ->
        out.writeUTF("RLS-RETIREMENT-REGISTRY-1")
        out.writeUTF(target.accountId); out.writeUTF(target.namespace); out.writeUTF(target.scope.profileId)
        for ((id, device) in inventory.devices.toSortedMap()) {
            if (id != device.replicaId || device.status == SyncDeviceStatus.UNREGISTERED) return null
            val contact = device.lastContact; val ack = device.acknowledgement; val terminal = device.disconnection
            val receipts = listOfNotNull(contact, ack, terminal)
            if (receipts.isEmpty() || receipts.map { it.event.installationId }.distinct().size != 1 || receipts.any {
                it.event.replicaId != id || it.event.profileId != target.scope.profileId || it.event.namespace != target.namespace ||
                    it.createdAt <= 0 || it.createdAt - inventory.observedAt > 5_000
            }) return null
            if (contact?.event?.kind == SyncDeviceEventKind.DISCONNECTED ||
                ack?.let { it.event.kind != SyncDeviceEventKind.ACKNOWLEDGED } == true ||
                terminal?.let { it.event.kind != SyncDeviceEventKind.DISCONNECTED } == true) return null
            // ACKNOWLEDGED also counts as a contact in the real registry.
            if (ack != null && (contact == null || ack.createdAt > contact.createdAt)) return null
            val status = when {
                terminal != null -> SyncDeviceStatus.DISCONNECTED
                contact == null -> return null
                inventory.observedAt - contact.createdAt >= SyncDeviceRegistry.EXPIRY_MS -> SyncDeviceStatus.EXPIRED
                else -> SyncDeviceStatus.ACTIVE
            }
            if (status != device.status) return null
            out.writeUTF(id); out.writeUTF(status.name)
            for (receipt in listOf(contact, ack, terminal)) {
                out.writeBoolean(receipt != null)
                if (receipt != null) { out.writeUTF(receipt.event.id); out.writeLong(receipt.createdAt) }
            }
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}
