package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.readBounded
import java.io.File
import java.util.UUID

internal class SyncDeviceRegistryBlocked : IllegalStateException("Device registry is incomplete or inconsistent")
internal class SyncDeviceInactive : IllegalStateException("Device registration expired or disconnected")
internal enum class SyncDeviceStatus { UNREGISTERED, ACTIVE, EXPIRED, DISCONNECTED }
internal enum class SyncDeviceEventKind { CONTACT, ACKNOWLEDGED, DISCONNECTED }

/** A record is scoped to an anonymous installation and its durable journal
 * replica. CONTACT never acknowledges a commit. ACKNOWLEDGED is emitted only
 * after an exact current exchange. DISCONNECTED is terminal for this replica,
 * never an acknowledgement of the local state at unlink. Server-created timestamps are supplied by the transport, not by authors. */
internal data class SyncDeviceEvent(val profileId: String, val namespace: String,
    val replicaId: String, val installationId: String, val epochId: String,
    val commitId: String, val stateId: String, val revision: Long, val kind: SyncDeviceEventKind, val nonce: String) {
    init {
        require(namespace in setOf("debug", "release"))
        require(listOf(profileId, replicaId, installationId, epochId, stateId, nonce).all(::registryUuid))
        require(commitId.matches(Regex("[0-9a-f]{64}")) && revision >= 0)
        // A terminal record is identity-only and deterministic. It must not
        // claim coverage of the content at the time of disconnection. Retrying
        // a lost response after further local edits creates the SAME record.
        if (kind == SyncDeviceEventKind.DISCONNECTED) require(epochId == replicaId &&
            commitId == "0".repeat(64) && stateId == replicaId && revision == 0L && nonce == replicaId)
    }
    fun encode(): ByteArray = listOf("1", profileId, namespace, replicaId, installationId, epochId,
        commitId, stateId, revision.toString(), kind.name, nonce).joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
    val id get() = syncBytesHash(encode())
    fun belongsTo(binding: SyncEnrollmentRow): Boolean = profileId == binding.profileId && namespace == binding.namespace && replicaId == binding.replicaId
    fun matches(binding: SyncEnrollmentRow): Boolean = belongsTo(binding) && kind != SyncDeviceEventKind.DISCONNECTED &&
        epochId == binding.epochId && commitId == binding.appliedCommitId && stateId == binding.appliedStateId
    companion object {
        fun from(binding: SyncEnrollmentRow, installationId: String, kind: SyncDeviceEventKind) =
            if (kind == SyncDeviceEventKind.DISCONNECTED) SyncDeviceEvent(binding.profileId, binding.namespace,
                binding.replicaId, installationId, binding.replicaId, "0".repeat(64), binding.replicaId, 0, kind, binding.replicaId)
            else SyncDeviceEvent(binding.profileId, binding.namespace, binding.replicaId, installationId, binding.epochId,
                binding.appliedCommitId, binding.appliedStateId, binding.journalRevision, kind, UUID.randomUUID().toString())
        fun decode(bytes: ByteArray): SyncDeviceEvent {
            require(bytes.size in 1..1024)
            val p = bytes.toString(Charsets.UTF_8).split('\n')
            require(p.size == 12 && p[0] == "1" && p[11].isEmpty())
            return SyncDeviceEvent(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8].toLong(), SyncDeviceEventKind.valueOf(p[9]), p[10])
                .also { require(it.encode().contentEquals(bytes)) }
        }
    }
}

private fun registryUuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
internal fun deviceRegistryPrefix(namespace: String): String {
    require(namespace in setOf("debug", "release"))
    // Deliberately separate from commit/image and legacy backup inventories.
    return "rating-list-device-registry-$namespace-"
}
internal data class SyncDeviceReceipt(val event: SyncDeviceEvent, val createdAt: Long)
internal data class SyncDeviceRegistration(val replicaId: String, val status: SyncDeviceStatus,
    val lastContact: SyncDeviceReceipt?, val acknowledgement: SyncDeviceReceipt?, val disconnection: SyncDeviceReceipt?)
internal data class SyncDeviceInventory(val observedAt: Long, val devices: Map<String, SyncDeviceRegistration>)

/** Persist the latest verified record for this local replica. A stale/partial
 * listing cannot make a previously registered local device look unregistered.
 * The local installation ID is not included in portable backup or OS backup. */
