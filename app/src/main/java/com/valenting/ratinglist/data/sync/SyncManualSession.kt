package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.ProfileHead
import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.RatingListDatabase
import com.valenting.ratinglist.data.local.head
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** One explicit replacement decision, bound to verified content on both sides.
 * Never persisted as authorization to discard independent local data. */
internal data class SyncJoinOffer(val localHead: ProfileHead, val target: SyncRemoteTarget, val remoteCommitId: String) {
    init { require(remoteCommitId.matches(Regex("[0-9a-f]{64}"))) }
}
internal class SyncJoinMismatch(val offer: SyncJoinOffer) : IllegalStateException("The local profile does not match the current shared profile")
internal class SyncManualAccountBlocked : IllegalStateException("Ambiguous or unsupported shared profile on this Drive account")
internal enum class SyncManualResult { CURRENT, PENDING, EDITOR_OPEN, CONFLICT, RECOVERY_REQUIRED, JOIN_MISMATCH, WRONG_ACCOUNT, NOT_ENROLLED, DEVICE_INACTIVE }

/** Exact materialized local state verified by the completed exchange. Never
 * infer this from a later Room read: a new local edit could already exist. */
internal data class SyncManualReport(val result: SyncManualResult, val verifiedStateId: String? = null,
    val joinOffer: SyncJoinOffer? = null, val permittedMissingOriginals: Set<String> = emptySet()) {
    init {
        require((result == SyncManualResult.CURRENT) == (verifiedStateId != null))
        require(joinOffer == null || result == SyncManualResult.JOIN_MISMATCH)
        require(permittedMissingOriginals.isEmpty() || result == SyncManualResult.CURRENT)
    }
}

/** Stable origin for the profile first shared on this Drive account. */
internal fun manualSyncOrigin(profileId: String): SyncScope = SyncScope(profileId,
    UUID.nameUUIDFromBytes("rating-list-sync-origin-v1:$profileId".toByteArray(Charsets.UTF_8)).toString())

/** Discover the one logical profile across the entire variant namespace.
 * Image-only uploads are not profiles. Unknown reserved names and multiple
 * profiles fail closed rather than allowing a new origin to hide them. */
internal fun manualSharedProfileId(namespace: String, names: Collection<String>): String? {
    require(namespace in setOf("debug", "release"))
    val prefix = "rating-list-sync-$namespace-"
    val ids = mutableSetOf<String>()
    for (name in names) {
        if (!name.startsWith(prefix)) continue
        val suffix = name.removePrefix(prefix)
        if (suffix.startsWith("image-")) {
            if (!suffix.removePrefix("image-").matches(Regex("[0-9a-f]{64}"))) throw SyncManualAccountBlocked()
            continue
        }
        val record = suffix
        val id = record.take(36)
        val canonical = runCatching { UUID.fromString(id).toString() }.getOrNull()
        if (canonical != id || record.getOrNull(36) != '-') throw SyncManualAccountBlocked()
        ids += id
        if (ids.size > 1) throw SyncManualAccountBlocked()
    }
    return ids.singleOrNull()
}

/** A consistent discovery hint, never a verified profile or join receipt. */
internal suspend fun discoverManualSharedProfile(files: CloudFiles, accountId: String, namespace: String,
    authorizedAccountId: suspend () -> String): String? {
    suspend fun read(): String? {
        require(authorizedAccountId() == accountId)
        val listed = files.list()
        require(listed.size <= 200_000 && listed.map { it.id }.distinct().size == listed.size)
        require(authorizedAccountId() == accountId)
        return manualSharedProfileId(namespace, listed.map { it.name })
    }
    val first = read()
    if (read() != first) throw SyncManualAccountBlocked()
    return first
}

/** One bounded foreground exchange using the existing journal and immutable
 * transport. No implicit enrollment, deletion, checkpoint or conflict choice.
 * The owning runtime serializes this operation with account changes. */
