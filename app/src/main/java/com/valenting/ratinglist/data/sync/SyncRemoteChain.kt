package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.images.ImageBlobStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

/** Complete chain observation plus a SINGLE draft containing missing originals
 * from all epochs. Only the checked repository apply may install the files.
 * The caller owns the draft and must discard it even if apply is refused. */
internal data class SyncRemoteChainReceive(val observation: SyncChainObservation, val draftId: String,
    val stagedHashes: Set<String>)

/** Exact read-back evidence, NOT permission to acknowledge a local receipt or
 * apply remote content. The observed graph can still contain conflicts. */
internal data class SyncChainPublication(val observation: SyncChainObservation, val scope: SyncScope,
    val verifiedLocalIds: Set<String>)

internal data class SyncChainCheckpointPublication(val observation: SyncChainObservation, val link: SyncEpochLink)

/** Historical upload evidence only. These IDs are remotely present, NOT
 * necessarily incorporated into the active profile. */
internal data class SyncChainPredecessorPublication(val observation: SyncChainObservation, val scope: SyncScope,
    val verifiedLocalIds: Set<String>)

internal data class SyncChainRecoveryPublication(val observation: SyncChainObservation, val proof: SyncRecoveryProof)

internal data class SyncStaleAcceptancePublication(val observation: SyncChainObservation, val proof: SyncStaleAcceptance)

/** A verified immutable proposal transfer, never an apply observation or
 * a receipt for any of the submitted old commits. */
internal data class SyncStalePackagePublication(val target: SyncRemoteTarget, val packageId: String)
internal data class SyncStalePackageReceive(val target: SyncRemoteTarget, val proposal: SyncStaleRecoveryPackage,
    val draftId: String, val stagedHashes: Set<String>)

/** Chain-aware immutable transport. Do not mix independent paginated listings
 * into one proof chain: replay a single captured metadata inventory, verify
 * actual immutable bytes and compare relevant metadata against a fresh listing
 * before returning. Even matching listings are not a transactional cloud
 * snapshot or a global lock. No enrollment, deletion or local apply is
 * authorized here. Publishing is restricted to the verified active graph
 * and a fully covered checkpoint; never create a new origin implicitly. */