internal data class SyncDeviceFence(val replicaId: String, val recordId: String) {
    init { require(registryUuid(replicaId) && recordId.matches(Regex("[0-9a-f]{64}"))) }
}
internal interface SyncDeviceMemory {
    val installationId: String
    fun fence(): SyncDeviceFence?
    fun remember(fence: SyncDeviceFence)
    fun pendingDisconnection(): String?
    fun beginDisconnection(replicaId: String)
}

internal fun syncDeviceEventName(event: SyncDeviceEvent) = "${deviceRegistryPrefix(event.namespace)}${event.profileId}-${event.replicaId}-${event.id}.bin"
internal fun syncDeviceEventProperties(event: SyncDeviceEvent) = mapOf("deviceRegistry" to "1", "hash" to event.id,
    "profile" to event.profileId, "variant" to event.namespace, "replica" to event.replicaId,
    "installation" to event.installationId, "epoch" to event.epochId, "commit" to event.commitId,
    "state" to event.stateId, "revision" to event.revision.toString(), "event" to event.kind.name,
    "nonce" to event.nonce)

/** Immutable device lifecycle registry. A snapshot is evidence of observed
 * registrations, NOT a global writer lock or permission to delete history.
 * Older clients can still write the existing sync namespace. */
internal class SyncDeviceRegistry(private val files: CloudFiles, private val accountId: String,
    private val namespace: String, private val memory: SyncDeviceMemory,
    private val serverTime: suspend () -> Long, private val authorizedAccountId: suspend () -> String) {
    companion object {
        const val DAY_MS = 86_400_000L
        const val INACTIVITY_MS = 365 * DAY_MS
        // Coalesce unchanged contacts to one per day. The extra day prevents
        // expiring a device earlier than 365 days since an unrecorded contact.
        const val RENEW_MS = DAY_MS
        const val EXPIRY_MS = INACTIVITY_MS + RENEW_MS
        private const val MAX_RECORDS = 200_000
        private const val CLOCK_TOLERANCE_MS = 5_000L
    }
    private val prefix = deviceRegistryPrefix(namespace)
    init { require(registryUuid(memory.installationId) && accountId.isNotBlank()) }
    private suspend fun checkAccount() { require(authorizedAccountId() == accountId) }
    private fun checkBinding(binding: SyncEnrollmentRow) {
        require(binding.accountId == accountId && binding.namespace == namespace)
    }
    private suspend fun listing(): List<CloudFile> {
        checkAccount()
        val all = files.list()
        require(all.size <= MAX_RECORDS && all.map { it.id }.distinct().size == all.size)
        return all.filter { it.name.startsWith(prefix) }.sortedBy { it.id }
    }
    private suspend fun read(file: CloudFile, requireReadback: Boolean = false): SyncDeviceReceipt {
        require(file.id.matches(Regex("[A-Za-z0-9_-]+")) && file.size in 1..1024)
        // The service's output-only SHA-256 can verify the exact canonical
        // bytes reconstructed from metadata without one GET per old contact.
        val p = file.properties
        val event = SyncDeviceEvent(p.getValue("profile"), p.getValue("variant"), p.getValue("replica"),
            p.getValue("installation"), p.getValue("epoch"), p.getValue("commit"), p.getValue("state"),
            p.getValue("revision").toLong(), SyncDeviceEventKind.valueOf(p.getValue("event")), p.getValue("nonce"))
        val canonical = event.encode()
        require(canonical.size.toLong() == file.size)
        if (requireReadback || file.checksum == null) {
            val bytes = files.read(file.id) { it.readBounded(file.size) }
            require(bytes.contentEquals(canonical) && SyncDeviceEvent.decode(bytes) == event)
        }
        require(event.namespace == namespace && syncDeviceEventName(event) == file.name && syncDeviceEventProperties(event) == file.properties &&
            (file.checksum == null || file.checksum == event.id))
        return SyncDeviceReceipt(event, requireNotNull(file.createdAtMillis).also { require(it > 0) })
    }
    // Cache only hash-verified immutable records with exactly equal metadata.
    // The runtime reuses this instance within one exchange; bounded by listing.
    private val verified = mutableMapOf<CloudFile, SyncDeviceReceipt>()
    private suspend fun observe(profileId: String): Pair<SyncDeviceInventory, List<SyncDeviceReceipt>> {
        require(registryUuid(profileId))
        val before = listing()
        val records = before.map { file -> verified[file] ?: read(file).also { verified[file] = it } }
        if (before != listing()) throw SyncDeviceRegistryBlocked()
        val now = serverTime()
        checkAccount()
        require(now > 0 && records.all { it.createdAt <= now + CLOCK_TOLERANCE_MS })
        if (records.any { it.event.profileId != profileId }) throw SyncDeviceRegistryBlocked()
        val required = memory.fence()
        // Retired local replicas' fences do not carry into a different replica.
        val inventory = syncRegistryInventory(profileId, now, records)
        if (required != null && required.replicaId in inventory.devices && records.none { it.event.id == required.recordId })
            throw SyncDeviceRegistryBlocked()
        verified.keys.retainAll(before.toSet())
        return inventory to records
    }
    suspend fun inventory(profileId: String): SyncDeviceInventory = observe(profileId).first

    private suspend fun own(binding: SyncEnrollmentRow): Pair<SyncDeviceInventory, SyncDeviceRegistration> {
        checkBinding(binding)
        val (inventory, records) = observe(binding.profileId)
        return ownObserved(binding, inventory, records)
    }

    private fun ownObserved(binding: SyncEnrollmentRow, inventory: SyncDeviceInventory, records: List<SyncDeviceReceipt>): Pair<SyncDeviceInventory, SyncDeviceRegistration> {
        val required = memory.fence()
        if (required?.replicaId == binding.replicaId && records.none { it.event.id == required.recordId })
            throw SyncDeviceRegistryBlocked()
        val registration = inventory.devices[binding.replicaId] ?: SyncDeviceRegistration(binding.replicaId,
            SyncDeviceStatus.UNREGISTERED, null, null, null)
        val witness = registration.disconnection ?: registration.lastContact
        if (witness != null) {
            if (witness.event.installationId != memory.installationId) throw SyncDeviceRegistryBlocked()
            memory.remember(SyncDeviceFence(binding.replicaId, witness.event.id))
        }
        return inventory to registration
    }
    suspend fun registration(binding: SyncEnrollmentRow): SyncDeviceRegistration = own(binding).second

    /** Receipts from the just-verified accepted authority catalog. This only
     * skips a redundant read/renewal; it never creates coverage or registers
     * a replica. The server clock, durable fence and installation still apply. */
    suspend fun alreadyAcknowledged(binding: SyncEnrollmentRow, records: List<SyncDeviceReceipt>): Boolean {
        checkBinding(binding)
        if (disconnectionPending(binding)) throw SyncDeviceInactive()
        val now = serverTime()
        checkAccount()
        val (inventory, registration) = ownObserved(binding, syncRegistryInventory(binding.profileId, now, records), records)
        if (registration.status in setOf(SyncDeviceStatus.EXPIRED, SyncDeviceStatus.DISCONNECTED)) throw SyncDeviceInactive()
        val contact = registration.lastContact ?: return false
        val ack = registration.acknowledgement ?: return false
        return registration.status == SyncDeviceStatus.ACTIVE && ack.event.matches(binding) &&
            inventory.observedAt - contact.createdAt < RENEW_MS && inventory.observedAt - ack.createdAt < RENEW_MS
    }
    fun disconnectionPending(binding: SyncEnrollmentRow): Boolean {
        checkBinding(binding)
        return memory.pendingDisconnection() == binding.replicaId
    }

    /** The first root must be committed before recording a new registration:
     * otherwise an interrupted first upload could leave a registry-only
     * phantom profile on an otherwise empty account. Existing terminal or
     * expired identities cannot use that bootstrap exception. */
    suspend fun requireBootstrapAllowed(binding: SyncEnrollmentRow) {
        if (disconnectionPending(binding)) throw SyncDeviceInactive()
        if (registration(binding).status in setOf(SyncDeviceStatus.EXPIRED, SyncDeviceStatus.DISCONNECTED)) throw SyncDeviceInactive()
    }

    private suspend fun append(binding: SyncEnrollmentRow, kind: SyncDeviceEventKind, scratch: File): SyncDeviceRegistration {
        checkBinding(binding); checkAccount()
        val event = SyncDeviceEvent.from(binding, memory.installationId, kind)
        require(scratch.isDirectory)
        val temp = File.createTempFile("sync-device-", ".bin", scratch)
        try {
            temp.writeBytes(event.encode())
            val saved = files.create(syncDeviceEventName(event), temp, syncDeviceEventProperties(event))
            val receipt = read(saved, requireReadback = true)
            require(receipt.event == event)
            checkAccount()
            // Remember a verified successful create before requiring a fresh
            // list. A lost list/response must not authorize implicit rejoin.
            memory.remember(SyncDeviceFence(binding.replicaId, event.id))
            return own(binding).second
        } finally { temp.delete() }
    }
    /** Must be called before any ordinary publication by this replica. A
     * contact event never upgrades an unverified local state into coverage. */
    suspend fun contact(binding: SyncEnrollmentRow, scratch: File) {
        if (disconnectionPending(binding)) throw SyncDeviceInactive()
        val (inventory, registration) = own(binding)
        if (registration.status in setOf(SyncDeviceStatus.EXPIRED, SyncDeviceStatus.DISCONNECTED)) throw SyncDeviceInactive()
        val previous = registration.lastContact
        if (previous == null || inventory.observedAt - previous.createdAt >= RENEW_MS) {
            if (append(binding, SyncDeviceEventKind.CONTACT, scratch).status != SyncDeviceStatus.ACTIVE) throw SyncDeviceInactive()
        }
    }
    /** Caller must supply the actual freshly verified CURRENT enrollment. */
    suspend fun acknowledge(binding: SyncEnrollmentRow, scratch: File) {
        if (disconnectionPending(binding)) throw SyncDeviceInactive()
        val (inventory, registration) = own(binding)
        if (registration.status != SyncDeviceStatus.ACTIVE) throw SyncDeviceInactive()
        val ack = registration.acknowledgement
        if (ack == null || !ack.event.matches(binding) || inventory.observedAt - ack.createdAt >= RENEW_MS) {
            val latest = append(binding, SyncDeviceEventKind.ACKNOWLEDGED, scratch)
            if (latest.status != SyncDeviceStatus.ACTIVE) throw SyncDeviceInactive()
            if (latest.acknowledgement?.event?.matches(binding) != true) throw SyncDeviceRegistryBlocked()
        }
    }
    /** Terminal receipt. Retry after a lost response does not revive or
     * silently change the state recorded by the first disconnection. */
    suspend fun disconnect(binding: SyncEnrollmentRow, scratch: File): SyncDeviceEvent {
        val registration = own(binding).second
        // Independent of the connection file. Even a failed/lost terminal
        // response must not reauthorize writes after restart or reauthorization.
        memory.beginDisconnection(binding.replicaId)
        val final = if (registration.status == SyncDeviceStatus.DISCONNECTED) registration
            else append(binding, SyncDeviceEventKind.DISCONNECTED, scratch)
        val terminal = final.disconnection?.event ?: throw SyncDeviceRegistryBlocked()
        if (final.status != SyncDeviceStatus.DISCONNECTED || !terminal.belongsTo(binding)) throw SyncDeviceRegistryBlocked()
        // The terminal revokes the replica, never the materialized content.
        // Local journal checks decide whether its content can safely become independent.
        return terminal
    }
}