internal class SyncManualSession(private val db: RatingListDatabase, private val store: ImageBlobStore,
    private val files: CloudFiles, private val accountId: String, private val namespace: String,
    private val deviceRegistry: SyncDeviceRegistry? = null, private val authority: SyncPublicationAuthority? = null,
    private val authorizedAccountId: suspend () -> String) {
    private val repository = CollectionRepository(db, images = store)
    private val journal = SyncJournal(db)
    private data class ImageBasis(val binding: SyncEnrollmentRow, val target: SyncRemoteTarget,
        val historyHash: String, val hashes: Set<String>)
    private var imageBasis: ImageBasis? = null

    private fun currentReport(local: SyncJournalSnapshot): SyncManualReport {
        val binding = local.enrollment
        val evidence = local.localChain
        val plan = local.plan as? SyncPlan.Ready
        val appliedEvidence = evidence?.applied
        imageBasis = if (authority != null && evidence != null && appliedEvidence != null &&
            appliedEvidence == evidence.observed.copy(slot = "applied") &&
            plan != null && plan.commit == local.applied && !plan.newCommit && local.pendingIds.isEmpty() && local.deferredLocal == null) {
            ImageBasis(binding, SyncRemoteTarget(binding.accountId, binding.namespace,
                SyncScope(binding.profileId, binding.epochId)),
                syncBytesHash(appliedEvidence.evidence.toByteArray(Charsets.US_ASCII)), local.applied.content.imageHashes)
        } else null
        val omissions = imageBasis?.let { authority?.permittedMissingOriginals(it.target, it.historyHash) }.orEmpty()
        return SyncManualReport(SyncManualResult.CURRENT, binding.appliedStateId, permittedMissingOriginals = omissions)
    }

    private suspend fun discoverProfile(): String? =
        discoverManualSharedProfile(files, accountId, namespace, authorizedAccountId)

    /** The existing transport verifies all bytes and repeated listings for its
     * selected history. Enforce the one-profile rule on those SAME listings,
     * including the final readback; never ignore another visible profile. */
    private fun scopedFiles(profileId: String, mustExist: Boolean, delegate: CloudFiles = files): CloudFiles = object : CloudFiles by delegate {
        private var seen = mustExist
        override suspend fun list(): List<CloudFile> {
            val listed = delegate.list()
            val found = manualSharedProfileId(namespace, listed.map { it.name })
            if (found != null && found != profileId || found == null && seen) throw SyncManualAccountBlocked()
            if (found != null) seen = true
            return listed
        }
    }

    private suspend fun open(local: SyncJournalSnapshot, delegate: CloudFiles? = null): SyncRemoteChain {
        val known = local.localChain?.let { SyncChainManifest.decode(it.observed.evidence) }
        val origin = known?.origin ?: local.chainReadFence?.origin ?: SyncScope(local.enrollment.profileId, local.enrollment.epochId)
        val mustExist = known != null || local.commits.any { it.id !in local.pendingIds } ||
            local.chainReadFence?.let { it.overflow || it.required.isNotEmpty() } == true
        return SyncRemoteChain.open(SyncRemoteTarget(accountId, namespace, origin), namespace,
            scopedFiles(origin.profileId, mustExist, delegate ?: authority?.dataFilesFor(origin) ?: files), known, authorizedAccountId)
    }

    private suspend fun receive(local: SyncJournalSnapshot): SyncJournalSnapshot {
        val received = open(local).receiveDurably(journal, local.enrollment, store)
        try {
            // The read fence advances the journal. Re-read the exact current
            // local state; the repository repeats its checks in the transaction.
            authority?.requireAccepted(received.observation)
            val latest = checkNotNull(journal.read())
            require(latest.enrollment.replicaId == local.enrollment.replicaId && authorizedAccountId() == accountId)
            return repository.applySyncChain(latest.enrollment, received.observation, received.draftId)
        } finally { withContext(NonCancellable + Dispatchers.IO) { store.discard(received.draftId) } }
    }

    /** Refresh the verified remote frontier first. If either the choices or
     * local state changed, refuse the old decision. Save the resolution as
     * pending, not as a claimed remote publication. The ordinary exchange
     * will publish it (and any genuinely concurrent new branch) normally. */
    suspend fun resolveReviewed(request: SyncResolutionRequest, scratch: File): SyncManualReport {
        if (request.review.accountId != accountId || request.review.namespace != namespace) throw SyncJournalStale()
        val before = journal.read() ?: throw SyncJournalStale()
        if (before.reviewResolution(request.review.general) != request.review) throw SyncJournalStale()
        val refreshed = runReported(false, scratch)
        if (refreshed.result != SyncManualResult.CONFLICT || authorizedAccountId() != accountId) throw SyncJournalStale()
        val latest = journal.read() ?: throw SyncJournalStale()
        if (latest.reviewResolution(request.review.general) != request.review) throw SyncJournalStale()
        repository.resolveSyncConflict(latest.enrollment, request)
        return SyncManualReport(SyncManualResult.PENDING)
    }

    /** Optional maintenance after a successful ordinary exchange. The local
     * journal remains authoritative. Never convert a conflict, incomplete read
     * or pending local edit into permission to retire logical data. */
    suspend fun maintainCurrent(report: SyncManualReport): Int = withContext(Dispatchers.IO) {
        if (report.result != SyncManualResult.CURRENT) return@withContext 0
        val local = journal.read() ?: return@withContext 0
        if (local.enrollment.accountId != accountId || local.enrollment.namespace != namespace ||
            local.enrollment.appliedStateId != report.verifiedStateId || local.pendingIds.isNotEmpty() ||
            local.deferredLocal != null) return@withContext 0
        val evidence = local.localChain ?: return@withContext 0
        if (evidence.applied != evidence.observed.copy(slot = "applied")) return@withContext 0
        val chain = evidence.verifyActive(local.commits) ?: return@withContext 0
        if (chain.readyHead() != local.applied) return@withContext 0
        val target = SyncRemoteTarget(accountId, namespace, chain.origin)
        val fence = local.chainReadFence ?: return@withContext 0
        fence.requireCovered(target, chain, fence.readId)
        require(authorizedAccountId() == accountId)
        journal.compactRetainedStorage(local.enrollment)
        repository.recoverImages()
        // A later concurrent edit does not invalidate byte-identical physical
        // redundancy. This operation never deletes the last copy of any name.
        if (authority?.current() != null) return@withContext 0
        SyncPhysicalCleanup(scopedFiles(target.scope.profileId, true), target, authorizedAccountId)
            .removeRedundantCopies(chain)
    }

    /** Non-destructive preflight for the bounded-generation protocol. Refresh
     * the complete tracked remote graph and exact device acknowledgements;
     * no current report by itself permits retiring history. This does NOT
     * publish an epoch, authorize a slot, detach a device, or delete files.
     * Ordinary runtime publication is deliberately unchanged until it can
     * participate in the same writer fence. */
    suspend fun prepareCurrentRetirement(report: SyncManualReport, requireInactive: Boolean = false): SyncRetirementPreparation? = withContext(Dispatchers.IO) {
        val registry = deviceRegistry ?: return@withContext null
        if (report.result != SyncManualResult.CURRENT) return@withContext null
        val local = journal.read() ?: return@withContext null
        val binding = local.enrollment
        if (binding.accountId != accountId || binding.namespace != namespace ||
            binding.appliedStateId != report.verifiedStateId || local.pendingIds.isNotEmpty() ||
            local.deferredLocal != null || registry.disconnectionPending(binding)) return@withContext null
        val evidence = local.localChain ?: return@withContext null
        if (evidence.applied != evidence.observed.copy(slot = "applied")) return@withContext null
        val chain = evidence.verifyActive(local.commits) ?: return@withContext null
        if (chain.readyHead() != local.applied) return@withContext null
        val observation = open(local).observeDurably(journal, binding)
        authority?.requireAccepted(observation)
        val latest = journal.read() ?: throw SyncJournalStale()
        if (latest.enrollment.replicaId != binding.replicaId || latest.enrollment.accountId != accountId ||
            latest.enrollment.namespace != namespace) throw SyncJournalStale()
        val noted = journal.noteChainObservation(latest.enrollment, observation)
        if (noted.enrollment.appliedStateId != report.verifiedStateId || noted.pendingIds.isNotEmpty() ||
            noted.deferredLocal != null || noted.localChain?.applied != noted.localChain?.observed?.copy(slot = "applied"))
            return@withContext null
        val inventory = registry.inventory(binding.profileId)
        if (requireInactive && inventory.devices.values.none { it.status != SyncDeviceStatus.ACTIVE }) return@withContext null
        if (registry.disconnectionPending(binding) || authorizedAccountId() != accountId) throw SyncJournalStale()
        journal.prepareCompactRetirement(noted.enrollment, observation, requireNotNull(report.verifiedStateId), inventory)
    }

    /** Compact acknowledged history when its commit count or encoded size
     * warrants it. Removing an image is no longer a reason to compact causal
     * history. Original bytes have their own ready-head maintenance fence. */
    suspend fun retireCurrent(report: SyncManualReport, scratch: File, minimumCommits: Int = 32,
        minimumRegistryDevices: Int = 64): SyncManualReport? = withContext(Dispatchers.IO) {
        require(minimumCommits >= 2 && minimumRegistryDevices >= 2)
        val owner = authority ?: return@withContext null
        if (report.result != SyncManualResult.CURRENT) return@withContext null
        val local = journal.read() ?: return@withContext null
        if (local.enrollment.appliedStateId != report.verifiedStateId || local.pendingIds.isNotEmpty()) return@withContext null
        val historyBytes = local.commits.distinctBy { it.content.fingerprint }.sumOf { SyncContentCodec.encodedSize(it.content).toLong() }
        val historySmall = local.commits.size < minimumCommits && historyBytes < 32L * 1024 * 1024
        if (historySmall && !owner.registryRetentionPressure(minimumRegistryDevices)) {
            owner.pruneRetiredMetadata()
            return@withContext null
        }
        val base = owner.current() ?: return@withContext null
        val preparation = prepareCurrentRetirement(report, requireInactive = historySmall) ?: run {
            // Previously accepted retirement is independent of whether the
            // next generation has enough acknowledgements to compact again.
            owner.pruneRetiredMetadata()
            return@withContext null
        }
        owner.compact(base.cursor, preparation, scratch)
        val result = runReported(false, scratch)
        if (result.result == SyncManualResult.CURRENT) owner.pruneRetiredMetadata()
        result
    }

    /** Best-effort automatic original cleanup. Use the actual completed
     * exchange, never a local deletion as authority.
     * Idle checks with no eligible objects do not perform another exchange. */
    suspend fun maintainUnusedDriveImages(report: SyncManualReport, scratch: File): SyncManualReport = withContext(Dispatchers.IO) {
        val owner = authority ?: return@withContext report
        val basis = imageBasis ?: return@withContext report
        if (report.result != SyncManualResult.CURRENT || report.verifiedStateId != basis.binding.appliedStateId)
            return@withContext report
        try {
            if (!owner.hasImageCleanup(basis.target, basis.historyHash, basis.hashes)) return@withContext report
            // A partially completed deletion may already have changed the remote
            // inventory. Discard the pre-maintenance observation on error.
            imageBasis = null
            val local = journal.read() ?: throw SyncJournalStale()
            val binding = local.enrollment
            if (binding != basis.binding || binding.accountId != accountId || binding.namespace != namespace ||
                local.pendingIds.isNotEmpty() || local.deferredLocal != null) throw SyncJournalStale()
            val evidence = local.localChain ?: throw SyncJournalStale()
            if (evidence.applied != evidence.observed.copy(slot = "applied")) throw SyncJournalStale()
            val chain = evidence.verifyActive(local.commits) ?: throw SyncJournalStale()
            if (chain.readyHead() != local.applied || syncManifestHash(chain) != basis.historyHash) throw SyncJournalStale()
            owner.removeUnusedImages(basis.target, basis.historyHash, local.applied.id, scratch) {
                if (journal.binding() != binding || authorizedAccountId() != accountId) throw SyncJournalStale()
                SyncEditorGate.forDatabase(db).requireApplicationAllowed()
            }
            // Check the post-removal frontier and historical omission
            // evidence. No fabricated receipt or modification of local content.
            runReported(false, scratch)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) {
            // The original exchange succeeded; retry maintenance after a
            // later verified exchange, including after process death. Exact
            // accepted exclusion records survive an interrupted delete.
            imageBasis = null
            report
        }
    }

    /** Metadata maintenance does not advance the profile head or acknowledge
     * a local edit. The authority arbitrates the checkpoint against every
     * ordinary publication, renewal, disconnection and content compaction. */
    suspend fun maintainControl(scratch: File): Int = withContext(Dispatchers.IO) {
        val owner = authority ?: return@withContext 0
        owner.checkpointCatalog(scratch)
        if (owner.sealDue()) owner.sealCatalog(scratch)
        owner.pruneControl()
    }

    /** Complete online unlink only after the current content is acknowledged.
     * Persist the runtime's disconnection intent before publishing a terminal
     * record. A retry after an unknown response never runs another exchange.
     * An already expired replica can unlink without reviving its lease.
     * Its materialized offline edits stay independent; unresolved alternatives
     * or unverified history still prevent unlink. */
    suspend fun disconnectOnline(scratch: File, resuming: Boolean = false,
        beforeRemoteDisconnect: suspend () -> Unit = {}): Unit = withContext(Dispatchers.IO) {
        val registry = requireNotNull(deviceRegistry)
        require(authorizedAccountId() == accountId)
        val binding = journal.binding() ?: throw SyncDetachBlocked()
        if (binding.accountId != accountId || binding.namespace != namespace) throw SyncDetachBlocked()
        SyncEditorGate.forDatabase(db).requireApplicationAllowed()
        authority?.ensure(binding.profileId, scratch) { registry.inventory(binding.profileId) }
        val status = registry.registration(binding).status
        val report = if (!resuming && !registry.disconnectionPending(binding) && status !in setOf(SyncDeviceStatus.EXPIRED, SyncDeviceStatus.DISCONNECTED)) {
            val checked = runReported(false, scratch)
            maintainUnusedDriveImages(checked, scratch).also { if (it.result != SyncManualResult.CURRENT) throw SyncDetachBlocked() }
        } else null
        val expected = if (report != null) journal.detachableEnrollment() else journal.detachableInactiveEnrollment()
        if (report != null && report.verifiedStateId != expected.appliedStateId) throw SyncJournalStale()
        beforeRemoteDisconnect()
        val terminal = registry.disconnect(expected, scratch)
        require(authorizedAccountId() == accountId)
        // The final transaction checks the exact enrollment again. A local
        // edit racing the terminal write stays safely in the local journal.
        SyncEditorGate.forDatabase(db).requireApplicationAllowed()
        if (report != null) {
            if (!terminal.belongsTo(expected)) throw SyncJournalStale()
            repository.detachSync(expected)
        } else repository.detachInactiveSync(expected, terminal)
    }

    /** No new data, no pending local changes and no renewal due. A fresh
     * authority inventory has already verified the physical references. Use
     * the exact previously verified graph and the current checked journal;
     * missing/damaged local originals fall back to the full repair path. */
    private suspend fun unchanged(local: SyncJournalSnapshot, state: SyncAuthorityState): SyncManualReport? {
        val registry = deviceRegistry ?: return null
        val owner = authority ?: return null
        val evidence = local.localChain ?: return null
        val fence = local.chainReadFence ?: return null
        if (local.pendingIds.isNotEmpty() || local.deferredLocal != null ||
            evidence.applied != evidence.observed.copy(slot = "applied") ||
            state.cursor.target.scope != SyncScope(local.enrollment.profileId, local.enrollment.epochId)) return null
        val chain = evidence.verifyActive(local.commits) ?: return null
        if (chain.readyHead() != local.applied || syncManifestHash(chain) != state.cursor.historyHash) return null
        // An incomplete previous read must be recovered by the full path,
        // never silently cleared or mistaken for a permanent error here.
        try { fence.requireCovered(state.cursor.target, chain, fence.readId) }
        catch (_: SyncEpochRecoveryRequired) { return null }
        catch (_: SyncJournalStale) { return null }
        val records = owner.unchangedRegistry(state) ?: return null
        if (!registry.alreadyAcknowledged(local.enrollment, records, state.registryProof)) return null
        SyncEditorGate.forDatabase(db).requireApplicationAllowed()
        val listedImages = state.refs.map { it.logicalName }.toSet()
        val absentRetired = state.retiredImageHashes.filterTo(mutableSetOf()) { state.cursor.target.imageName(it) !in listedImages }
        val requiredImages = chain.requiredImageHashes - chain.omittedOriginals(absentRetired)
        val originalsIntact = store.exclusive {
            try {
                requiredImages.forEach { store.requireOriginal(it) }
                true
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { false }
        }
        if (!originalsIntact || journal.binding() != local.enrollment) return null
        return currentReport(local)
    }

    suspend fun run(allowEnrollment: Boolean, scratch: File): SyncManualResult =
        runReported(allowEnrollment, scratch).result

    suspend fun runReported(allowEnrollment: Boolean, scratch: File, expectedSharedProfileId: String? = null,
        replacement: SyncJoinOffer? = null, onSharedProfileDiscovered: suspend (String) -> Unit = {}): SyncManualReport = withContext(Dispatchers.IO) {
        imageBasis = null
        require(scratch.isDirectory && authorizedAccountId() == accountId)
        try {
            var local = journal.read()
            if (replacement != null && (!allowEnrollment || local != null ||
                    replacement.target.accountId != accountId || replacement.target.namespace != namespace)) throw SyncJournalStale()
            if (local == null) {
                if (!allowEnrollment) return@withContext SyncManualReport(SyncManualResult.NOT_ENROLLED)
                val state = repository.initializeProfileState()
                if (replacement != null && state.head != replacement.localHead) throw SyncJournalStale()
                val sharedProfileId = discoverProfile()
                if (replacement != null && sharedProfileId != replacement.target.scope.profileId) throw SyncJournalStale()
                if (expectedSharedProfileId != null && sharedProfileId != expectedSharedProfileId) throw SyncManualAccountBlocked()
                // Persist the discovery fence before reading any remote bytes,
                // even if the later join is blocked, interrupted or conflicting.
                if (sharedProfileId != null) onSharedProfileDiscovered(sharedProfileId)
                val currentAuthority = authority?.current()
                val origin = currentAuthority?.cursor?.target?.scope ?: manualSyncOrigin(sharedProfileId ?: state.profileId)
                if (currentAuthority != null && origin.profileId != sharedProfileId) throw SyncManualAccountBlocked()
                // Validate the registry before any independent local profile
                // is replaced. Registry records do not authorize a new root.
                deviceRegistry?.inventory(origin.profileId)
                val remote = SyncRemoteChain.open(SyncRemoteTarget(accountId, namespace, origin), namespace,
                    scopedFiles(origin.profileId, sharedProfileId != null, authority?.dataFilesFor(origin) ?: files), authorizedAccountId = authorizedAccountId)
                val join = remote.receiveForJoin(store)
                local = if (join == null) {
                    if (sharedProfileId != null || replacement != null) throw SyncManualAccountBlocked()
                    journal.enrollAtOrigin(accountId, namespace, state.head, origin)
                } else try {
                    require(authorizedAccountId() == accountId)
                    authority?.requireAccepted(join.observation)
                    repository.joinSyncFromDrive(state.head, join.observation, join.draftId, replacement)
                } finally { withContext(NonCancellable + Dispatchers.IO) { store.discard(join.draftId) } }
            }
            if (local.enrollment.accountId != accountId || local.enrollment.namespace != namespace)
                return@withContext SyncManualReport(SyncManualResult.WRONG_ACCOUNT)
            // The runtime supplies the registry for every ordinary exchange.
            // Low-level protocol tests without a registry cannot authorize retirement.
            val bootstrap = local.localChain == null && local.commits.map { it.id }.toSet() == local.pendingIds
            if (local.deferredLocal != null) {
                if (authority == null || authority.current() != null) deviceRegistry?.contact(local.enrollment, scratch)
                return@withContext SyncManualReport(SyncManualResult.RECOVERY_REQUIRED)
            }
            if (bootstrap) {
                deviceRegistry?.requireBootstrapAllowed(local.enrollment)
                val root = local.commits.single { it.kind == SyncCommitKind.ROOT }
                val mayCreate = local.chainReadFence?.let { !it.overflow && it.required.isEmpty() } ?: true
                open(local).exchangeDurably(journal, local.enrollment) {
                    it.publishInitial(root, mayCreate, scratch, store::requireOriginal)
                }
                local = checkNotNull(journal.read())
            }
            // Bootstrap is the only pre-registration write: its root has now
            // been verified. All ordinary publication must be registered.
            val profileId = local.enrollment.profileId
            // Avoid an identical second authority scan on already bootstrapped
            // accounts. Bootstrap still performs its complete verification.
            val generation = authority?.let { owner ->
                owner.current() ?: run {
                    owner.ensure(profileId, scratch) { deviceRegistry?.inventory(profileId) }
                    owner.current() ?: throw SyncAuthorityBlocked()
                }
            }
            if (generation != null) {
                if (generation.cursor.target.scope.profileId != profileId) throw SyncAuthorityBlocked()
                unchanged(local, generation)?.let { return@withContext it }
            }
            if (generation != null && generation.cursor.target.scope.epochId != local.enrollment.epochId) {
                val previousEpoch = local.enrollment.epochId
                val registration = deviceRegistry?.registration(local.enrollment)
                if (registration?.status in setOf(SyncDeviceStatus.EXPIRED, SyncDeviceStatus.DISCONNECTED)) throw SyncDeviceInactive()
                val retired = generation.retirements.singleOrNull { it.proof.link.source.epochId == previousEpoch }
                    ?: throw SyncEpochRecoveryRequired()
                if (retired.proof.link.successor != generation.cursor.target.scope || local.enrollment.replicaId !in retired.acknowledgedReplicas)
                    throw SyncEpochRecoveryRequired()
                deviceRegistry?.contact(local.enrollment, scratch)
                local = repository.adoptCompactGeneration(local.enrollment, retired)
            }
            deviceRegistry?.contact(local.enrollment, scratch)
            local = receive(local)
            // Even conflicting branches can be safely published. No resolution
            // is selected; a subsequent tracked read retains all alternatives.
            if (local.pendingIds.isNotEmpty()) {
                val scope = SyncScope(local.enrollment.profileId, local.enrollment.epochId)
                val captured = local
                val verifiedIds = captured.commits.map { it.id }.toSet() - captured.pendingIds
                if (authority != null) {
                    // A private staged view is NOT a durable remote observation.
                    // Only the accepted batch may reach the journal read fence.
                    authority.publishData(scratch) { staged, history ->
                        open(captured, staged).publishActive(scope, captured.commits, verifiedIds,
                            scratch, history, store::requireOriginal).observation
                    }
                } else open(captured).exchangeDurably(journal, captured.enrollment) {
                    it.publishActive(scope, captured.commits, verifiedIds, scratch, store::requireOriginal)
                }
                local = receive(checkNotNull(journal.read()))
            }
            when {
                local.deferredLocal != null || local.plan is SyncPlan.Blocked -> SyncManualReport(SyncManualResult.RECOVERY_REQUIRED)
                local.plan is SyncPlan.Conflicted || local.plan is SyncPlan.CausalConflict -> SyncManualReport(SyncManualResult.CONFLICT)
                local.pendingIds.isNotEmpty() -> SyncManualReport(SyncManualResult.PENDING)
                else -> {
                    deviceRegistry?.acknowledge(local.enrollment, scratch)
                    currentReport(local)
                }
            }
        } catch (_: SyncEditorOpen) { SyncManualReport(SyncManualResult.EDITOR_OPEN) }
        catch (_: SyncManualAccountBlocked) { SyncManualReport(SyncManualResult.RECOVERY_REQUIRED) }
        catch (mismatch: SyncJoinMismatch) { SyncManualReport(SyncManualResult.JOIN_MISMATCH, joinOffer = mismatch.offer) }
        catch (_: SyncJournalConflict) { SyncManualReport(SyncManualResult.CONFLICT) }
        catch (_: SyncEpochRecoveryRequired) { SyncManualReport(SyncManualResult.RECOVERY_REQUIRED) }
        catch (_: SyncJournalDeferred) { SyncManualReport(SyncManualResult.RECOVERY_REQUIRED) }
        catch (_: SyncJournalLimit) { SyncManualReport(SyncManualResult.RECOVERY_REQUIRED) }
        catch (_: SyncDeviceInactive) { SyncManualReport(SyncManualResult.DEVICE_INACTIVE) }
        catch (_: SyncDeviceRegistryBlocked) { SyncManualReport(SyncManualResult.RECOVERY_REQUIRED) }
        catch (_: SyncAuthorityBlocked) { SyncManualReport(SyncManualResult.RECOVERY_REQUIRED) }
    }
}