internal class SyncRemoteChain private constructor(private val files: CloudFiles, val origin: SyncRemoteTarget,
    private val known: SyncChainManifest?, private val authorizedAccountId: suspend () -> String) {
    companion object {
        private const val MAX_FILES = 200_000
        suspend fun open(origin: SyncRemoteTarget, actualNamespace: String, files: CloudFiles,
            known: SyncChainManifest? = null, authorizedAccountId: suspend () -> String): SyncRemoteChain {
            require(origin.namespace == actualNamespace && authorizedAccountId() == origin.accountId) { "Wrong chain account or variant" }
            require(known == null || known.origin == origin.scope) { "Wrong known chain origin" }
            return SyncRemoteChain(files, origin, known, authorizedAccountId)
        }
    }

    private suspend fun checkAccount() {
        require(authorizedAccountId() == origin.accountId) { "Wrong chain account" }
    }

    private class ReadTracker(val journal: SyncJournal, val ticket: SyncChainReadTicket) {
        suspend fun remember(listed: List<CloudFile>) = journal.noteChainInventory(ticket, listed.map { it.name })
        suspend fun verify(observation: SyncChainObservation) = journal.verifyChainRead(ticket, observation)
    }

    private suspend fun inventory(tracker: ReadTracker? = null): List<CloudFile> {
        val listed = files.list()
        if (tracker != null) {
            checkAccount()
            // Once received from the authorized account, retain the names
            // even if the caller cancels or the subsequent replay fails.
            withContext(NonCancellable) { tracker.remember(listed) }
        }
        require(listed.size <= MAX_FILES && listed.map { it.id }.distinct().size == listed.size) { "Inconsistent chain listing" }
        return frozen(listed.map { it.copy(properties = it.properties.toMap()) })
    }

    /** Actual reads still go through CloudFiles; only the metadata listing is
     * frozen, and no new files may be accessed through this read-only adapter. */
    private class Captured(private val remote: CloudFiles, val entries: List<CloudFile>) : CloudFiles {
        private val ids = entries.map { it.id }.toSet()
        override suspend fun list() = entries
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
            require(id in ids)
            return remote.read(id, read)
        }
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile =
            error("Read-only synchronization observation")
        override suspend fun delete(id: String): Unit = error("Read-only synchronization observation")
    }

    private suspend fun archive(captured: Captured, scope: SyncScope): SyncRemoteArchive =
        SyncRemoteArchive.open(origin.copy(scope = scope), origin.namespace, captured, authorizedAccountId)

    private fun knownIndex(scope: SyncScope): Int = known?.scopes?.indexOf(scope) ?: -1
    private fun knownIds(scope: SyncScope): Set<String> = known?.ids?.getOrNull(knownIndex(scope)).orEmpty()
    private fun knownLink(scope: SyncScope): SyncEpochLink? = known?.links?.getOrNull(knownIndex(scope))
    private fun knownProofs(scope: SyncScope): Set<String> =
        known?.proofs?.getOrNull(knownIndex(scope)).orEmpty().map { it.id }.toSet()

    /** The pending variant is private and is never an apply observation.
     * Only the final edge can have an incomplete recovery. Earlier pending
     * or competing evidence blocks every operation. */
    private data class Replay(val chain: SyncEpochChain, val pending: SyncRecoveryPreparation.Candidate? = null,
        val pendingStale: SyncStaleAcceptancePlan? = null)

    private suspend fun replayForRecovery(captured: Captured, allowPending: Boolean, allowStalePending: Boolean = false): Replay {
        val acceptances = SyncRemoteStaleAcceptance(captured, origin).read(captured.entries, known?.staleAcceptances.orEmpty())
        require(!allowPending || acceptances.isEmpty()) { "Stale acceptance requires its own recovery protocol" }
        val initial = archive(captured, origin.scope).inspectChainCommits(knownIds(origin.scope))
        // Missing root must not be interpreted as a fresh empty shared profile.
        require(initial.isNotEmpty()) { "Missing chain origin" }
        var chain = SyncEpochChain.verify(origin.scope, initial, emptyList())
        var pending: SyncRecoveryPreparation.Candidate? = null
        var pendingStale: SyncStaleAcceptancePlan? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val scope = chain.activeScope
            val target = origin.copy(scope = scope)
            val epochs = SyncRemoteEpochs.open(target, origin.namespace, captured, authorizedAccountId)
            val links = epochs.links(setOfNotNull(knownLink(scope)?.id))
            if (links.isEmpty()) {
                val proofPrefix = "${target.prefix}${scope.profileId}-${scope.epochId}-recovery-"
                require(captured.entries.none { it.name.startsWith(proofPrefix) }) { "Recovery proof without checkpoint" }
                break
            }
            require(pending == null && pendingStale == null && links.size == 1 && chain.ledgers.size < SyncEpochChain.MAX_LINKS) {
                "Incomplete, competing or excessive checkpoint links"
            }
            val link = links.single()
            val next = archive(captured, link.successor).inspectChainCommits(knownIds(link.successor) + link.successorRootId)
            val recoveries = SyncRemoteRecoveries.open(target, link, origin.namespace, captured, authorizedAccountId)
            val proofs = recoveries.proofs(knownProofs(scope))
            // The ordinary reader cannot accept a pending result. The
            // recovery-only reader can verify a completed prefix plus ONE
            // exact pending proposal, without granting coverage for it.
            val relevant = acceptances.filter { receipt -> next.any { it.id == receipt.baseHeadId || it.id == receipt.resultId } }
            if (relevant.isNotEmpty()) {
                // Reconstruct successive exact pre-acceptance bases by real
                // ancestry. A pending result is allowed only at the tail.
                // Two competing markers at the same causal position fail.
                val graph = requireNotNull(SyncGraph.build(next.associateBy { it.id }))
                val ids = next.map { it.id }.toSet()
                require(relevant.all { it.baseHeadId in ids } && relevant.map { it.resultId }.distinct().size == relevant.size)
                fun earlier(receipt: SyncStaleAcceptance) = relevant.filter { other ->
                    other.resultId in ids && graph.isAncestor(other.resultId, receipt.baseHeadId)
                }.toSet()
                val ordered = relevant.sortedBy { earlier(it).size }
                val mailbox = SyncRemoteStalePackages(captured, origin)
                val listed = mailbox.inventory(captured.entries, ordered.map { it.packageId }.toSet())
                var verified: SyncEpochChain? = null
                for ((i, acceptance) in ordered.withIndex()) {
                    require(earlier(acceptance) == ordered.take(i).toSet()) { "Competing stale recovery acceptance markers" }
                    val baseHistory = graph.commits.filter { graph.isAncestor(it.id, acceptance.baseHeadId) }
                    val base = verified?.withActiveHistory(baseHistory) ?: chain.advance(SyncEpochChainStep(links, baseHistory, proofs))
                    val packet = mailbox.verified(acceptance.packageId, listed, base)
                    val plan = SyncStaleAcceptancePlan.prepare(origin, base, packet.encode())
                    require(plan.proof == acceptance) { "Wrong stale acceptance result proof" }
                    if (acceptance.resultId in ids) {
                        val resultHistory = graph.commits.filter { graph.isAncestor(it.id, acceptance.resultId) }
                        verified = base.completeStale(plan, resultHistory)
                    } else {
                        require(allowStalePending && i == ordered.lastIndex && acceptance !in known?.staleAcceptances.orEmpty()) {
                            "Missing stale recovery result"
                        }
                        base.completeStale(plan, next + plan.commit)
                        verified = base
                        pendingStale = plan
                    }
                }
                chain = requireNotNull(verified).withActiveHistory(next)
            } else if (allowPending) {
                val transition = SyncEpochTransition.verifyFollowing(chain, link, next)
                when (val status = SyncRecoveryLedger.verify(transition, proofs, knownProofs(scope), knownProofs(scope))) {
                    is SyncRecoveryStatus.Competing -> error("Competing recovery proposals")
                    is SyncRecoveryStatus.Pending -> {
                        pending = status.proposal
                        chain = chain.advance(SyncEpochChainStep(links, next, status.ledger.proofs))
                    }
                    is SyncRecoveryStatus.Complete -> chain = chain.advance(SyncEpochChainStep(links, next, proofs))
                }
            } else chain = chain.advance(SyncEpochChainStep(links, next, proofs))
        }
        require((chain.staleAcceptances.map { it.proof } + listOfNotNull(pendingStale?.proof)).toSet() == acceptances.toSet()) { "Missing stale recovery result" }
        known?.let { SyncChainManifest.from(chain).requireExtends(it) }
        return Replay(chain, pending, pendingStale)
    }

    private suspend fun replay(captured: Captured): SyncEpochChain = replayForRecovery(captured, false).chain

    private suspend fun requireUnchanged(captured: Captured, chain: SyncEpochChain, tracker: ReadTracker? = null,
        includeStaleMailbox: Boolean = false, extraImages: Set<String> = emptySet(), includeHistoryArchives: Boolean = false) {
        // Include all records for this profile, including orphan proposals;
        // unrelated profiles and backups cannot make this observation stale.
        val profilePrefix = "${origin.prefix}${origin.scope.profileId}-"
        val imageNames = (chain.requiredImageHashes + extraImages).map(origin::imageName).toSet()
        val acceptedPackageNames = chain.staleAcceptances.map { origin.staleProposalName(it.packet.id) }.toSet()
        fun relevant(entries: List<CloudFile>) = entries.filter {
            it.name.startsWith(profilePrefix) || it.name in imageNames || it.name in acceptedPackageNames ||
                (includeStaleMailbox && it.name.startsWith(origin.staleProposalPrefix)) ||
                (includeHistoryArchives && it.name.startsWith(origin.historyArchivePrefix))
        }.associateBy { it.id }
        require(relevant(captured.entries) == relevant(inventory(tracker))) { "Chain listing changed during observation" }
        checkAccount()
    }

    suspend fun observe(): SyncChainObservation = observe(null)

    /** The future runtime must use the tracked read before application,
     * even after a successful publication. An earlier untracked receipt
     * cannot bypass a tracked attempt which failed or saw new evidence. */
    suspend fun observeDurably(journal: SyncJournal, expected: SyncEnrollmentRow): SyncChainObservation =
        observe(ReadTracker(journal, journal.beginChainRead(expected, origin)))

    private suspend fun observe(tracker: ReadTracker?): SyncChainObservation = withContext(Dispatchers.IO) {
        checkAccount()
        val captured = Captured(files, inventory(tracker))
        val chain = replay(captured)
        archive(captured, origin.scope).verifyChainImages(chain)
        requireUnchanged(captured, chain, tracker)
        val observation = SyncChainObservation(origin, chain)
        if (tracker == null) observation else tracker.verify(observation)
    }

    /** For future runtime publication/recovery operations, retain evidence
     * from *all* nested archive listings and successful create responses.
     * Results of this scope are not apply observations: obtain a fresh
     * receiveDurably/observeDurably afterwards. The wrapper is unusable once
     * the scope exits and never permits a delete. */
    suspend fun <T> exchangeDurably(journal: SyncJournal, expected: SyncEnrollmentRow,
        operation: suspend (SyncRemoteChain) -> T): T {
        val tracker = ReadTracker(journal, journal.beginChainRead(expected, origin))
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val trackedFiles = object : CloudFiles {
            private fun requireOpen() { check(open.get()) { "Closed synchronization exchange" } }
            override suspend fun list(): List<CloudFile> {
                requireOpen()
                checkAccount()
                val listed = files.list()
                checkAccount()
                withContext(NonCancellable) { tracker.remember(listed) }
                return listed
            }
            override suspend fun <R> read(id: String, read: (InputStream) -> R): R {
                requireOpen()
                return files.read(id, read)
            }
            override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
                requireOpen()
                checkAccount()
                val result = files.create(name, file, properties)
                checkAccount()
                withContext(NonCancellable) { tracker.remember(listOf(result)) }
                return result
            }
            override suspend fun delete(id: String): Unit = error("Synchronization exchange never deletes")
        }
        try {
            checkAccount()
            return operation(SyncRemoteChain(trackedFiles, origin, known, authorizedAccountId))
        } finally { open.set(false) }
    }

    /** Every write remains append-only and account-bound. There is no
     * distributed lock, and the final full observation must still succeed. */
    private val appendOnly = object : CloudFiles {
        override suspend fun list() = files.list()
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T = files.read(id, read)
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            checkAccount()
            return files.create(name, file, properties)
        }
        override suspend fun delete(id: String): Unit = error("Synchronization publication never deletes")
    }

    private suspend fun writer(scope: SyncScope) =
        SyncRemoteArchive.open(origin.copy(scope = scope), origin.namespace, appendOnly, authorizedAccountId)

    private suspend fun current(): Pair<Captured, SyncEpochChain> {
        checkAccount()
        val captured = Captured(files, inventory())
        val chain = replay(captured)
        archive(captured, origin.scope).verifyChainImages(chain)
        requireUnchanged(captured, chain)
        return captured to chain
    }

    private fun requireCompleteCoverage(chain: SyncEpochChain) {
        require(chain.ledgers.all { it.uncoveredOldIds.isEmpty() }) { "Older changes require recovery before publication" }
    }

    /** Only the explicit first-device workflow may publish an origin root.
     * A nonempty reserved profile namespace is NEVER treated as a fresh
     * profile; retry must find the same root in a verified complete chain. */
    suspend fun publishInitial(root: SyncCommit, mayCreate: Boolean, scratch: File,
        original: (String) -> File) = withContext(Dispatchers.IO) {
        require(root.scope == origin.scope && root.kind == SyncCommitKind.ROOT && known == null)
        checkAccount()
        val captured = Captured(files, inventory())
        val profilePrefix = "${origin.prefix}${origin.scope.profileId}-"
        if (captured.entries.any { it.name.startsWith(profilePrefix) }) {
            val chain = replay(captured)
            require(chain.histories.first().any { it == root }) { "Different shared profile origin" }
            archive(captured, origin.scope).verifyChainImages(chain)
            requireUnchanged(captured, chain)
        } else {
            require(mayCreate) { "Missing previously observed shared history" }
            val candidate = SyncEpochChain.verify(origin.scope, listOf(root), emptyList())
            requireUnchanged(captured, candidate)
            writer(origin.scope).publish(listOf(root), emptySet(), scratch, original)
            val final = current().second
            require(final.histories.first().any { it == root }) { "Missing published origin" }
        }
        Unit
    }

    /** Publish the exact captured local active history, not a new edit or a
     * new origin. Validate the union against the complete known chain before
     * the first write. New RECOVERY commits require their separate proof
     * protocol and cannot enter through this ordinary publication path. */
    suspend fun publishActive(scope: SyncScope, local: Collection<SyncCommit>, verifiedIds: Set<String>,
        scratch: File, original: (String) -> File): SyncChainPublication =
        publishActive(scope, local, verifiedIds, scratch, null, original)

    suspend fun publishActive(scope: SyncScope, local: Collection<SyncCommit>, verifiedIds: Set<String>,
        scratch: File, expectedAuthorityHistory: String?, original: (String) -> File): SyncChainPublication = withContext(Dispatchers.IO) {
        val (captured, before) = current()
        if (expectedAuthorityHistory != null && syncManifestHash(before) != expectedAuthorityHistory) throw SyncAuthorityBlocked()
        require(before.activeScope == scope) { "Local epoch is no longer active" }
        requireCompleteCoverage(before)
        require(local.isNotEmpty() && SyncHistory.plan(scope, local, verifiedIds) !is SyncPlan.Blocked)
        val remote = before.activeHistory.associateBy { it.id }
        require(remote.keys.containsAll(verifiedIds)) { "Missing verified local history" }
        require(local.all { commit -> remote[commit.id]?.let { it == commit } ?:
            (commit.kind != SyncCommitKind.ROOT && commit.kind != SyncCommitKind.RECOVERY) }) {
            "Unverified root, recovery, or inconsistent commit"
        }
        val proposed = before.withActiveHistory(before.activeHistory + local)
        archive(captured, origin.scope).preflightChainPublication(before, proposed, original)
        requireUnchanged(captured, proposed)
        val published = writer(scope).publish(local, remote.keys, scratch, original)
        val final = current().second
        final.requireExtends(before)
        require(final.activeScope == scope) { "Epoch changed during publication; recovery required" }
        requireCompleteCoverage(final)
        val observed = final.activeHistory.associateBy { it.id }
        require((published.commits + local).all { observed[it.id] == it }) { "Missing published history" }
        SyncChainPublication(SyncChainObservation(origin, final), scope, published.verifiedLocalIds)
    }

    /** Publish a fully covered active checkpoint. The successor root is
     * verified before the link is written. A retry of an already visible
     * identical link returns the original transition, not another epoch.
     * A competing link, extra orphan history or late write fails closed.
     * Races after the last listing remain possible; no file is overwritten. */
    suspend fun publishCheckpoint(scope: SyncScope, local: Collection<SyncCommit>, appliedId: String,
        verifiedIds: Set<String>, hasDeferredLocal: Boolean, scratch: File,
        original: (String) -> File): SyncChainCheckpointPublication = withContext(Dispatchers.IO) {
        require(!hasDeferredLocal && local.isNotEmpty() && local.map { it.id }.toSet() == verifiedIds)
        val plan = SyncHistory.plan(scope, local, verifiedIds) as? SyncPlan.Ready
        require(plan != null && !plan.newCommit && plan.commit.id == appliedId) { "Local checkpoint not eligible" }
        val link = SyncEpochLink.from(plan.commit)
        fun alreadyPublished(chain: SyncEpochChain): SyncChainCheckpointPublication? {
            val existing = chain.ledgers.firstOrNull { it.transition.link.source == scope } ?: return null
            require(existing.transition.link == link && existing.transition.coveredIds == verifiedIds) { "Different checkpoint already observed" }
            val old = existing.transition.oldHistory.associateBy { it.id }
            require(local.all { old[it.id] == it }) { "Missing local checkpoint ancestry" }
            return SyncChainCheckpointPublication(SyncChainObservation(origin, chain), link)
        }
        val (captured, before) = current()
        alreadyPublished(before)?.let { return@withContext it }
        require(before.activeScope == scope && before.activeHistory.toSet() == local.toSet()) { "Checkpoint source changed" }
        requireCompleteCoverage(before)
        val checkpoint = requireNotNull(before.checkpoint(appliedId, verifiedIds, hasDeferredLocal)) { "Chain checkpoint not eligible" }
        require(checkpoint.successorRoot.id == link.successorRootId)
        val proposed = before.advance(SyncEpochChainStep(listOf(link), listOf(checkpoint.successorRoot)))
        SyncChainManifest.from(proposed).encode()
        val successor = archive(captured, link.successor)
        val orphan = successor.inspectChainCommits(emptySet())
        require(orphan.isEmpty() || orphan == listOf(checkpoint.successorRoot)) { "Unexpected orphan successor history" }
        val successorPrefix = "${origin.prefix}${scope.profileId}-${link.successor.epochId}-"
        require(captured.entries.none { it.name.startsWith(successorPrefix) && !it.name.startsWith(origin.copy(scope = link.successor).commitPrefix) }) {
            "Unexpected orphan successor markers"
        }
        archive(captured, origin.scope).preflightChainPublication(before, proposed, original)
        requireUnchanged(captured, proposed)
        val rootResult = writer(link.successor).publish(listOf(checkpoint.successorRoot), orphan.map { it.id }.toSet(), scratch, original)
        require(rootResult.commits == listOf(checkpoint.successorRoot) && link.successorRootId in rootResult.verifiedLocalIds) {
            "Successor changed before checkpoint"
        }
        val (latest, refreshed) = current()
        refreshed.requireExtends(before)
        alreadyPublished(refreshed)?.let { return@withContext it }
        require(refreshed.activeScope == scope && refreshed.activeHistory == before.activeHistory) { "Source changed before checkpoint" }
        // Previous histories/proofs may have gained evidence while the root
        // was uploaded. Do not attach the root to a changed prefix.
        require(SyncChainManifest.from(refreshed) == SyncChainManifest.from(before)) {
            "Earlier chain changed before checkpoint"
        }
        require(archive(latest, link.successor).inspectChainCommits(setOf(link.successorRootId)) == listOf(checkpoint.successorRoot))
        require(latest.entries.none { it.name.startsWith(successorPrefix) && !it.name.startsWith(origin.copy(scope = link.successor).commitPrefix) })
        requireUnchanged(latest, proposed)
        SyncRemoteEpochs.open(origin.copy(scope = scope), origin.namespace, appendOnly, authorizedAccountId).writePreparedLink(link, scratch)
        val final = current().second
        final.requireExtends(proposed)
        requireNotNull(alreadyPublished(final)) { "Checkpoint link not observed" }
    }

    /** An old device can submit its exact captured ordinary commits to the
     * immediately preceding epoch. This is not a handoff or a claim that
     * those edits have been incorporated. Earlier-than-immediate history and
     * pending/competing recovery remain blocked. */
    suspend fun publishPredecessor(scope: SyncScope, local: Collection<SyncCommit>, verifiedIds: Set<String>,
        scratch: File, original: (String) -> File): SyncChainPredecessorPublication = withContext(Dispatchers.IO) {
        val (captured, before) = current()
        val ledger = requireNotNull(before.ledgers.lastOrNull()) { "No predecessor to recover" }
        require(ledger.transition.link.source == scope) { "Only immediate predecessor publication is supported" }
        require(local.isNotEmpty() && SyncHistory.plan(scope, local, verifiedIds) !is SyncPlan.Blocked)
        val remote = ledger.transition.oldHistory.associateBy { it.id }
        require(remote.keys.containsAll(verifiedIds)) { "Missing verified predecessor history" }
        require(local.all { commit -> remote[commit.id]?.let { it == commit } ?:
            (commit.kind != SyncCommitKind.ROOT && commit.kind != SyncCommitKind.RECOVERY) }) {
            "Unverified predecessor root, recovery, or inconsistent commit"
        }
        val proposed = before.withPredecessorHistory(ledger.transition.oldHistory + local)
        archive(captured, origin.scope).preflightChainPublication(before, proposed, original)
        requireUnchanged(captured, proposed)
        val published = writer(scope).publish(local, remote.keys, scratch, original)
        val final = current().second
        final.requireExtends(before)
        require(final.activeScope == before.activeScope && final.ledgers.last().transition.link == ledger.transition.link) {
            "Epoch changed during predecessor publication; recovery required"
        }
        val observed = final.ledgers.last().transition.oldHistory.associateBy { it.id }
        require((published.commits + local).all { observed[it.id] == it }) { "Missing published predecessor history" }
        SyncChainPredecessorPublication(SyncChainObservation(origin, final), scope, published.verifiedLocalIds)
    }

    /** Recovery may need a materialized automatic merge in either graph.
     * While old changes are uncovered, ordinary active publication remains
     * blocked. This narrow operation can publish only the exact deterministic
     * merge of the currently observed graph, not an arbitrary edit/resolution. */
    suspend fun publishRecoveryMerge(expected: SyncCommit, scratch: File,
        original: (String) -> File): SyncChainObservation = withContext(Dispatchers.IO) {
        require(expected.kind == SyncCommitKind.MERGE)
        val (captured, before) = current()
        val last = requireNotNull(before.ledgers.lastOrNull()) { "No predecessor to recover" }
        val old = expected.scope == last.transition.link.source
        require(old || expected.scope == before.activeScope) { "Wrong recovery merge epoch" }
        val graph = if (old) last.transition.oldHistory else before.activeHistory
        if (expected in graph) return@withContext SyncChainObservation(origin, before)
        require(last.uncoveredOldIds.isNotEmpty()) { "No uncovered history requires recovery" }
        val plan = SyncHistory.plan(expected.scope, graph) as? SyncPlan.Ready
        require(plan != null && plan.newCommit && plan.commit == expected) { "Recovery merge changed or requires review" }
        val proposed = if (old) before.withPredecessorHistory(graph + expected) else before.withActiveHistory(graph + expected)
        archive(captured, origin.scope).preflightChainPublication(before, proposed, original)
        requireUnchanged(captured, proposed)
        val published = writer(expected.scope).publish(graph + expected, graph.map { it.id }.toSet(), scratch, original)
        val final = current().second
        final.requireExtends(proposed)
        require(final.activeScope == before.activeScope && final.ledgers.last().transition.link == last.transition.link) {
            "Epoch changed during recovery merge"
        }
        val observed = if (old) final.ledgers.last().transition.oldHistory else final.activeHistory
        require(published.commits.all { it in observed }) { "Missing published recovery merge history" }
        SyncChainObservation(origin, final)
    }

    private suspend fun currentRecovery(): Pair<Captured, Replay> {
        checkAccount()
        val captured = Captured(files, inventory())
        val seen = replayForRecovery(captured, true)
        archive(captured, origin.scope).verifyChainImages(seen.chain)
        requireUnchanged(captured, seen.chain)
        return captured to seen
    }

    /** Read-only proposal (including an exact interrupted proposal). This
     * cannot return an apply observation for a pending marker. No coverage
     * is granted until its result is published and verified. */
    suspend fun prepareRecovery(): SyncRecoveryPreparation = withContext(Dispatchers.IO) {
        val (_, seen) = currentRecovery()
        val result = seen.pending ?: seen.chain.ledgers.lastOrNull()?.prepare()
            ?: SyncRecoveryPreparation.NothingToRecover
        if (result is SyncRecoveryPreparation.Candidate) {
            // Validate aggregate bounds and every earlier proof before
            // reporting a usable proposal, including on an interrupted retry.
            try { seen.chain.withRecovery(result) }
            catch (_: IllegalArgumentException) { return@withContext SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.INVALID_RESULT) }
        }
        result
    }

    private suspend fun preflightRecovery(captured: Captured, seen: Replay,
        candidate: SyncRecoveryPreparation.Candidate, proposed: SyncEpochChain, original: (String) -> File) {
        val link = seen.chain.ledgers.last().transition.link
        val writes = if (seen.pending == null) 2 else 1
        require(captured.entries.size <= MAX_FILES - writes) { "Remote chain file limit" }
        if (seen.pending == null) {
            val markerPrefix = "${origin.prefix}${link.source.profileId}-${link.source.epochId}-recovery-"
            require(captured.entries.count { it.name.startsWith(markerPrefix) } < SyncRecoveryProof.MAX_OBSERVATIONS) {
                "Remote recovery observation limit"
            }
        }
        archive(captured, candidate.commit.scope).preflightRecoveryResult(candidate.commit, seen.chain.activeHistory)
        archive(captured, origin.scope).preflightChainPublication(seen.chain, proposed, original)
        requireUnchanged(captured, proposed)
    }

    /** Append the marker first, then its exact verified RECOVERY commit.
     * An already completed proposal can be retried without another write.
     * A pending marker may finish its historical result after more edits
     * arrive; those edits remain independent, never replaced by the retry.
     * The final result is full read-back evidence, not a local apply receipt. */
    suspend fun publishRecovery(expected: SyncRecoveryPreparation.Candidate, scratch: File,
        original: (String) -> File): SyncChainRecoveryPublication = withContext(Dispatchers.IO) {
        require(expected.commit.kind == SyncCommitKind.RECOVERY && expected.commit.id == expected.proof.resultId)
        fun ledger(seen: Replay): SyncRecoveryLedger {
            val last = requireNotNull(seen.chain.ledgers.lastOrNull()) { "No predecessor to recover" }
            require(last.transition.link.id == expected.proof.linkId && seen.chain.activeScope == expected.commit.scope) {
                "Recovery epoch changed"
            }
            return last
        }
        fun completed(seen: Replay): SyncChainRecoveryPublication? {
            val last = ledger(seen)
            if (expected.proof !in last.proofs) return null
            require(seen.pending == null && seen.chain.activeHistory.any { it == expected.commit }) {
                "Recovery evidence is incomplete"
            }
            return SyncChainRecoveryPublication(SyncChainObservation(origin, seen.chain), expected.proof)
        }
        val (captured, before) = currentRecovery()
        completed(before)?.let { return@withContext it }
        val last = ledger(before)
        require((before.pending ?: last.prepare()) == expected) { "Recovery proposal changed" }
        val proposed = before.chain.withRecovery(expected)
        preflightRecovery(captured, before, expected, proposed, original)
        if (before.pending == null) {
            val link = last.transition.link
            SyncRemoteRecoveries.open(origin.copy(scope = link.source), link, origin.namespace, appendOnly,
                authorizedAccountId).writePreparedProof(expected.proof, scratch)
        }
        val (latest, refreshed) = currentRecovery()
        refreshed.chain.requireExtends(before.chain)
        completed(refreshed)?.let { return@withContext it }
        ledger(refreshed)
        require(refreshed.pending == expected) { "Missing or competing prepared recovery" }
        val refreshedProposal = refreshed.chain.withRecovery(expected)
        preflightRecovery(latest, refreshed, expected, refreshedProposal, original)
        val local = refreshed.chain.activeHistory + expected.commit
        val publication = writer(expected.commit.scope).publish(local,
            refreshed.chain.activeHistory.map { it.id }.toSet(), scratch, original)
        require(expected.commit.id in publication.verifiedLocalIds)
        val final = current().second
        final.requireExtends(refreshedProposal)
        require(final.activeScope == expected.commit.scope &&
            publication.commits.all { commit -> final.activeHistory.any { it == commit } }) { "Recovery epoch or published history changed" }
        requireNotNull(completed(Replay(final))) { "Recovered result not observed" }
    }

    /** A private recovery-only observation. A pending marker is never a
     * completed chain or local apply receipt. Verify the packet's historical
     * originals as well as the actual observed active history. */
    private suspend fun currentStaleAcceptance(): Pair<Captured, Replay> {
        checkAccount()
        val captured = Captured(files, inventory())
        val seen = replayForRecovery(captured, false, allowStalePending = true)
        archive(captured, origin.scope).verifyChainImages(seen.chain)
        val pending = seen.pendingStale
        if (pending != null) archive(captured, origin.scope).prepareStaleImages(pending.base, pending.packet, 0,
            { error("Missing original of a pending stale recovery") }, false)
        requireUnchanged(captured, seen.chain, includeStaleMailbox = true,
            extraImages = pending?.requiredImages.orEmpty())
        return captured to seen
    }

    /** Resume only the exact remotely recorded unfinished proposal. This
     * read-only entry point also works after process death. It cannot prepare
     * a new acceptance or acknowledge any source edits. */
    suspend fun preparePendingStaleAcceptance(): SyncStaleAcceptancePlan? = withContext(Dispatchers.IO) {
        currentStaleAcceptance().second.pendingStale
    }

    private suspend fun preflightStaleAcceptance(captured: Captured, seen: Replay, plan: SyncStaleAcceptancePlan): SyncEpochChain {
        val proposed = plan.base.completeStale(plan, seen.chain.activeHistory + plan.commit)
        SyncChainManifest.from(proposed).encode() // bound durable receipt before writing
        val writes = if (seen.pendingStale == null) 2 else 1
        if (seen.pendingStale == null) require(captured.entries.count { it.name.startsWith(origin.staleAcceptancePrefix) } <
            SyncRemoteStaleAcceptance.MAX_OBSERVATIONS) { "Remote stale acceptance observation limit" }
        require(captured.entries.size <= MAX_FILES - writes) { "Remote chain file limit" }
        archive(captured, plan.commit.scope).preflightRecoveryResult(plan.commit, seen.chain.activeHistory)
        // The independently verified proposal must already be published with
        // every original. Do not repair missing remote packet data as part of
        // acceptance, or claim success based on a caller's cached bytes.
        archive(captured, origin.scope).preflightChainPublication(seen.chain, proposed) { error("Missing stale proposal original") }
        requireUnchanged(captured, proposed, includeStaleMailbox = true, extraImages = plan.requiredImages)
        return proposed
    }

    /** Publish one explicitly prepared compatible stale recovery. Marker
     * first, then its exact result. A pending marker may resume against its
     * historical base after unrelated ordinary branches arrive; those
     * branches remain independent. Completed retries perform no writes.
     * Future runtime must use the tracked exchange and a fresh checked
     * receive before applying, never a publication result as authority. */
    suspend fun publishStaleAcceptance(expected: SyncStaleAcceptancePlan, scratch: File): SyncStaleAcceptancePublication =
        withContext(Dispatchers.IO) {
            require(expected.target == origin)
            fun completed(seen: Replay): SyncStaleAcceptancePublication? {
                val accepted = seen.chain.staleAcceptances.firstOrNull { it.proof == expected.proof } ?: return null
                require(accepted.commit == expected.commit && seen.pendingStale == null) {
                    "Incomplete stale acceptance observation"
                }
                return SyncStaleAcceptancePublication(SyncChainObservation(origin, seen.chain), accepted.proof)
            }
            val (captured, before) = currentStaleAcceptance()
            completed(before)?.let { return@withContext it }
            val pending = before.pendingStale
            val plan = if (pending != null) pending else {
                val mailbox = SyncRemoteStalePackages(captured, origin)
                val packet = mailbox.verified(expected.packet.id,
                    mailbox.inventory(captured.entries, setOf(expected.packet.id)), before.chain)
                SyncStaleAcceptancePlan.prepare(origin, before.chain, packet.encode())
            }
            require(plan.proof == expected.proof && plan.commit == expected.commit) { "Stale acceptance proposal changed" }
            preflightStaleAcceptance(captured, before, plan)
            if (pending == null) SyncRemoteStaleAcceptance(appendOnly, origin).create(plan.proof, scratch)

            val (latest, refreshed) = currentStaleAcceptance()
            refreshed.chain.requireExtends(before.chain)
            completed(refreshed)?.let { return@withContext it }
            val exact = requireNotNull(refreshed.pendingStale) { "Missing prepared stale acceptance" }
            require(exact.proof == plan.proof && exact.commit == plan.commit) { "Competing prepared stale acceptance" }
            val proposed = preflightStaleAcceptance(latest, refreshed, exact)
            val publication = writer(exact.commit.scope).publish(refreshed.chain.activeHistory + exact.commit,
                refreshed.chain.activeHistory.map { it.id }.toSet(), scratch) { error("Missing prepared original") }
            require(exact.commit.id in publication.verifiedLocalIds)
            val final = current().second
            final.requireExtends(proposed)
            require(final.activeScope == exact.commit.scope && publication.commits.all { it in final.activeHistory }) {
                "Missing published stale acceptance history"
            }
            requireNotNull(completed(Replay(final))) { "Recovered result not observed" }
        }

    /** Discover immutable proposal IDs, not coverage. Older proposals stay
     * visible even after the chain changes. Exact proposal verification is
     * separate and may reject an obsolete proposal. Known IDs are optional
     * caller-held evidence, not a durable mailbox receipt. */
    /** Metadata-only discovery. Does not verify bytes, prove that all
     * archives were listed, or authorize forgetting ordinary records. */
    suspend fun listRetirementArchives(requiredIds: Set<String> = emptySet()): Set<String> = withContext(Dispatchers.IO) {
        checkAccount()
        val captured = Captured(files, inventory())
        val catalog = SyncRemoteRetirementArchives(captured, origin)
        val listed = catalog.inventory(captured.entries, requiredIds)
        requireStableArchiveListing(captured, emptySet())
        listed.ids
    }

    private suspend fun requireStableArchiveListing(captured: Captured, images: Set<String>) {
        val names = images.map(origin::imageName).toSet()
        fun relevant(entries: List<CloudFile>) = entries.filter {
            it.name.startsWith(origin.historyArchivePrefix) || it.name in names
        }.associateBy { it.id }
        require(relevant(captured.entries) == relevant(inventory())) { "History archive listing changed" }
        checkAccount()
    }

    /** Independently verify an archival copy and all of its required remote
     * image originals, even if it is older than the current graph. This
     * deliberately DOES NOT authorize a local update or causal retirement. */
    suspend fun readRetirementArchive(id: String): SyncRetirementArchive = withContext(Dispatchers.IO) {
        checkAccount()
        val captured = Captured(files, inventory())
        val catalog = SyncRemoteRetirementArchives(captured, origin)
        val verified = catalog.verified(id, catalog.inventory(captured.entries, setOf(id)))
        archive(captured, origin.scope).verifyChainImages(verified.chain)
        requireStableArchiveListing(captured, verified.requiredImageHashes)
        verified
    }

    /** Create only an archival copy of the exact current complete history.
     * All original bytes must already verify. A concurrent change can leave
     * a valid older archive, never permission to prune or acknowledge work.
     * Future runtime must recheck the journal and use exchangeDurably. */
    suspend fun publishRetirementArchive(expected: SyncRetirementArchive, scratch: File): SyncRetirementArchive =
        withContext(Dispatchers.IO) {
            val (captured, before) = current()
            expected.requireExact(origin, before)
            val catalog = SyncRemoteRetirementArchives(captured, origin)
            val listed = catalog.inventory(captured.entries)
            listed.requireSpace(expected)
            var knownArchives = listed.ids
            if (expected.id in listed.ids) {
                catalog.verified(expected.id, listed).requireExact(origin, before)
            } else {
                // Recheck the catalog and exact current graph immediately
                // before creating. This is not a distributed reservation.
                val (fresh, freshChain) = current()
                expected.requireExact(origin, freshChain)
                val freshCatalog = SyncRemoteRetirementArchives(fresh, origin)
                val inventory = freshCatalog.inventory(fresh.entries, listed.ids)
                inventory.requireSpace(expected)
                knownArchives = inventory.ids
                if (expected.id in inventory.ids) freshCatalog.verified(expected.id, inventory).requireExact(origin, freshChain)
                else SyncRemoteRetirementArchives(appendOnly, origin).create(expected, scratch)
            }
            val (after, afterChain) = current()
            expected.requireExact(origin, afterChain)
            val afterCatalog = SyncRemoteRetirementArchives(after, origin)
            val verified = afterCatalog.verified(expected.id, afterCatalog.inventory(after.entries, knownArchives + expected.id))
            verified.requireExact(origin, afterChain)
            requireUnchanged(after, afterChain, includeHistoryArchives = true)
            verified
        }

    suspend fun listStalePackages(requiredIds: Set<String> = emptySet()): Set<String> = withContext(Dispatchers.IO) {
        val (captured, chain) = current()
        val mailbox = SyncRemoteStalePackages(captured, origin)
        val listed = mailbox.inventory(captured.entries, requiredIds)
        requireUnchanged(captured, chain, includeStaleMailbox = true)
        listed.ids
    }

    /** Upload only a pre-reviewed immutable proposal, not a commit. The
     * source must recheck its exact journal before capture/exchange. Local
     * saves during transfer remain pending; this result acknowledges none
     * of them. A changed chain refuses success even if bytes were uploaded. */
    suspend fun publishStalePackage(expected: SyncStaleRecoveryPackage, scratch: File,
        original: (String) -> File): SyncStalePackagePublication = withContext(Dispatchers.IO) {
        val (captured, chain) = current()
        val packet = SyncStaleRecoveryPackage.verify(expected.encode(), origin, chain)
        require(packet.id == expected.id)
        val mailbox = SyncRemoteStalePackages(captured, origin)
        val listed = mailbox.inventory(captured.entries)
        listed.requireSpace(packet)
        val alreadyPresent = packet.id in listed.ids
        if (alreadyPresent) require(mailbox.verified(packet.id, listed, chain).id == packet.id)
        // Preflight every required original, even the ones absent from the
        // merged result. A missing original of an existing packet is damage,
        // not permission to pretend publication already succeeded.
        val source = if (alreadyPresent) { _: String -> error("Missing original of a published stale proposal") } else original
        archive(captured, origin.scope).prepareStaleImages(chain, packet, if (alreadyPresent) 0 else 1, source, false)
        requireUnchanged(captured, chain, includeStaleMailbox = true, extraImages = packet.requiredImageHashes)
        if (!alreadyPresent) {
            writer(origin.scope).prepareStaleImages(chain, packet, 1, original, true)
            // Revalidate the exact graph and physical limits after image
            // upload. Races may leave safe orphan originals, never coverage.
            val (latest, refreshed) = current()
            val refreshedPacket = SyncStaleRecoveryPackage.verify(packet.encode(), origin, refreshed)
            val refreshedMailbox = SyncRemoteStalePackages(latest, origin)
            val inventory = refreshedMailbox.inventory(latest.entries, listed.ids)
            inventory.requireSpace(refreshedPacket)
            val nowPresent = packet.id in inventory.ids
            if (nowPresent) refreshedMailbox.verified(packet.id, inventory, refreshed)
            archive(latest, origin.scope).prepareStaleImages(refreshed, refreshedPacket, if (nowPresent) 0 else 1,
                { error("Missing prepared original") }, false)
            requireUnchanged(latest, refreshed, includeStaleMailbox = true, extraImages = packet.requiredImageHashes)
            if (!nowPresent) SyncRemoteStalePackages(appendOnly, origin).create(refreshedPacket, scratch)
        }
        val (final, finalChain) = current()
        val finalMailbox = SyncRemoteStalePackages(final, origin)
        val finalInventory = finalMailbox.inventory(final.entries, listed.ids + packet.id)
        val readBack = finalMailbox.verified(packet.id, finalInventory, finalChain)
        require(readBack.encode().contentEquals(packet.encode()))
        archive(final, origin.scope).prepareStaleImages(finalChain, readBack, 0, { error("Missing proposal original") }, false)
        requireUnchanged(final, finalChain, includeStaleMailbox = true, extraImages = readBack.requiredImageHashes)
        SyncStalePackagePublication(origin, packet.id)
    }

    /** Verify a particular proposal against the current complete chain and
     * stage missing images in an isolated draft. No local journal or live
     * image installation occurs. The caller must discard the returned draft. */
    suspend fun receiveStalePackage(id: String, store: ImageBlobStore): SyncStalePackageReceive {
        val draft = UUID.randomUUID().toString()
        try {
            return withContext(Dispatchers.IO) {
                val (captured, chain) = current()
                val mailbox = SyncRemoteStalePackages(captured, origin)
                val packet = mailbox.verified(id, mailbox.inventory(captured.entries, setOf(id)), chain)
                val staged = archive(captured, origin.scope).stageStaleImages(chain, packet, store, draft)
                requireUnchanged(captured, chain, includeStaleMailbox = true, extraImages = packet.requiredImageHashes)
                SyncStalePackageReceive(origin, packet, draft, staged)
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { store.discard(draft) }
            throw e
        }
    }

    /** Explicit join discovery. A null result is only a double-checked empty
     * reserved profile namespace, not proof of global absence. Competing
     * starts are still checked by publishInitial and the first tracked read.
     * The repository may enroll an empty device or an exactly matching profile. */
    suspend fun receiveForJoin(store: ImageBlobStore): SyncRemoteChainReceive? = withContext(Dispatchers.IO) {
        require(known == null)
        checkAccount()
        val captured = Captured(files, inventory())
        val prefix = "${origin.prefix}${origin.scope.profileId}-"
        if (captured.entries.none { it.name.startsWith(prefix) }) {
            require(inventory().none { it.name.startsWith(prefix) }) { "Shared profile appeared during discovery" }
            checkAccount()
            return@withContext null
        }
        val chain = replay(captured)
        val fence = SyncChainReadFence.begin(origin.scope, UUID.randomUUID().toString())
            .remember(origin, captured.entries.map { it.name })
        fence.requireCovered(origin, chain, fence.readId)
        val draft = UUID.randomUUID().toString()
        try {
            val staged = archive(captured, origin.scope).stageChainImages(chain, store, draft)
            requireUnchanged(captured, chain)
            SyncRemoteChainReceive(SyncChainObservation(origin, chain), draft, staged)
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { store.discard(draft) }
            throw e
        }
    }

    suspend fun receive(store: ImageBlobStore): SyncRemoteChainReceive = receive(store, null)

    suspend fun receiveDurably(journal: SyncJournal, expected: SyncEnrollmentRow, store: ImageBlobStore): SyncRemoteChainReceive =
        receive(store, ReadTracker(journal, journal.beginChainRead(expected, origin)))

    private suspend fun receive(store: ImageBlobStore, tracker: ReadTracker?): SyncRemoteChainReceive {
        val draft = UUID.randomUUID().toString()
        try {
            return withContext(Dispatchers.IO) {
                checkAccount()
                val captured = Captured(files, inventory(tracker))
                val chain = replay(captured)
                // The tracked path also establishes the initial zero-link
                // manifest, before the first checkpoint exists.
                require(tracker != null || chain.ledgers.isNotEmpty()) { "No linked chain to receive" }
                val staged = archive(captured, origin.scope).stageChainImages(chain, store, draft)
                requireUnchanged(captured, chain, tracker)
                val observation = SyncChainObservation(origin, chain)
                SyncRemoteChainReceive(if (tracker == null) observation else tracker.verify(observation), draft, staged)
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { store.discard(draft) }
            throw e
        }
    }
}