/** Evaluate the same immutable receipts at an exact server-time observation. */
internal fun syncRegistryInventory(profileId: String, now: Long, records: List<SyncDeviceReceipt>): SyncDeviceInventory {
    require(now > 0 && records.all { it.createdAt > 0 && it.createdAt - now <= 5_000 && it.event.profileId == profileId })
        val devices = records.groupBy { it.event.replicaId }.mapValues { (id, entries) ->
            if (entries.map { it.event.installationId }.distinct().size != 1) throw SyncDeviceRegistryBlocked()
            val terminals = entries.filter { it.event.kind == SyncDeviceEventKind.DISCONNECTED }
            // The one logical terminal record can have multiple physical
            // copies after an unknown response; no timestamp selects a winner.
            if (terminals.map { it.event.id }.distinct().size > 1) throw SyncDeviceRegistryBlocked()
            val order = compareBy<SyncDeviceReceipt>({ it.createdAt }, { it.event.revision }, { it.event.id })
            val terminal = terminals.maxWithOrNull(order)
            val contact = entries.filter { it.event.kind != SyncDeviceEventKind.DISCONNECTED }.maxWithOrNull(order)
            val ack = entries.filter { it.event.kind == SyncDeviceEventKind.ACKNOWLEDGED }
                .maxWithOrNull(compareBy({ it.event.revision }, { it.createdAt }, { it.event.id }))
            val status = when {
                terminal != null -> SyncDeviceStatus.DISCONNECTED
                contact == null -> throw SyncDeviceRegistryBlocked()
                now - contact.createdAt >= SyncDeviceRegistry.EXPIRY_MS -> SyncDeviceStatus.EXPIRED
                else -> SyncDeviceStatus.ACTIVE
            }
            SyncDeviceRegistration(id, status, contact, ack, terminal)
        }
    return SyncDeviceInventory(now, devices)
}
