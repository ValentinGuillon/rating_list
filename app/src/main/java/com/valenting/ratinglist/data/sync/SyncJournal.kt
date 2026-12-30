package com.valenting.ratinglist.data.sync

import androidx.room.withTransaction
import com.valenting.ratinglist.data.backup.ProfileHead
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.data.local.RatingListDatabase
import com.valenting.ratinglist.data.local.head
import com.valenting.ratinglist.data.local.changed
import com.valenting.ratinglist.data.local.asState
import java.util.UUID

internal class SyncJournalBlocked(val reason: SyncBlock) : IllegalStateException("Sync history blocked: $reason")
internal class SyncJournalStale : IllegalStateException("Synchronization enrollment or local state changed")
internal class SyncJournalConflict : IllegalStateException("Synchronization has unresolved alternatives")
internal class SyncJournalLimit : IllegalStateException("Synchronization journal prototype limit exceeded")
internal class SyncJournalDeferred : IllegalStateException("Local changes are waiting for synchronization history recovery")
internal class SyncDetachBlocked : IllegalStateException("Synchronize and resolve outstanding changes before detaching")
internal class SyncJournalReplacementBlocked : IllegalStateException("Detach or explicitly resolve the shared profile before restoring a backup")

internal data class SyncDeferredLocal(val marker: SyncDeferredLocalRow, val content: SyncContent)

/** Physical payload accounting, not an estimate of SQLite file length or
 * permission to retire logical history. */
internal data class SyncStorageCompaction(val beforeBytes: Long, val afterBytes: Long, val rewrittenContents: Int)

internal data class SyncJournalSnapshot(val enrollment: SyncEnrollmentRow, val commits: List<SyncCommit>,
    val pendingIds: Set<String>, val plan: SyncPlan, val deferredLocal: SyncDeferredLocal? = null,
    val epochReceipt: SyncEpochReceipt? = null, val recoveryReceipt: SyncLocalRecovery? = null,
    val handoffObservation: SyncHandoffObservationRow? = null, val localChain: SyncLocalChain? = null,
    val chainReadFence: SyncChainReadFence? = null) {
    // The last materialized commit, NOT the current live content when deferredLocal is present.
    val applied: SyncCommit get() = commits.single { it.id == enrollment.appliedCommitId }
}

/** Durable synchronization journal. The debug manual session explicitly enrolls
 * and uses tracked observations. Local history and outbox share the repository transaction;
 * receipts never touch portable backup coverage. Never hold a transaction over
 * network access. No history or image pruning is permitted here. */
internal class SyncJournal(private val db: RatingListDatabase,
    private val localCommitLimit: Int = SyncGraph.MAX_COMMITS - 64) {
    // Reserve room for a coalesced unpublished tail and reconciliation.
    // Hard graph/byte limits still apply to every materialized commit.
    init { require(localCommitLimit in 1..SyncGraph.MAX_COMMITS) }
    private val dao = db.syncJournalDao()
    private val collections = db.collectionDao()

    companion object {
        const val CHUNK_BYTES = 128 * 1024
        const val MAX_HISTORY_BYTES = 64L * 1024 * 1024
        // Separate guards: small deltas must not bypass bounded reconstruction.
        const val MAX_DELTA_DEPTH = 16
        // The encoded and fully reconstructed bounds are independent. In
        // particular a compressed delta cannot expand without a budget.
        const val MAX_DECODED_PAYLOAD_BYTES = 128L * 1024 * 1024
        const val MAX_RECONSTRUCTED_BYTES = 128L * 1024 * 1024
        const val MAX_RECONSTRUCTED_ROWS = 1_000_000L
    }

    private data class Stored(val content: SyncContent, val depth: Int, val fullBytes: Int, val rawBytes: Int) {
        val rows: Long = content.collections.sumOf {
            1L + it.fields.size + it.cards.size + it.choiceOptions.size + it.values.size
        }
    }
    private data class Loaded(val snapshot: SyncJournalSnapshot, val contents: Map<String, Stored>, val bytes: Long)
    private class ReconstructionBudget {
        private var bytes = 0L
        private var rows = 0L
        fun add(stored: Stored) {
            if (stored.fullBytes > MAX_RECONSTRUCTED_BYTES - bytes || stored.rows > MAX_RECONSTRUCTED_ROWS - rows)
                throw SyncJournalLimit()
            bytes += stored.fullBytes
            rows += stored.rows
        }
    }
    private val SyncEnrollmentRow.scope: SyncScope get() = SyncScope(profileId, epochId)

    private suspend fun liveContent(): SyncContent = SyncContent.capture(collections.allCollections().map { c ->
        CollectionSnapshot(c, collections.fields(c.id), collections.cards(c.id), collections.values(c.id), collections.options(c.id))
    })

    /** Local-root enrollment ONLY for an explicitly authorized new epoch in a
     * future join protocol. This function does not establish remote emptiness,
     * authorize an account, or copy any remote history. Currently test-only. */
    suspend fun enrollLocal(accountId: String, namespace: String, expectedHead: ProfileHead): SyncJournalSnapshot =
        enrollAtOrigin(accountId, namespace, expectedHead, SyncScope(expectedHead.profileId, UUID.randomUUID().toString()))

    /** Explicit first-device enrollment. A stable origin is used by the manual
     * session so competing starts cannot silently create separate histories. */
    suspend fun enrollAtOrigin(accountId: String, namespace: String, expectedHead: ProfileHead,
        scope: SyncScope): SyncJournalSnapshot = db.withTransaction {
        require(accountId.isNotBlank() && accountId.length <= 1024)
        require(namespace == "debug" || namespace == "release")
        val state = collections.profileState() ?: throw SyncJournalStale()
        if (state.head != expectedHead || dao.enrollmentCount() != 0) throw SyncJournalStale()
        check(dao.commits(1).isEmpty() && dao.contents(1).isEmpty() && dao.chunkCount() == 0L && dao.pinCount() == 0L && dao.deferredCount() == 0 && dao.epochReceiptCount() == 0 && dao.recoveryReceiptCount() == 0 && dao.handoffObservationCount() == 0 && dao.chainEvidence().isEmpty()) { "Orphan sync history" }
        require(scope.profileId == state.profileId)
        val root = SyncCommit.create(scope, emptyList(), liveContent())
        val enrollment = SyncEnrollmentRow(accountId = accountId, namespace = namespace, profileId = scope.profileId,
            epochId = scope.epochId, replicaId = UUID.randomUUID().toString(), appliedCommitId = root.id,
            appliedStateId = state.stateId, journalRevision = 0, protocolVersion = SyncCommit.VERSION)
        storeNew(listOf(root), emptyMap(), 0, emptySet())
        dao.insertEnrollment(enrollment)
        load(enrollment).snapshot
    }

    /** Explicitly join a verified Drive profile. A nonempty local profile
     * must match exactly, including its identity, unless the user confirmed
     * replacement of that exact local head with that exact remote commit.
     * An empty device can adopt directly. Domain rows, local identity and
     * enrollment commit together; never fabricate a portable backup receipt. */
    suspend fun enrollFromDrive(expectedHead: ProfileHead, observation: SyncChainObservation,
        replacement: SyncJoinOffer? = null, writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot = db.withTransaction {
        if (read() != null) throw SyncJournalStale()
        val state = collections.profileState() ?: throw SyncJournalStale()
        val chain = observation.chain
        val target = observation.target
        require(observation.readId == null && target.scope == chain.origin)
        if (state.head != expectedHead) throw SyncJournalStale()
        if (chain.ledgers.any { it.uncoveredOldIds.isNotEmpty() }) throw SyncEpochRecoveryRequired()
        val head = chain.readyHead() ?: throw SyncJournalConflict()
        val offer = SyncJoinOffer(state.head, target, head.id)
        if (replacement != null && replacement != offer) throw SyncJournalStale()
        val live = liveContent()
        val adopted = if (state.profileId == chain.origin.profileId && live == head.content) state
        else {
            if (live.collections.isNotEmpty() && replacement == null) throw SyncJoinMismatch(offer)
            // The profile identity is shared; the portable local revision
            // and backup coverage are NOT copied from another device.
            val fresh = ProfileHead.fresh().copy(profileId = chain.origin.profileId)
            val replacement = (if (head.content.collections.isEmpty()) fresh else fresh.next()).asState()
            writeContent(head.content)
            collections.upsertProfileState(replacement)
            replacement
        }
        val row = SyncEnrollmentRow(accountId = target.accountId, namespace = target.namespace,
            profileId = adopted.profileId, epochId = head.scope.epochId, replicaId = UUID.randomUUID().toString(),
            appliedCommitId = head.id, appliedStateId = adopted.stateId, journalRevision = 0, protocolVersion = SyncCommit.VERSION)
        val retained = chain.retainedHistories.flatten()
        storeNew(retained, emptyMap(), 0, retained.map { it.id }.toSet())
        dao.insertEnrollment(row)
        val evidence = SyncChainEvidenceRow(slot = "observed", accountId = row.accountId, namespace = row.namespace,
            replicaId = row.replicaId, evidence = SyncChainManifest.from(chain).encode())
        dao.upsertChainEvidence(evidence)
        dao.upsertChainEvidence(evidence.copy(slot = "applied"))
        val fence = SyncChainReadFence.begin(chain.origin, UUID.randomUUID().toString())
        // Every verified logical record is already in the manifest. The next
        // tracked read must extend it before any remote content is applied.
        dao.upsertChainEvidence(fenceRow(row, fence))
        checkedLive(row).snapshot
    }

    /** The durable binding, independent of the Drive link file. A missing
     * enrollment is not permission to upload legacy backups if history remains. */
    suspend fun binding(): SyncEnrollmentRow? = db.withTransaction {
        val row = dao.enrollment()
        check(dao.enrollmentCount() == if (row == null) 0 else 1)
        if (row == null) check(dao.commits(1).isEmpty() && dao.contents(1).isEmpty() &&
            dao.chunkCount() == 0L && dao.pinCount() == 0L && dao.deferredCount() == 0 &&
            dao.epochReceiptCount() == 0 && dao.recoveryReceiptCount() == 0 &&
            dao.handoffObservationCount() == 0 && dao.chainEvidence().isEmpty()) { "Orphan sync history" }
        row
    }

    /** Local detach may discard only an entirely acknowledged, materialized
     * chain. Observed-but-unapplied evidence and pending/conflicting changes
     * are never discarded. This proves local coverage, not global quiescence. */
    suspend fun detachableEnrollment(): SyncEnrollmentRow = db.withTransaction {
        requireAcknowledgedEnrollment()
    }

    private suspend fun requireAcknowledgedEnrollment(): SyncEnrollmentRow {
        val local = read() ?: throw SyncDetachBlocked()
        val chain = local.localChain ?: throw SyncDetachBlocked()
        val fence = local.chainReadFence ?: throw SyncDetachBlocked()
        if (local.deferredLocal != null || local.pendingIds.isNotEmpty() ||
            local.plan !is SyncPlan.Ready || local.plan.commit != local.applied ||
            chain.applied != chain.observed.copy(slot = "applied") || fence.overflow)
            throw SyncDetachBlocked()
        val replay = chain.verifyActive(local.commits) ?: throw SyncDetachBlocked()
        val target = SyncRemoteTarget(local.enrollment.accountId, local.enrollment.namespace, replay.origin)
        if (replay.readyHead() != local.applied || fence.required != SyncChainReadFence.recordKeys(target, replay))
            throw SyncDetachBlocked()
        return local.enrollment
    }

    /** An expired or already terminal replica is no longer a shared writer.
     * Its explicit online unlink may retain subsequent LOCAL edits as independent
     * content. Never discard an unresolved alternative or a deferred live tail.
     * The old verified head and every pending descendant remain checked until
     * the final transaction, and no pending commit becomes an acknowledgement. */
    suspend fun detachableInactiveEnrollment(): SyncEnrollmentRow = db.withTransaction {
        val local = read() ?: throw SyncDetachBlocked()
        val chain = local.localChain ?: throw SyncDetachBlocked()
        val fence = local.chainReadFence ?: throw SyncDetachBlocked()
        if (local.deferredLocal != null || local.epochReceipt != null || local.recoveryReceipt != null || local.handoffObservation != null ||
            local.plan !is SyncPlan.Ready || local.plan.newCommit || local.plan.commit != local.applied ||
            chain.applied != chain.observed.copy(slot = "applied") || fence.overflow) throw SyncDetachBlocked()
        val verified = local.commits.filterNot { it.id in local.pendingIds }
        val replay = chain.verifyActive(verified) ?: throw SyncDetachBlocked()
        val base = replay.readyHead() ?: throw SyncDetachBlocked()
        val target = SyncRemoteTarget(local.enrollment.accountId, local.enrollment.namespace, replay.origin)
        if (fence.required != SyncChainReadFence.recordKeys(target, replay)) throw SyncDetachBlocked()
        val graph = SyncGraph.build(local.commits.associateBy { it.id }) ?: throw SyncDetachBlocked()
        if (!graph.isAncestor(base.id, local.applied.id) || local.pendingIds.any { !graph.isAncestor(base.id, it) })
            throw SyncDetachBlocked()
        local.enrollment
    }

    /** A successful exchange, not merely a local clean-looking journal, is
     * required before presenting a shared import confirmation. */
    suspend fun reviewImport(source: ProfileBackup, verifiedStateId: String): SyncImportOffer = db.withTransaction {
        val binding = try { requireAcknowledgedEnrollment() } catch (_: SyncDetachBlocked) { throw SyncImportNotCurrent() }
        if (binding.appliedStateId != verifiedStateId) throw SyncJournalStale()
        SyncImportOffer.of(binding, source)
    }

    /** Whole-profile replacement is a normal descendant of the verified head.
     * The old history is not removed and neither the imported profile identity
     * nor its backup receipt becomes the local shared state. Capacity failure
     * rolls back rather than silently accepting an unpublishable import. */
    suspend fun applyReviewedImport(offer: SyncImportOffer, source: ProfileBackup,
        writeContent: suspend (ProfileBackup) -> Unit): SyncJournalSnapshot = db.withTransaction {
        val binding = try { requireAcknowledgedEnrollment() } catch (_: SyncDetachBlocked) { throw SyncImportNotCurrent() }
        if (SyncImportOffer.of(binding, source) != offer) throw SyncJournalStale()
        val loaded = checkedLive(binding)
        val local = loaded.snapshot
        val previous = collections.profileState() ?: throw SyncJournalStale()
        val imported = remapSharedImport(source, local.applied.content, binding.profileId,
            local.localChain?.archived.orEmpty().flatten() + local.commits)
        val content = SyncContent.capture(imported.collections)
        val commit = if (content == local.applied.content) local.applied
            else SyncCommit.create(binding.scope, listOf(local.applied.id), content)
        materializeLocal(loaded, commit, localCommitLimit)
        writeContent(imported)
        check(collections.profileState() == previous && liveContent() == content) { "Incomplete shared import" }
        if (commit == local.applied) return@withTransaction checkedLive(binding).snapshot
        val next = previous.changed()
        collections.upsertProfileState(next)
        val updated = advance(binding, commit.id, next.stateId)
        checkedLive(updated).snapshot.also { check(it.applied == commit && commit.id in it.pendingIds) }
    }

    /** Keep domain rows, current portable head, settings and live image refs.
     * Remove only this device's acknowledged journal; no remote deletion. */
    suspend fun detach(expected: SyncEnrollmentRow) = db.withTransaction {
        if (detachableEnrollment() != expected) throw SyncJournalStale()
        clearDetachedJournal()
    }

    /** Verified terminal record from the registry; exact live enrollment and
     * causal coverage are checked again inside the clearing transaction. */
    suspend fun detachInactive(expected: SyncEnrollmentRow, terminal: SyncDeviceEvent) = db.withTransaction {
        if (detachableInactiveEnrollment() != expected) throw SyncJournalStale()
        if (terminal.kind != SyncDeviceEventKind.DISCONNECTED || !terminal.belongsTo(expected)) throw SyncJournalStale()
        clearDetachedJournal()
    }

    private suspend fun clearDetachedJournal() {
        dao.deleteChainEvidence()
        dao.deleteCommits()
        // Contents own chunks and pins via cascading foreign keys.
        dao.deleteContents()
        check(dao.deleteEnrollment() == 1)
        check(binding() == null)
    }

    /** Recovery verifies persisted graph, content, pins and the exact applied
     * local state. A mismatch never authorizes replacement or re-enrollment. */
    suspend fun read(): SyncJournalSnapshot? = db.withTransaction {
        val enrollment = binding() ?: return@withTransaction null
        val deferred = deferredMarker(enrollment)
        if (deferred == null) checkedLive(enrollment).snapshot else {
            val local = checkedDeferred(enrollment, deferred)
            load(enrollment).snapshot.copy(plan = SyncPlan.Blocked(SyncBlock.DEFERRED_LOCAL), deferredLocal = local)
        }
    }

    /** Adopt the exact successor of a fully acknowledged source. A device may
     * have made unpublished local edits AFTER that acknowledgement. Preserve
     * its materialized content and re-express those edits as one pending child
     * of the new root; never infer ancestry from a matching display name or
     * an expired replica's data. Rebuild pins/evidence in the same transaction. */
    suspend fun adoptCompactGeneration(expected: SyncEnrollmentRow, accepted: SyncAcceptedRetirement): SyncJournalSnapshot = db.withTransaction {
        val row = dao.enrollment() ?: throw SyncJournalStale()
        if (row != expected) throw SyncJournalStale()
        val local = checkedLive(row).snapshot
        val proof = accepted.proof
        if (proof.target != SyncRemoteTarget(row.accountId, row.namespace, row.scope) ||
            row.replicaId !in accepted.acknowledgedReplicas || local.epochReceipt != null || local.recoveryReceipt != null ||
            local.handoffObservation != null || local.localChain?.archived?.isNotEmpty() == true ||
            local.plan !is SyncPlan.Ready || local.plan.newCommit || local.plan.commit != local.applied)
            throw SyncEpochRecoveryRequired()
        val evidence = local.localChain ?: throw SyncEpochRecoveryRequired()
        val fence = local.chainReadFence ?: throw SyncEpochRecoveryRequired()
        if (evidence.applied != evidence.observed.copy(slot = "applied")) throw SyncEpochRecoveryRequired()
        val verified = local.commits.filterNot { it.id in local.pendingIds }
        val source = evidence.verifyActive(verified) ?: throw SyncEpochRecoveryRequired()
        val predecessor = source.readyHead() ?: throw SyncEpochRecoveryRequired()
        if (syncManifestHash(source) != proof.sourceManifestHash || SyncEpochLink.from(predecessor) != proof.link ||
            fence.required != SyncChainReadFence.recordKeys(proof.target, source) || fence.overflow)
            throw SyncEpochRecoveryRequired()
        val graph = SyncGraph.build(local.commits.associateBy { it.id }) ?: throw SyncEpochRecoveryRequired()
        if (!graph.isAncestor(predecessor.id, local.applied.id) || local.pendingIds.any { !graph.isAncestor(predecessor.id, it) })
            throw SyncEpochRecoveryRequired()
        val root = SyncCommit.create(proof.link.successor, emptyList(), predecessor.content)
        val wire = SyncWireCommit.encode(root, emptyMap())
        require(root.id == proof.link.successorRootId && proof.rootRef.physical.size == wire.size.toLong() &&
            proof.rootRef.physical.properties["hash"] == syncBytesHash(wire))
        val rebased = if (local.applied.content == root.content) root else SyncCommit.create(root.scope, listOf(root.id), local.applied.content)
        val commits = listOf(root, rebased).distinctBy { it.id }
        // Metadata-only adoption: no domain write, no backup receipt, no
        // profile state identity change, no transfer inside the transaction.
        dao.deleteChainEvidence(); dao.deleteCommits(); dao.deleteContents()
        storeNew(commits, emptyMap(), 0, setOf(root.id))
        val next = row.copy(epochId = root.scope.epochId, appliedCommitId = rebased.id,
            journalRevision = Math.addExact(row.journalRevision, 1))
        check(dao.updateEnrollment(next) == 1)
        val manifest = SyncChainManifest.plain(root.scope, setOf(root.id))
        val observed = SyncChainEvidenceRow(slot = "observed", accountId = row.accountId, namespace = row.namespace,
            replicaId = row.replicaId, evidence = manifest.encode())
        dao.upsertChainEvidence(observed); dao.upsertChainEvidence(observed.copy(slot = "applied"))
        val target = proof.target.copy(scope = root.scope)
        val nextFence = SyncChainReadFence.begin(root.scope, UUID.randomUUID().toString()).remember(target, listOf(target.commitName(root.id)))
        dao.upsertChainEvidence(fenceRow(next, nextFence))
        checkedLive(next).snapshot.also { check(it.applied == rebased && it.applied.content == local.applied.content) }
    }

    /** Lossless local payload compaction. Validate the complete current
     * journal before touching it (even a deferred tail or a conflict), then
     * revalidate it before commit. No enrollment revision, receipt, commit,
     * pin, domain row, or remote file is removed or changed. This operation
     * releases payload capacity, not necessarily SQLite file size. */
    suspend fun compactRetainedStorage(expected: SyncEnrollmentRow): SyncStorageCompaction = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        suspend fun checked(): Pair<Loaded, SyncDeferredLocal?> {
            val deferred = deferredMarker(enrollment)
            return if (deferred == null) checkedLive(enrollment) to null
            else load(enrollment) to checkedDeferred(enrollment, deferred)
        }
        val (before, tail) = checked()
        val head = collections.profileState()
        val rows = dao.contents(before.contents.size + 1)
        check(rows.map { it.contentHash }.toSet() == before.contents.keys && rows.size == before.contents.size)
        var total = before.bytes
        var rewritten = 0
        for (row in rows) {
            val old = readPayload(row)
            val rawSize = before.contents.getValue(row.contentHash).rawBytes
            val packed = SyncJournalPayload.compact(old, rawSize.toLong())
            if (packed === old) continue
            check(packed.size < old.size && SyncJournalPayload.unpack(packed, rawSize.toLong()).contentEquals(old))
            check(dao.deleteChunks(row.contentHash) == (row.byteCount + CHUNK_BYTES - 1) / CHUNK_BYTES)
            check(dao.replaceContentEncoding(row.contentHash, row.byteCount, row.payloadHash, packed.size, syncBytesHash(packed)) == 1)
            insertPayloadChunks(row.contentHash, packed)
            total -= old.size - packed.size
            rewritten++
        }
        if (rewritten > 0) {
            check(dao.enrollment() == enrollment && collections.profileState() == head)
            val (after, remainingTail) = checked()
            check(after.bytes == total && after.contents == before.contents && after.snapshot == before.snapshot && remainingTail == tail) {
                "Lossless sync storage verification failed"
            }
        }
        SyncStorageCompaction(before.bytes, total, rewritten)
    }

    /** Local originals only. Call within the image mutation lock and the
     * same Room read transaction as the live image-reference query. Validate
     * every retained snapshot and pin before treating absence as evidence.
     * An incomplete observation may refer to images not yet stored in Room;
     * retain everything in that case, as well as in the older legacy mode.
     * This is never permission to delete a remote original or history row. */
    suspend fun retainedImagesForCollection(): Set<String>? = db.withTransaction {
        val local = read() ?: return@withTransaction emptySet()
        if (local.deferredLocal != null || local.epochReceipt != null || local.recoveryReceipt != null ||
            local.handoffObservation != null) return@withTransaction null
        val chain = local.localChain
        if (chain != null && chain.observed.evidence != chain.applied?.evidence) return@withTransaction null
        val fence = local.chainReadFence
        if (fence != null) {
            // Names alone are not coverage. Reconstruct the verified applied
            // graph (exclude unpublished local edits) and ensure no listed
            // record remains unaccounted for. Keep everything on any failure.
            val verified = chain?.verifyActive(local.commits.filterNot { it.id in local.pendingIds })
                ?: return@withTransaction null
            val target = SyncRemoteTarget(local.enrollment.accountId, local.enrollment.namespace, verified.origin)
            if (fence.overflow || !SyncChainReadFence.recordKeys(target, verified).containsAll(fence.required))
                return@withTransaction null
            fence.requireCovered(target, verified, fence.readId)
        }
        // read() has checked all pin rows against actual reconstructed content,
        // including archived epochs, supplemental recovery, and pending edits.
        dao.allPinnedImages().toSet()
    }

    /** Recovery-only view of the exact unpublished live content. This does
     * not depend on rebuilding the entire history and does not authorize an
     * upload, replacement, detach, or pruning operation. */
    suspend fun readDeferredLocal(): SyncDeferredLocal? = db.withTransaction {
        val enrollment = dao.enrollment()
        if (enrollment == null) {
            check(dao.deferredCount() == 0) { "Orphan deferred local state" }
            return@withTransaction null
        }
        deferredMarker(enrollment)?.let { checkedDeferred(enrollment, it) }
    }

    private suspend fun deferredMarker(enrollment: SyncEnrollmentRow): SyncDeferredLocalRow? {
        val row = dao.deferredLocal()
        check(dao.deferredCount() == if (row == null) 0 else 1) { "Invalid deferred local rows" }
        if (row != null) check(row.epochId == enrollment.epochId && row.baseCommitId == enrollment.appliedCommitId &&
            row.baseStateId == enrollment.appliedStateId && row.liveStateId != row.baseStateId &&
            UUID.fromString(row.liveStateId).toString() == row.liveStateId && row.liveContentHash.matches(Regex("[0-9a-f]{64}"))) {
            "Invalid deferred local anchor"
        }
        return row
    }

    private suspend fun checkedDeferred(enrollment: SyncEnrollmentRow, row: SyncDeferredLocalRow): SyncDeferredLocal {
        val current = collections.profileState() ?: throw SyncJournalStale()
        if (current.profileId != enrollment.profileId || current.stateId != row.liveStateId) throw SyncJournalStale()
        val live = liveContent()
        check(live.fingerprint == row.liveContentHash) { "Damaged deferred local content" }
        return SyncDeferredLocal(row, live)
    }

    /** Call before any shared domain mutation, while the old live rows still
     * exist. Do not silently bless a damaged tail with a new fingerprint. */
    suspend fun verifyDeferredBeforeEdit() {
        val enrollment = dao.enrollment() ?: return
        deferredMarker(enrollment)?.let { checkedDeferred(enrollment, it) }
    }

    private suspend fun defer(enrollment: SyncEnrollmentRow, next: ProfileStateEntity, content: SyncContent) {
        dao.upsertDeferredLocal(SyncDeferredLocalRow(epochId = enrollment.epochId,
            baseCommitId = enrollment.appliedCommitId, baseStateId = enrollment.appliedStateId,
            liveStateId = next.stateId, liveContentHash = content.fingerprint))
        advance(enrollment, enrollment.appliedCommitId, enrollment.appliedStateId)
    }

    /** Must be called inside the existing semantic mutation transaction, after
     * writing all domain rows and before advancing profile_state. Any exception
     * rolls back both the local edit and the journal. Ordinary offline-only
     * profiles take the cheap no-enrollment path. */
    suspend fun captureLocalChange(previous: ProfileStateEntity, next: ProfileStateEntity) {
        val enrollment = dao.enrollment() ?: return
        check(collections.profileState() == previous)
        check(next.head.parentStateId == previous.stateId && next.profileId == previous.profileId &&
            next.revision == previous.revision + 1)
        val deferred = deferredMarker(enrollment)
        if (deferred != null) {
            // Domain rows have already been changed inside the surrounding
            // transaction. The old head, anchor and marker prove continuity;
            // do not try to read the old content from the new domain rows.
            if (previous.profileId != enrollment.profileId || previous.stateId != deferred.liveStateId) throw SyncJournalStale()
            defer(enrollment, next, liveContent())
            return
        }
        checkHead(enrollment, previous)
        // Never reinterpret a pre-existing damaged/invalid history as merely
        // full. The capacity fallback is only for adding ONE local candidate
        // to an already verified history. storeNew's limit checks for that
        // candidate occur before its first SQL write.
        val loaded = load(enrollment)
        val applied = loaded.snapshot.applied
        val content = liveContent()
        val commit = if (content == applied.content) applied else SyncCommit.create(enrollment.scope, listOf(applied.id), content)
        try {
            materializeLocal(loaded, commit, localCommitLimit)
        } catch (_: SyncJournalLimit) {
            defer(enrollment, next, content)
            return
        }
        advance(enrollment, commit.id, next.stateId)
    }

    private suspend fun materializeLocal(loaded: Loaded, commit: SyncCommit, limit: Int) {
        if (loaded.snapshot.commits.any { it.id == commit.id }) return
        if (loaded.snapshot.commits.size >= limit) throw SyncJournalLimit()
        val combined = loaded.snapshot.commits + commit
        val plan = SyncHistory.plan(commit.scope, combined, setOf(loaded.snapshot.applied.id, commit.id))
        if (plan is SyncPlan.Blocked) {
            if (plan.reason == SyncBlock.LIMIT_EXCEEDED) throw SyncJournalLimit()
            throw SyncJournalBlocked(plan.reason)
        }
        loaded.snapshot.epochReceipt?.requireNoRetiredIds(listOf(commit))
        loaded.snapshot.recoveryReceipt?.requireValidActive(checkNotNull(loaded.snapshot.epochReceipt).link, combined)
        loaded.snapshot.localChain?.let { local ->
            // Treat capacity separately from invalid provenance; ordinary
            // local saves can defer at a genuine capacity boundary.
            if (!SyncEpochTransition.withinBudget(local.archived.flatten() + combined) ||
                local.archived.sumOf { it.size } + combined.size > SyncEpochChain.MAX_CHAIN_COMMITS) throw SyncJournalLimit()
            local.verifyActive(combined)
        }
        storeNew(listOf(commit), loaded.contents, loaded.bytes, emptySet(), loaded.snapshot.commits)
    }

    /** Explicit retry after reviewing the exact local tail. The soft local
     * commit reserve may be used, but the original hard guards still apply.
     * Never delete history to make room. A failed retry leaves the durable
     * tail unchanged. A net reversion requires no new commit. */
    suspend fun retryDeferredLocal(expected: SyncEnrollmentRow, expectedLiveStateId: String): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val marker = deferredMarker(enrollment) ?: throw SyncJournalStale()
        if (marker.liveStateId != expectedLiveStateId) throw SyncJournalStale()
        val local = checkedDeferred(enrollment, marker)
        val loaded = load(enrollment)
        val base = loaded.snapshot.applied
        val commit = if (base.content == local.content) base else SyncCommit.create(enrollment.scope, listOf(base.id), local.content)
        materializeLocal(loaded, commit, SyncGraph.MAX_COMMITS)
        check(dao.clearDeferredLocal() == 1)
        val updated = advance(enrollment, commit.id, marker.liveStateId)
        checkedLive(updated).snapshot
    }

    /** Future transport boundary: the caller must first verify remote bytes,
     * identity and actual account/namespace. This is not a network receipt
     * validator. Recheck the exact enrollment/version/live head, validate all
     * observed commits together, then persist observations and receipts in one
     * transaction. Remote content is NOT applied by this method. */
    suspend fun observeVerified(expected: SyncEnrollmentRow, observations: Collection<SyncCommit>,
        epochObservation: SyncEpochObservation? = null): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (expected != enrollment) throw SyncJournalStale()
        val loaded = checkedLive(enrollment)
        if (observations.size > SyncGraph.MAX_OBSERVATIONS) throw SyncJournalLimit()
        loaded.snapshot.requireCoveredObservation(epochObservation, observations)
        val combined = loaded.snapshot.commits + observations
        requireValid(enrollment.scope, combined, setOf(enrollment.appliedCommitId))
        loaded.snapshot.epochReceipt?.requireNoRetiredIds(observations)
        val known = loaded.snapshot.commits.associateBy { it.id }
        val incoming = observations.distinctBy { it.id }
        val additions = incoming.filter { it.id !in known }
        val acknowledged = incoming.map { it.id }.filter { it in loaded.snapshot.pendingIds }
        if (additions.isEmpty() && acknowledged.isEmpty()) return@withTransaction loaded.snapshot
        storeNew(additions, loaded.contents, loaded.bytes, additions.map { it.id }.toSet(), loaded.snapshot.commits)
        for (id in acknowledged) check(dao.markVerified(id) == 1)
        val updated = advance(enrollment, enrollment.appliedCommitId, enrollment.appliedStateId)
        load(updated).snapshot
    }

    /** Recheck a prepared application after file installation. The chosen
     * content is derived only from the verified journal, not caller data. The
     * callback writes domain rows inside this transaction, never the head or
     * journal. Local content changes do not become independent EDIT commits. */
    suspend fun applyReady(expected: SyncEnrollmentRow, expectedCommitId: String,
        epochObservation: SyncEpochObservation? = null, writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val loaded = checkedLive(enrollment)
        loaded.snapshot.requireCoveredObservation(epochObservation)
        val plan = loaded.snapshot.requireReady(expectedCommitId)
        val commit = plan.commit
        if (commit.id == enrollment.appliedCommitId) return@withTransaction loaded.snapshot
        val previous = collections.profileState() ?: throw SyncJournalStale()
        if (plan.newCommit) {
            val combined = loaded.snapshot.commits + commit
            val checked = requireValid(enrollment.scope, combined, setOf(enrollment.appliedCommitId, commit.id))
            check(checked is SyncPlan.Ready && checked.commit == commit && !checked.newCommit)
            loaded.snapshot.epochReceipt?.requireNoRetiredIds(listOf(commit))
            storeNew(listOf(commit), loaded.contents, loaded.bytes, emptySet(), loaded.snapshot.commits)
        }
        val next = if (commit.content == loaded.snapshot.applied.content) previous else {
            writeContent(commit.content)
            check(collections.profileState() == previous && liveContent() == commit.content) { "Incomplete sync application" }
            previous.changed().also { collections.upsertProfileState(it) }
        }
        val updated = advance(enrollment, commit.id, next.stateId)
        checkedLive(updated).snapshot
    }

    /** Persist the reviewed causal resolution and materialize its complete
     * validated merge together. The caller has already checked images under
     * the image lock; no network or user interaction occurs in this transaction.
     * Even a choice matching the current device needs a new causal commit. */
    suspend fun applyReviewedResolution(expected: SyncEnrollmentRow, request: SyncResolutionRequest,
        writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val loaded = checkedLive(enrollment)
        val commit = loaded.snapshot.resolutionCommit(request)
        val previous = collections.profileState() ?: throw SyncJournalStale()
        materializeLocal(loaded, commit, SyncGraph.MAX_COMMITS)
        val next = if (commit.content == loaded.snapshot.applied.content) previous else {
            writeContent(commit.content)
            check(collections.profileState() == previous && liveContent() == commit.content) { "Incomplete sync resolution" }
            previous.changed().also { collections.upsertProfileState(it) }
        }
        val updated = advance(enrollment, commit.id, next.stateId)
        checkedLive(updated).snapshot.also { check(it.applied == commit && commit.id in it.pendingIds) }
    }

    /** One-hop covered handoff only. The caller must obtain a verified
     * account-bound observation and install all required originals first.
     * Recompute from the exact enrollment inside SQL; retain the complete old
     * journal and receipt, switch the active graph, and apply domain rows in
     * one transaction. No uncovered old edits are acknowledged here. */
    suspend fun applyCoveredHandoff(expected: SyncEnrollmentRow, observation: SyncEpochObservation.Linked,
        writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val loaded = checkedLive(enrollment)
        val handoff = SyncCoveredHandoff.prepare(loaded.snapshot, observation)
        finishHandoff(loaded, handoff, handoff.oldHistory.map { it.id }.toSet(), null, writeContent)
    }

    /** The old replica may remember evidence even while it has a deferred
     * tail. This never changes the domain rows or acknowledges its edits. */
    suspend fun noteHandoffObservation(expected: SyncEnrollmentRow, link: SyncEpochLink,
        observation: SyncRemoteRecoveryObservation): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val local = read() ?: throw SyncJournalStale()
        val row = local.handoffObservationRow(link, observation)
        if (row == local.handoffObservation) return@withTransaction local
        dao.upsertHandoffObservation(row)
        advance(enrollment, enrollment.appliedCommitId, enrollment.appliedStateId)
        checkNotNull(read())
    }

    suspend fun applyRecoveredHandoff(expected: SyncEnrollmentRow, link: SyncEpochLink,
        observation: SyncRemoteRecoveryObservation, writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val loaded = checkedLive(enrollment)
        val prepared = SyncRecoveredHandoff.prepare(loaded.snapshot, link, observation)
        finishHandoff(loaded, prepared.handoff, prepared.checkpointIds, prepared.recoveryRow, writeContent)
    }

    /** Both handoff paths use the same transaction. The original checkpoint
     * subset and the additional recovered history have distinct receipts. */
    private suspend fun finishHandoff(loaded: Loaded, handoff: SyncCoveredHandoff, checkpointIds: Set<String>,
        recoveryRow: SyncRecoveryReceiptRow?, writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot {
        val enrollment = loaded.snapshot.enrollment
        val previous = collections.profileState() ?: throw SyncJournalStale()
        val known = loaded.snapshot.commits.map { it.id }.toSet()
        val additions = handoff.oldHistory.filter { it.id !in known }
        storeNew(additions, loaded.contents, loaded.bytes, additions.map { it.id }.toSet(), loaded.snapshot.commits)
        for (id in loaded.snapshot.pendingIds) check(dao.markVerified(id) == 1)
        // Reload the old graph after storing all covered observations. The
        // same aggregate physical/logical budget also bounds both epochs.
        val old = load(enrollment)
        check(old.snapshot.pendingIds.isEmpty())
        storeNew(handoff.successorHistory, old.contents, old.bytes, handoff.successorHistory.map { it.id }.toSet())
        val next = if (handoff.applied.content == loaded.snapshot.applied.content) previous else {
            writeContent(handoff.applied.content)
            check(collections.profileState() == previous && liveContent() == handoff.applied.content) { "Incomplete epoch handoff" }
            previous.changed().also { collections.upsertProfileState(it) }
        }
        val updated = enrollment.copy(epochId = handoff.link.successor.epochId, appliedCommitId = handoff.applied.id,
            appliedStateId = next.stateId, journalRevision = Math.addExact(enrollment.journalRevision, 1))
        dao.insertEpochReceipt(SyncEpochReceiptRow(accountId = enrollment.accountId, namespace = enrollment.namespace,
            replicaId = enrollment.replicaId, link = handoff.link.encode().toString(Charsets.US_ASCII),
            coveredIds = SyncLocalRecovery.encodeIds(checkpointIds), sourceAppliedId = enrollment.appliedCommitId,
            sourceStateId = previous.stateId, successorAppliedId = handoff.applied.id, successorStateId = next.stateId,
            handoffRevision = updated.journalRevision))
        if (recoveryRow != null) {
            dao.upsertRecoveryReceipt(recoveryRow)
            check(dao.clearHandoffObservation() == 1)
        }
        check(dao.updateEnrollment(updated) == 1)
        return checkedLive(updated).snapshot
    }

    /** Persist observed evidence BEFORE image preparation or attempted apply.
     * A pending/competing proof is only a barrier. Later failed preparation,
     * rollback, or restart cannot make a previously seen proof disappear. */
    suspend fun noteRecoveryObservation(expected: SyncEnrollmentRow,
        observation: SyncRemoteRecoveryObservation): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val local = read() ?: throw SyncJournalStale()
        val row = local.recoveryObservationRow(observation)
        if (row == local.recoveryReceipt?.row) return@withTransaction local
        dao.upsertRecoveryReceipt(row)
        advance(enrollment, enrollment.appliedCommitId, enrollment.appliedStateId)
        checkNotNull(read())
    }

    /** Verified, fully covered post-handoff recovery. All remote old commits,
     * proof bytes, successor commits, receipts, and any ready domain update
     * become durable together. A successor conflict retains both graphs but
     * leaves the live database unchanged. Deferred local tails are protected. */
    suspend fun applyRecovery(expected: SyncEnrollmentRow, observation: SyncRemoteRecoveryObservation,
        writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val loaded = checkedLive(enrollment)
        val prepared = loaded.snapshot.prepareRecovery(observation)
        val local = checkNotNull(loaded.snapshot.recoveryReceipt)
        val oldKnown = local.oldHistory.map { it.id }.toSet()
        val oldAdditions = prepared.oldHistory.filter { it.id !in oldKnown }
        val known = loaded.snapshot.commits.map { it.id }.toSet()
        val remote = prepared.remoteSuccessor.map { it.id }.toSet()
        val additions = prepared.remoteSuccessor.filter { it.id !in known }.toMutableList()
        val acknowledged = loaded.snapshot.pendingIds.intersect(remote)
        val ready = prepared.plan as? SyncPlan.Ready
        if (ready?.newCommit == true) additions += ready.commit
        if (additions.isEmpty() && oldAdditions.isEmpty() && acknowledged.isEmpty() &&
            prepared.row == local.row && (ready == null || ready.commit.id == enrollment.appliedCommitId)) return@withTransaction loaded.snapshot
        val fullActive = (loaded.snapshot.commits + additions).distinctBy { it.id }
        SyncLocalRecovery(prepared.row, prepared.oldHistory).requireValidActive(checkNotNull(loaded.snapshot.epochReceipt).link, fullActive)
        val oldStored = storeNew(oldAdditions, loaded.contents, loaded.bytes, oldAdditions.map { it.id }.toSet(), local.oldHistory)
        storeNew(additions, oldStored.first, oldStored.second, remote, loaded.snapshot.commits)
        for (id in acknowledged) check(dao.markVerified(id) == 1)
        dao.upsertRecoveryReceipt(prepared.row)
        val previous = collections.profileState() ?: throw SyncJournalStale()
        val applied = ready?.commit ?: loaded.snapshot.applied
        val next = if (applied.content == loaded.snapshot.applied.content) previous else {
            writeContent(applied.content)
            check(collections.profileState() == previous && liveContent() == applied.content) { "Incomplete recovery application" }
            previous.changed().also { collections.upsertProfileState(it) }
        }
        val updated = advance(enrollment, applied.id, next.stateId)
        checkedLive(updated).snapshot
    }

    /** Start a tracked network read before leaving Room. A failed or cancelled
     * read must not leave an earlier observation authorized for application.
     * Local edits remain allowed; this does not change content or backup state. */
    suspend fun beginChainRead(expected: SyncEnrollmentRow, target: SyncRemoteTarget): SyncChainReadTicket = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val local = read() ?: throw SyncJournalStale()
        if (local.epochReceipt != null || local.recoveryReceipt != null || local.handoffObservation != null)
            throw SyncEpochRecoveryRequired()
        val origin = local.chainReadFence?.origin ?: local.localChain?.let { SyncChainManifest.decode(it.observed.evidence).origin }
            ?: enrollment.scope
        if (target != SyncRemoteTarget(enrollment.accountId, enrollment.namespace, origin)) throw SyncJournalStale()
        val id = UUID.randomUUID().toString()
        val fence = local.chainReadFence?.restart(id) ?: SyncChainReadFence.begin(origin, id)
        dao.upsertChainEvidence(fenceRow(enrollment, fence))
        advance(enrollment, enrollment.appliedCommitId, enrollment.appliedStateId)
        SyncChainReadTicket(target, enrollment.replicaId, id)
    }

    private fun fenceRow(enrollment: SyncEnrollmentRow, fence: SyncChainReadFence) = SyncChainEvidenceRow(
        slot = "read-fence", accountId = enrollment.accountId, namespace = enrollment.namespace,
        replicaId = enrollment.replicaId, evidence = fence.encode())

    private suspend fun currentFence(enrollment: SyncEnrollmentRow, ticket: SyncChainReadTicket,
        requireCurrent: Boolean = true): SyncChainReadFence {
        val row = dao.chainEvidence().singleOrNull { it.slot == "read-fence" } ?: throw SyncJournalStale()
        val fence = SyncChainReadFence.decode(row.evidence)
        if (ticket.replicaId != enrollment.replicaId || (requireCurrent && ticket.id != fence.readId) ||
            ticket.target != SyncRemoteTarget(enrollment.accountId, enrollment.namespace, fence.origin) ||
            row != fenceRow(enrollment, fence)) throw SyncJournalStale()
        return fence
    }

    /** Remember logical names before attempting payload validation. Do not
     * roll back evidence just because the next network/validation step fails. */
    suspend fun noteChainInventory(ticket: SyncChainReadTicket, names: List<String>) {
        val current = db.withTransaction {
            val enrollment = dao.enrollment() ?: throw SyncJournalStale()
            // A superseded read of the SAME enrollment may have seen a
            // record the newer attempt missed. Retain the names, but never
            // authorize the older attempt. Throw only after committing them.
            val old = currentFence(enrollment, ticket, requireCurrent = false)
            val next = old.remember(ticket.target, names)
            if (next != old) {
                dao.upsertChainEvidence(fenceRow(enrollment, next))
                advance(enrollment, enrollment.appliedCommitId, enrollment.appliedStateId)
            }
            old.readId == ticket.id
        }
        if (!current) throw SyncJournalStale()
    }

    /** Called only after byte verification and the final captured-listing
     * check. Application repeats this check in the actual Room transaction. */
    suspend fun verifyChainRead(ticket: SyncChainReadTicket, observation: SyncChainObservation): SyncChainObservation = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (observation.target != ticket.target || observation.readId != null) throw SyncJournalStale()
        currentFence(enrollment, ticket).requireCovered(observation.target, observation.chain, ticket.id)
        val tracked = observation.copy(readId = ticket.id)
        // Also check the complete already verified manifest and local remote
        // receipts, even if the caller opened the session without a known prefix.
        (read() ?: throw SyncJournalStale()).chainObservationRow(tracked)
        tracked
    }

    /** A verified complete observation is remembered before installing images.
     * Missing local pending commits are not a coverage claim. */
    suspend fun noteChainObservation(expected: SyncEnrollmentRow, observation: SyncChainObservation): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val local = read() ?: throw SyncJournalStale()
        val row = local.chainObservationRow(observation)
        if (row == local.localChain?.observed) return@withTransaction local
        dao.upsertChainEvidence(row)
        advance(enrollment, enrollment.appliedCommitId, enrollment.appliedStateId)
        checkNotNull(read())
    }

    /** Read-only stale-device recovery review. No receipt, content mutation,
     * history publication or pruning; local saved work and backup state stay
     * intact. Caller must first note a fresh tracked complete observation. */
    suspend fun previewStaleRecovery(expected: SyncEnrollmentRow,
        observation: SyncChainObservation): SyncStaleRecoveryReview = db.withTransaction {
        val local = read() ?: throw SyncJournalStale()
        if (local.enrollment != expected) throw SyncJournalStale()
        local.prepareStaleRecovery(observation)
    }

    /** Capture the exact compatible proposal from the current journal. No
     * network access, no durable acknowledgement and no local data mutation. */
    suspend fun prepareStalePackage(expected: SyncEnrollmentRow,
        observation: SyncChainObservation): SyncStaleRecoveryPackage = db.withTransaction {
        SyncStaleRecoveryPackage.prepare(previewStaleRecovery(expected, observation))
    }

    /** Recheck a previously reviewed package before a future publication.
     * Even content-equivalent newer commits change the exact package ID. */
    suspend fun recheckStalePackage(expected: SyncEnrollmentRow, observation: SyncChainObservation,
        reviewedId: String): SyncStaleRecoveryPackage = db.withTransaction {
        prepareStalePackage(expected, observation).also { if (it.id != reviewedId) throw SyncJournalStale() }
    }

    /** Recipient-side acceptance planning from a fresh tracked, applied
     * current head. No write to content or remote history. The exact proof
     * and actual result must later be verified by completeStale and applyChain. */
    suspend fun prepareStaleAcceptance(expected: SyncEnrollmentRow, observation: SyncChainObservation,
        packetBytes: ByteArray): SyncStaleAcceptancePlan = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val local = checkedLive(enrollment).snapshot
        val chain = local.localChain ?: throw SyncJournalStale()
        if (observation.readId == null || local.chainReadFence == null ||
            local.chainObservationRow(observation) != chain.observed ||
            chain.applied != chain.observed.copy(slot = "applied") ||
            enrollment.scope != observation.chain.activeScope || local.pendingIds.isNotEmpty() ||
            local.applied != observation.chain.readyHead()) throw SyncJournalStale()
        SyncStaleAcceptancePlan.prepare(observation.target, observation.chain, packetBytes)
    }

    /** Capture an exact archival candidate only from a fresh tracked,
     * applied, fully acknowledged chain. The resulting immutable archive
     * does not retire any records or acknowledge any replica. */
    suspend fun prepareRetirementArchive(expected: SyncEnrollmentRow,
        observation: SyncChainObservation): SyncRetirementArchive = db.withTransaction {
        requireRetirementBase(expected, observation)
        SyncRetirementArchive.prepare(observation.target, observation.chain)
    }

    /** Prepare a compact successor instead of archiving every old payload.
     * The remote slot must still arbitrate it against ALL ordinary writes.
     * This transaction changes neither content nor the existing read fence. */
    suspend fun prepareCompactRetirement(expected: SyncEnrollmentRow, observation: SyncChainObservation,
        verifiedStateId: String, inventory: SyncDeviceInventory): SyncRetirementPreparation? = db.withTransaction {
        val local = requireRetirementBase(expected, observation)
        if (local.enrollment.appliedStateId != verifiedStateId) throw SyncJournalStale()
        val own = inventory.devices[expected.replicaId] ?: return@withTransaction null
        if (own.status != SyncDeviceStatus.ACTIVE || own.acknowledgement?.event?.matches(expected) != true) return@withTransaction null
        SyncCompactCheckpoint.prepare(observation.target, observation.chain, inventory)
    }

    private suspend fun requireRetirementBase(expected: SyncEnrollmentRow, observation: SyncChainObservation): SyncJournalSnapshot {
        val local = read() ?: throw SyncJournalStale()
        if (local.enrollment != expected) throw SyncJournalStale()
        if (local.deferredLocal != null) throw SyncJournalDeferred()
        val chain = local.localChain ?: throw SyncJournalStale()
        val fence = local.chainReadFence ?: throw SyncJournalStale()
        if (observation.readId == null || local.chainObservationRow(observation) != chain.observed ||
            chain.applied != chain.observed.copy(slot = "applied") ||
            fence.required != SyncChainReadFence.recordKeys(observation.target, observation.chain) ||
            local.pendingIds.isNotEmpty() || local.applied != observation.chain.readyHead() ||
            chain.archived + listOf(local.commits) != observation.chain.retainedHistories) throw SyncJournalStale()
        return local
    }

    suspend fun recheckRetirementArchive(expected: SyncEnrollmentRow, observation: SyncChainObservation,
        archiveId: String): SyncRetirementArchive = db.withTransaction {
        prepareRetirementArchive(expected, observation).also { if (it.id != archiveId) throw SyncJournalStale() }
    }

    /** Generic multi-epoch application. Verify the exact observed prefix
     * and retain every archived graph and pin. No pruning, no legacy receipt
     * conversion, and no replacement of uncovered local work. */
    suspend fun applyChain(expected: SyncEnrollmentRow, observation: SyncChainObservation,
        writeContent: suspend (SyncContent) -> Unit): SyncJournalSnapshot = db.withTransaction {
        val enrollment = dao.enrollment() ?: throw SyncJournalStale()
        if (enrollment != expected) throw SyncJournalStale()
        val loaded = checkedLive(enrollment)
        val local = loaded.snapshot
        val prepared = local.prepareChain(observation)
        val chain = observation.chain
        val manifest = SyncChainManifest.from(chain)
        val appliedRow = checkNotNull(local.localChain).observed.copy(slot = "applied")
        val remote = chain.retainedHistories.flatten().map { it.id }.toSet()
        val knownByScope = (local.localChain.archived + listOf(local.commits)).associateBy { it.first().scope }
        val histories = chain.retainedHistories.dropLast(1) + listOf(prepared.active)
        val ready = prepared.plan as? SyncPlan.Ready
        val applied = ready?.commit ?: local.applied
        val acknowledged = local.pendingIds.intersect(remote)
        if (appliedRow == local.localChain.applied && acknowledged.isEmpty() && applied.id == local.applied.id &&
            histories.all { history -> history.toSet() == knownByScope[history.first().scope]?.toSet() }) return@withTransaction local
        var contents = loaded.contents
        var bytes = loaded.bytes
        for (history in histories) {
            val known = knownByScope[history.first().scope].orEmpty()
            val ids = known.map { it.id }.toSet()
            val additions = history.filter { it.id !in ids }
            val stored = storeNew(additions, contents, bytes, remote, known)
            contents = stored.first; bytes = stored.second
        }
        for (id in acknowledged) check(dao.markVerified(id) == 1)
        val previous = collections.profileState() ?: throw SyncJournalStale()
        val next = if (applied.content == local.applied.content) previous else {
            writeContent(applied.content)
            check(collections.profileState() == previous && liveContent() == applied.content) { "Incomplete chain application" }
            previous.changed().also { collections.upsertProfileState(it) }
        }
        check(manifest.encode() == appliedRow.evidence)
        dao.upsertChainEvidence(appliedRow)
        val updated = enrollment.copy(epochId = chain.activeScope.epochId, appliedCommitId = applied.id,
            appliedStateId = next.stateId, journalRevision = Math.addExact(enrollment.journalRevision, 1))
        check(dao.updateEnrollment(updated) == 1)
        checkedLive(updated).snapshot
    }

    private suspend fun checkedLive(enrollment: SyncEnrollmentRow): Loaded {
        if (deferredMarker(enrollment) != null) throw SyncJournalDeferred()
        val state = collections.profileState() ?: throw SyncJournalStale()
        checkHead(enrollment, state)
        val loaded = load(enrollment)
        if (liveContent() != loaded.snapshot.applied.content) throw SyncJournalStale()
        return loaded
    }

    private fun checkHead(enrollment: SyncEnrollmentRow, state: ProfileStateEntity) {
        if (state.profileId != enrollment.profileId || state.stateId != enrollment.appliedStateId) throw SyncJournalStale()
    }

    private suspend fun advance(row: SyncEnrollmentRow, applied: String, stateId: String): SyncEnrollmentRow {
        val next = row.copy(appliedCommitId = applied, appliedStateId = stateId, journalRevision = Math.addExact(row.journalRevision, 1))
        check(dao.updateEnrollment(next) == 1)
        return next
    }

    private fun requireValid(scope: SyncScope, commits: Collection<SyncCommit>, heads: Set<String>): SyncPlan =
        SyncHistory.plan(scope, commits, heads).also { if (it is SyncPlan.Blocked) throw SyncJournalBlocked(it.reason) }

    private suspend fun storeNew(commits: List<SyncCommit>, oldContents: Map<String, Stored>, used: Long,
        verified: Set<String>, knownCommits: List<SyncCommit> = emptyList()): Pair<Map<String, Stored>, Long> {
        val contentByHash = oldContents.toMutableMap()
        val budget = ReconstructionBudget().apply { oldContents.values.forEach(::add) }
        var decoded = oldContents.values.sumOf { it.rawBytes.toLong() }
        if (decoded > MAX_DECODED_PAYLOAD_BYTES) throw SyncJournalLimit()
        val byId = (knownCommits + commits).associateBy { it.id }
        val newIds = commits.map { it.id }.toHashSet()
        // Observations may arrive in any order. Storing parents first permits
        // deltas for a complete newly fetched chain, not only local edits.
        val ordered = checkNotNull(SyncGraph.build(byId)).commits.filter { it.id in newIds }
        var total = used
        for (c in ordered) {
            val hash = c.content.fingerprint
            val prior = contentByHash[hash]
            if (prior != null) check(prior.content == c.content) { "Conflicting sync content hash" }
            else {
                val fullBytes = try { SyncContentCodec.encodedSize(c.content) } catch (_: SyncEncodingLimit) { throw SyncJournalLimit() }
                var delta: ByteArray? = null
                var depth = 0
                // A storage dependency is local representation only. Try the
                // first two available causal parent contents in canonical order;
                // an occasional complete checkpoint bounds dependency depth.
                val bases = c.parents.mapNotNull { byId[it]?.content?.fingerprint?.let(contentByHash::get) }
                    .filter { it.depth < MAX_DELTA_DEPTH }.distinctBy { it.content.fingerprint }.take(2)
                for (base in bases) {
                    val candidate = try { SyncContentCodec.encodeDelta(base.content, c.content) }
                        catch (_: SyncEncodingLimit) { continue }
                    if (candidate.size < (delta?.size ?: fullBytes)) {
                        delta = candidate; depth = base.depth + 1
                    }
                }
                val rawSize = delta?.size ?: fullBytes
                val stored = Stored(c.content, depth, fullBytes, rawSize)
                budget.add(stored)
                if (rawSize > MAX_DECODED_PAYLOAD_BYTES - decoded) throw SyncJournalLimit()
                val raw = delta ?: SyncContentCodec.encode(c.content)
                check(raw.size == rawSize)
                // Ordinary writes retain the old format. Only try the local
                // wrapper if this payload would otherwise exceed physical
                // capacity; all logical/dependency bounds still apply.
                val bytes = SyncJournalPayload.fit(raw, MAX_HISTORY_BYTES - total)
                decoded += rawSize
                total += bytes.size
                dao.insertContent(SyncContentRow(hash, bytes.size, syncBytesHash(bytes)))
                insertPayloadChunks(hash, bytes)
                c.content.imageHashes.sorted().chunked(512).forEach { hashes ->
                    dao.insertPins(hashes.map { SyncImagePinRow(hash, it) })
                }
                contentByHash[hash] = stored
            }
            dao.insertCommit(SyncCommitRow(c.id, c.parents.joinToString(","), c.kind.name, c.resolutionOf,
                hash, c.id in verified))
        }
        return contentByHash to total
    }

    private suspend fun insertPayloadChunks(hash: String, bytes: ByteArray) {
        var offset = 0; var part = 0
        while (offset < bytes.size) {
            val end = minOf(offset + CHUNK_BYTES, bytes.size)
            dao.insertChunk(SyncChunkRow(hash, part++, bytes.copyOfRange(offset, end)))
            offset = end
        }
    }

    private suspend fun readPayload(row: SyncContentRow): ByteArray {
        if (row.byteCount !in 12..SyncContentCodec.MAX_BYTES) throw SyncJournalLimit()
        val count = (row.byteCount + CHUNK_BYTES - 1) / CHUNK_BYTES
        val parts = dao.chunks(row.contentHash, count + 1)
        check(parts.size == count) { "Incomplete sync snapshot" }
        val payload = ByteArray(row.byteCount)
        var offset = 0
        for ((index, part) in parts.withIndex()) {
            val expected = minOf(CHUNK_BYTES, row.byteCount - offset)
            check(part.partIndex == index && part.contentHash == row.contentHash && part.payload.size == expected)
            part.payload.copyInto(payload, offset); offset += expected
        }
        check(syncBytesHash(payload) == row.payloadHash) { "Damaged sync snapshot" }
        return payload
    }

    private suspend fun load(enrollment: SyncEnrollmentRow): Loaded {
        check(dao.enrollmentCount() == 1 && enrollment.singletonId == 1 && enrollment.journalRevision >= 0 &&
            enrollment.protocolVersion == SyncCommit.VERSION && enrollment.accountId.isNotBlank() && enrollment.accountId.length <= 1024 &&
            enrollment.namespace in listOf("debug", "release")) { "Invalid synchronization enrollment" }
        check(UUID.fromString(enrollment.replicaId).toString() == enrollment.replicaId &&
            UUID.fromString(enrollment.appliedStateId).toString() == enrollment.appliedStateId)
        val scope = enrollment.scope
        val receiptRow = dao.epochReceipt()
        check(dao.epochReceiptCount() == if (receiptRow == null) 0 else 1) { "Invalid epoch receipt rows" }
        val covered = receiptRow?.let { SyncEpochReceipt.coveredIds(it) }.orEmpty()
        val recoveryRow = dao.recoveryReceipt()
        check(dao.recoveryReceiptCount() == if (recoveryRow == null) 0 else 1) { "Invalid recovery receipt rows" }
        val sourceIds = recoveryRow?.let {
            check(receiptRow != null) { "Orphan recovery receipt" }
            SyncLocalRecovery.ids(it.storedOldIds).also { ids -> check(ids.containsAll(covered)) }
        } ?: covered
        val sourceScope = receiptRow?.let { SyncEpochLink.decode(it.link.toByteArray(Charsets.US_ASCII)).source }
        val evidence = dao.chainEvidence()
        check(evidence.size <= 3 && evidence.map { it.slot }.distinct().size == evidence.size && evidence.all {
            it.slot in listOf("applied", "observed", "read-fence") && it.singletonId == 1 && it.accountId == enrollment.accountId &&
                it.namespace == enrollment.namespace && it.replicaId == enrollment.replicaId
        }) { "Invalid chain evidence rows" }
        val observedRow = evidence.singleOrNull { it.slot == "observed" }
        val appliedRow = evidence.singleOrNull { it.slot == "applied" }
        check(appliedRow == null || observedRow != null)
        val observedManifest = observedRow?.let { SyncChainManifest.decode(it.evidence) }
        val appliedManifest = appliedRow?.let { SyncChainManifest.decode(it.evidence) }
        val chainReadFence = evidence.singleOrNull { it.slot == "read-fence" }?.let { SyncChainReadFence.decode(it.evidence) }
        if (chainReadFence != null) {
            check(receiptRow == null && recoveryRow == null && dao.handoffObservationCount() == 0 &&
                chainReadFence.origin == (observedManifest?.origin ?: scope)) { "Invalid chain read fence" }
        }
        if (observedManifest != null) {
            check(receiptRow == null && recoveryRow == null && dao.handoffObservationCount() == 0) { "Mixed legacy and chain evidence" }
            check(observedManifest.origin.profileId == enrollment.profileId &&
                (appliedManifest?.scopes?.last() ?: observedManifest.origin) == scope)
            if (appliedManifest != null) observedManifest.requireExtends(appliedManifest)
        }
        val archivedScopes = appliedManifest?.let { manifest -> manifest.retainedIds.dropLast(1).flatMapIndexed { i, ids ->
            ids.map { it to manifest.scopes[i] }
        }.toMap() }.orEmpty()
        val historicalIds = sourceIds + archivedScopes.keys
        val limit = if (appliedManifest != null) minOf(SyncEpochChain.MAX_CHAIN_COMMITS, SyncGraph.MAX_COMMITS + historicalIds.size)
            else SyncGraph.MAX_COMMITS + sourceIds.size
        val rows = dao.commits(limit + 1)
        val contentRows = dao.contents(limit + 1)
        if (rows.size > limit || contentRows.size > limit) throw SyncJournalLimit()
        check(rows.map { it.id }.toSet().containsAll(historicalIds)) { "Missing covered epoch commits" }
        check(rows.filter { it.id in historicalIds }.all { it.remoteVerified }) { "Unverified covered epoch commits" }
        if (receiptRow != null) check(rows.any { it.id == receiptRow.successorAppliedId && it.id !in sourceIds && it.remoteVerified })
        check(contentRows.map { it.contentHash }.toSet() == rows.map { it.contentHash }.toSet()) { "Missing or orphan sync content" }
        var bytes = 0L; var decoded = 0L; var chunks = 0L; var pins = 0L
        val byHash = contentRows.associateBy { it.contentHash }
        val contents = mutableMapOf<String, Stored>()
        val visiting = mutableSetOf<String>()
        val budget = ReconstructionBudget()
        // Validate the entire physical budget before reading or reconstructing.
        for (row in contentRows) {
            if (row.byteCount !in 12..SyncContentCodec.MAX_BYTES || row.byteCount.toLong() > MAX_HISTORY_BYTES - bytes) throw SyncJournalLimit()
            bytes += row.byteCount
        }
        suspend fun resolve(hash: String, pathDepth: Int): Stored {
            if (pathDepth > MAX_DELTA_DEPTH) throw SyncJournalLimit()
            contents[hash]?.let { return it }
            check(visiting.add(hash)) { "Cyclic sync storage dependency" }
            val row = checkNotNull(byHash[hash]) { "Missing sync delta base" }
            val count = (row.byteCount + CHUNK_BYTES - 1) / CHUNK_BYTES
            val payload = SyncJournalPayload.unpack(readPayload(row), MAX_DECODED_PAYLOAD_BYTES - decoded)
            decoded += payload.size
            val dependency = SyncContentCodec.deltaBase(payload)
            val base = dependency?.let { resolve(it, pathDepth + 1) }
            val depth = (base?.depth ?: -1) + 1
            if (depth > MAX_DELTA_DEPTH) throw SyncJournalLimit()
            val content = if (base == null) SyncContentCodec.decode(payload) else SyncContentCodec.decodeDelta(payload, base.content)
            check(content.fingerprint == hash) { "Wrong sync content identity" }
            val fullBytes = if (base == null) payload.size else SyncContentCodec.encodedSize(content)
            val stored = Stored(content, depth, fullBytes, payload.size)
            budget.add(stored)
            val imagePins = dao.pins(hash, content.imageHashes.size + 1)
            check(imagePins == content.imageHashes.sorted()) { "Missing or invalid sync image pins" }
            chunks += count; pins += imagePins.size
            contents[hash] = stored
            visiting.remove(hash)
            return stored
        }
        for (row in contentRows) resolve(row.contentHash, 0)
        check(dao.chunkCount() == chunks && dao.pinCount() == pins) { "Orphan sync snapshot rows" }
        val commits = rows.map { row ->
            check(row.parentIds.length <= SyncGraph.MAX_FRONTIER * 65)
            val parents = if (row.parentIds.isEmpty()) emptyList() else row.parentIds.split(',')
            val commitScope = archivedScopes[row.id] ?: if (row.id in sourceIds) checkNotNull(sourceScope) else scope
            val commit = SyncCommit.create(commitScope, parents, contents.getValue(row.contentHash).content, SyncCommitKind.valueOf(row.kind), row.resolutionOf)
            check(commit.id == row.id && commit.parents == parents) { "Wrong sync commit identity" }
            commit
        }
        val active = commits.filter { it.id !in historicalIds }
        val plan = requireValid(scope, active, setOf(enrollment.appliedCommitId))
        val receipt = receiptRow?.let { SyncEpochReceipt.verify(it, enrollment, commits.filter { c -> c.id in covered }, active,
            commits.filter { c -> c.id in sourceIds }) }
        val pending = java.util.Collections.unmodifiableSet(rows.filterNot { it.remoteVerified }.map { it.id }.toSet())
        val recovery = recoveryRow?.let { SyncLocalRecovery.verify(it, checkNotNull(receipt),
            commits.filter { c -> c.id in sourceIds }, active, active.map { c -> c.id }.toSet() - pending) }
        // Even a structurally valid active graph cannot authorize an imported
        // change without the durable verified proof prefix. Fail closed on a
        // missing receipt, including after process death or damaged storage.
        val localChain = observedRow?.let { observed ->
            val archived = appliedManifest?.scopes?.dropLast(1)?.map { past -> frozen(commits.filter { it.scope == past }) }.orEmpty()
            val local = SyncLocalChain(observed, appliedRow, frozen(archived))
            val verifiedActive = active.map { it.id }.toSet() - pending
            val seen = checkNotNull(observedManifest)
            check(seen.retainedIds[seen.scopes.indexOf(scope)].containsAll(verifiedActive)) { "Missing observed active history" }
            if (appliedManifest != null) {
                check(verifiedActive == appliedManifest.ids.last()) { "Wrong applied chain coverage" }
                val replay = checkNotNull(local.verifyActive(active))
                check(replay.ledgers.all { it.uncoveredOldIds.isEmpty() }) { "Uncovered stored old history" }
            }
            local
        }
        check(recovery != null || localChain?.applied != null || active.none { it.kind == SyncCommitKind.RECOVERY }) { "Missing durable recovery proof" }
        val handoffObservation = dao.handoffObservation()
        check(dao.handoffObservationCount() == if (handoffObservation == null) 0 else 1)
        if (handoffObservation != null) {
            check(receipt == null && recovery == null) { "Old-device observation survived handoff" }
            handoffObservation.requireValid(enrollment, active.map { it.id }.toSet() - pending)
        }
        return Loaded(SyncJournalSnapshot(enrollment, frozen(active), pending, plan, epochReceipt = receipt,
            recoveryReceipt = recovery, handoffObservation = handoffObservation, localChain = localChain,
            chainReadFence = chainReadFence), contents, bytes)
    }
}

/** A preparation token is the complete local enrollment/version plus a verified
 * candidate ID. The same check is repeated in the final Room transaction. */
internal fun SyncJournalSnapshot.requireReady(expectedCommitId: String): SyncPlan.Ready {
    if (deferredLocal != null) throw SyncJournalDeferred()
    val ready = plan as? SyncPlan.Ready ?: throw SyncJournalConflict()
    if (ready.commit.id != expectedCommitId) throw SyncJournalStale()
    return ready
}
