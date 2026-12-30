package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class SyncStaleRecoveryTest {
    private val fixture = syncCollection()
    private val scope = SyncScope(syncId(1), syncId(2))
    private val root = SyncCommit.create(scope, emptyList(), shared(fixture))
    private val title = fixture.fields.first().id
    private val notes = fixture.fields.last().id
    private fun edit(parent: SyncCommit, content: SyncContent) = SyncCommit.create(parent.scope, listOf(parent.id), content)
    private fun next(parent: SyncCommit) = SyncCommit.create(SyncEpochLink.from(parent).successor, emptyList(), parent.content)
    private fun step(parent: SyncCommit, history: List<SyncCommit>, proofs: List<SyncRecoveryProof> = emptyList()) =
        SyncEpochChainStep(listOf(SyncEpochLink.from(parent)), history, proofs)
    private fun chain(old: List<SyncCommit> = listOf(root), first: SyncCommit = old.last(),
        newest: (SyncCommit) -> List<SyncCommit> = { listOf(it) }): SyncEpochChain {
        val middle = next(first)
        return SyncEpochChain.verify(scope, old, listOf(step(first, listOf(middle)), step(middle, newest(next(middle)))))
    }
    private fun input(local: List<SyncCommit>, remote: SyncEpochChain, deferred: SyncContent? = null): Pair<SyncJournalSnapshot, SyncChainObservation> {
        val applied = local.last()
        val target = SyncRemoteTarget("account", "debug", scope)
        val row = SyncEnrollmentRow(accountId = target.accountId, namespace = target.namespace, profileId = scope.profileId,
            epochId = scope.epochId, replicaId = syncId(3), appliedCommitId = applied.id, appliedStateId = syncId(4),
            journalRevision = 1, protocolVersion = SyncCommit.VERSION)
        val fence = SyncChainReadFence.begin(scope, syncId(5)).let { initial ->
            initial.remember(target, remote.staleAcceptances.flatMap { listOf(target.staleAcceptanceName(it.proof.id), target.copy(scope = it.commit.scope).commitName(it.commit.id)) })
        }
        val observation = SyncChainObservation(target, remote, fence.readId)
        val tail = deferred?.let { SyncDeferredLocal(SyncDeferredLocalRow(epochId = scope.epochId, baseCommitId = applied.id,
            baseStateId = row.appliedStateId, liveStateId = syncId(6), liveContentHash = it.fingerprint), it) }
        val snapshot = SyncJournalSnapshot(row, local, local.drop(1).map { it.id }.toSet(), SyncHistory.plan(scope, local),
            deferredLocal = tail, chainReadFence = fence)
        return snapshot.copy(localChain = SyncLocalChain(snapshot.chainObservationRow(observation), null, emptyList())) to observation
    }
    private fun preview(local: List<SyncCommit>, remote: SyncEpochChain, deferred: SyncContent? = null): SyncStaleRecoveryReview {
        val (snapshot, observation) = input(local, remote, deferred)
        return snapshot.prepareStaleRecovery(observation)
    }
    @Test fun oldOfflineAndCurrentIndependentChangesProduceReviewOnlyPreview() {
        val late = edit(root, shared(fixture.text(notes, "Offline")))
        val remote = chain { listOf(it, edit(it, shared(fixture.text(title, "Online")))) }
        val review = preview(listOf(root, late), remote)
        assertEquals(SyncStaleReviewReason.COMPATIBLE_PREVIEW, review.reason)
        assertEquals(shared(fixture.text(notes, "Offline").text(title, "Online")), review.preview)
        assertEquals(setOf(late.id), review.uncoveredLocalIds)
        assertEquals(late.content, review.localLive)
        assertEquals(root, review.acknowledgedSource)
        assertEquals(remote.readyHead(), review.remoteHead)
    }
    @Test fun recoveredOldAnchorPreventsEarlierReversionFromReturning() {
        val acknowledged = edit(root, shared(fixture.text(notes, "Recovered")))
        val middle = next(root)
        val initial = SyncEpochChain.verify(scope, listOf(root, acknowledged), listOf(step(root, listOf(middle))))
        val recovered = initial.ledgers.single().prepare() as SyncRecoveryPreparation.Candidate
        val reverted = edit(recovered.commit, root.content)
        val newest = next(reverted)
        val remote = SyncEpochChain.verify(scope, listOf(root, acknowledged), listOf(
            step(root, listOf(middle, recovered.commit, reverted), listOf(recovered.proof)), step(reverted, listOf(newest))))
        val more = edit(acknowledged, shared(fixture.text(notes, "Recovered").rename("Late rename")))
        val review = preview(listOf(root, acknowledged, more), remote)
        assertEquals(acknowledged, review.acknowledgedSource)
        assertEquals(SyncStaleReviewReason.COMPATIBLE_PREVIEW, review.reason)
        assertEquals(shared(fixture.rename("Late rename")), review.preview)
        assertEquals(setOf(more.id), review.uncoveredLocalIds)
    }
    @Test fun conflictingValuesAndDeleteEditKeepExactAlternatives() {
        val late = edit(root, shared(fixture.text(notes, "Old phone")))
        for (remote in listOf(chain { listOf(it, edit(it, shared(fixture.text(notes, "New phone")))) },
            chain { listOf(it, edit(it, shared())) })) {
            val review = preview(listOf(root, late), remote)
            assertEquals(SyncStaleReviewReason.VALUE_CONFLICT, review.reason)
            assertNull(review.preview); assertTrue(review.conflicts.isNotEmpty())
            assertEquals(late.content, review.localLive)
            assertEquals(remote.readyHead(), review.remoteHead)
        }
    }
    @Test fun conflictWithinOlderSourceIsNotFlattenedIntoOneAlternative() {
        val oldRemote = edit(root, shared(fixture.rename("Remote")))
        val local = edit(root, shared(fixture.rename("Local")))
        val review = preview(listOf(root, local), chain(listOf(root, oldRemote)))
        assertEquals(SyncStaleReviewReason.SOURCE_CONFLICT, review.reason)
        assertTrue(review.sourcePlan is SyncPlan.Conflict)
        assertNull(review.preview)
    }
    @Test fun independentlyCreatedAndDeletedIdentityInLaterHistoryStillCollides() {
        val extra = syncCollection(500, 2)
        val late = edit(root, shared(fixture, extra))
        val remote = chain { n -> val added = edit(n, shared(fixture, extra)); listOf(n, added, edit(added, root.content)) }
        val review = preview(listOf(root, late), remote)
        assertEquals(SyncStaleReviewReason.IDENTITY_COLLISION, review.reason)
        assertNull(review.preview)
    }
    @Test fun coveredHistoryAndContentEqualityAreDifferent() {
        assertEquals(SyncStaleReviewReason.COVERED, preview(listOf(root), chain()).reason)
        val late = edit(root, root.content)
        val review = preview(listOf(root, late), chain())
        assertEquals(SyncStaleReviewReason.COMPATIBLE_PREVIEW, review.reason)
        assertEquals(root.content, review.preview)
        assertEquals(setOf(late.id), review.uncoveredLocalIds)
    }
    @Test fun deferredTailRetainedWithoutInventingCausalHistory() {
        val deferred = shared(fixture.rename("Saved after history limit"))
        for (remote in listOf(chain(), SyncEpochChain.verify(scope, listOf(root), emptyList()))) {
            val review = preview(listOf(root), remote, deferred)
            assertEquals(SyncStaleReviewReason.DEFERRED_LOCAL, review.reason)
            assertEquals(deferred, review.localLive)
            assertEquals(root, review.acknowledgedSource)
            assertNull(review.preview)
            assertTrue(review.uncoveredLocalIds.isEmpty())
        }
    }
    @Test fun remoteUnmaterializedMergeDoesNotAuthorizeRecoveryPreview() {
        val late = edit(root, shared(fixture.rename("Local")))
        val remote = chain { listOf(it, edit(it, shared(fixture.text(title, "T"))), edit(it, shared(fixture.text(notes, "N")))) }
        val review = preview(listOf(root, late), remote)
        assertEquals(SyncStaleReviewReason.REMOTE_NOT_READY, review.reason)
        assertNull(review.remoteHead); assertNull(review.preview)
    }
    @Test fun untrackedUnnotedStaleAndWrongAccountObservationsRejectReview() {
        val (local, observation) = input(listOf(root), chain())
        for (bad in listOf(observation.copy(readId = null), observation.copy(readId = syncId(8)),
            observation.copy(target = observation.target.copy(accountId = "other")))) {
            assertTrue(runCatching { local.prepareStaleRecovery(bad) }.exceptionOrNull() is SyncJournalStale)
        }
        assertTrue(runCatching { local.copy(localChain = null).prepareStaleRecovery(observation) }.exceptionOrNull() is SyncJournalStale)
    }
    @Test fun generatedOldOfflineReviewsPreserveIndependentAssignments() {
        val random = Random(21001)
        repeat(200) { n ->
            val a = "Old $n ${random.nextInt()}"; val b = "New $n ${random.nextInt()}"
            val late = edit(root, shared(fixture.text(notes, a)))
            val remote = chain { listOf(it, edit(it, shared(fixture.text(title, b)))) }
            val review = preview(listOf(root, late), remote)
            assertEquals(SyncStaleReviewReason.COMPATIBLE_PREVIEW, review.reason)
            assertEquals(shared(fixture.text(notes, a).text(title, b)), review.preview)
        }
    }
    @Test fun packageTransfersExactUnpublishedHistoryAndResultWithoutTrustingSender() {
        val first = edit(root, shared(fixture.text(notes, "First")))
        val late = edit(first, shared(fixture.text(notes, "Offline")))
        val remote = chain { listOf(it, edit(it, shared(fixture.text(title, "Online")))) }
        val review = preview(listOf(root, first, late), remote)
        val packet = SyncStaleRecoveryPackage.prepare(review)
        val verified = SyncStaleRecoveryPackage.verify(packet.encode(), review.observation.target, remote)
        assertEquals(packet.id, verified.id)
        assertEquals(listOf(first, late), verified.unpublished)
        assertEquals(setOf(first.id, late.id), verified.coveredCandidateIds)
        assertEquals(late.id, verified.sourceAppliedId)
        assertEquals(late.id, verified.sourceHeadId)
        assertEquals(root.id, verified.acknowledgedSourceId)
        assertEquals(shared(fixture.text(notes, "Offline").text(title, "Online")), verified.content)
        assertEquals(review.requiredImageHashes, verified.requiredImageHashes)
        assertTrue(packet.encode().contentEquals(verified.encode()))
    }
    @Test fun packageRejectsChangedAccountVariantOrRemoteHistory() {
        val late = edit(root, shared(fixture.rename("Offline")))
        val remote = chain()
        val review = preview(listOf(root, late), remote)
        val packet = SyncStaleRecoveryPackage.prepare(review)
        val target = review.observation.target
        for (wrong in listOf(target.copy(accountId = "other"), target.copy(namespace = "release")))
            assertTrue(runCatching { SyncStaleRecoveryPackage.verify(packet.encode(), wrong, remote) }.isFailure)
        // A no-op content change still changes the causal history.
        val newer = remote.withActiveHistory(remote.activeHistory + edit(requireNotNull(remote.readyHead()), root.content))
        assertTrue(runCatching { SyncStaleRecoveryPackage.verify(packet.encode(), target, newer) }.isFailure)
        // An identical chain reconstructed independently still works.
        assertEquals(packet.id, SyncStaleRecoveryPackage.verify(packet.encode(), target, chain()).id)
    }
    @Test fun packageRejectsTamperedTruncatedAndTrailingPayloads() {
        val late = edit(root, shared(fixture.rename("Offline")))
        val review = preview(listOf(root, late), chain())
        val packet = SyncStaleRecoveryPackage.prepare(review)
        val bytes = packet.encode()
        val invalid = listOf(bytes.copyOf(8), bytes.copyOf(bytes.size - 1), bytes + byteArrayOf(0),
            bytes.copyOf().apply { this[7] = 99 }, bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
        for (bad in invalid) assertTrue(runCatching {
            SyncStaleRecoveryPackage.verify(bad, review.observation.target, review.observation.chain)
        }.isFailure)
        // Changing a caller's byte array cannot mutate the verified object.
        val copy = packet.encode(); copy.fill(0)
        assertEquals(packet.id, SyncStaleRecoveryPackage.verify(packet.encode(), review.observation.target, review.observation.chain).id)
    }
    @Test fun packageRetainsContentEquivalentUnseenCommitsAndNewReviewIdentity() {
        val first = edit(root, root.content)
        val second = edit(first, root.content)
        val remote = chain()
        val a = SyncStaleRecoveryPackage.prepare(preview(listOf(root, first), remote))
        val b = SyncStaleRecoveryPackage.prepare(preview(listOf(root, first, second), remote))
        assertEquals(a.content, b.content); assertTrue(a.id != b.id)
        assertEquals(setOf(first.id, second.id), b.coveredCandidateIds)
        assertEquals(second.id, b.sourceHeadId)
    }
    @Test fun packageRejectsDeferredConflictingAndAlreadyCoveredReviews() {
        val late = edit(root, shared(fixture.text(notes, "Local")))
        val remote = chain { listOf(it, edit(it, shared(fixture.text(notes, "Remote")))) }
        for (review in listOf(preview(listOf(root, late), remote), preview(listOf(root), chain()),
            preview(listOf(root), chain(), shared(fixture.rename("Deferred"))))) {
            assertTrue(runCatching { SyncStaleRecoveryPackage.prepare(review) }.isFailure)
        }
    }
    @Test fun packageRecomputesMergeOfIndependentUnseenBranchesInCanonicalOrder() {
        val a = edit(root, shared(fixture.text(notes, "Offline notes")))
        val b = edit(root, shared(fixture.rename("Offline collection")))
        val remote = chain { listOf(it, edit(it, shared(fixture.text(title, "Online")))) }
        val (snapshot, observation) = input(listOf(root, a, b), remote)
        val review = snapshot.prepareStaleRecovery(observation)
        val packet = SyncStaleRecoveryPackage.prepare(review)
        val reordered = snapshot.copy(commits = listOf(b, root, a)).prepareStaleRecovery(observation)
        assertEquals(packet.id, SyncStaleRecoveryPackage.prepare(reordered).id)
        val verified = SyncStaleRecoveryPackage.verify(packet.encode(), observation.target, remote)
        assertEquals(shared(fixture.rename("Offline collection").text(notes, "Offline notes").text(title, "Online")), verified.content)
        assertEquals(setOf(a.id, b.id), verified.coveredCandidateIds)
        assertTrue(verified.sourceHeadId !in verified.coveredCandidateIds)
    }
    @Test fun packageRepeatedRecoveryUsesAcknowledgedOldAnchorWithoutRestoringReversion() {
        val acknowledged = edit(root, shared(fixture.text(notes, "Recovered")))
        val middle = next(root)
        val recovered = SyncEpochChain.verify(scope, listOf(root, acknowledged), listOf(step(root, listOf(middle))))
            .ledgers.single().prepare() as SyncRecoveryPreparation.Candidate
        val reverted = edit(recovered.commit, root.content)
        val remote = SyncEpochChain.verify(scope, listOf(root, acknowledged), listOf(
            step(root, listOf(middle, recovered.commit, reverted), listOf(recovered.proof)), step(reverted, listOf(next(reverted)))))
        val more = edit(acknowledged, shared(fixture.text(notes, "Recovered").rename("Late rename")))
        val review = preview(listOf(root, acknowledged, more), remote)
        val packet = SyncStaleRecoveryPackage.verify(SyncStaleRecoveryPackage.prepare(review).encode(), review.observation.target, remote)
        assertEquals(acknowledged.id, packet.acknowledgedSourceId)
        assertEquals(setOf(more.id), packet.coveredCandidateIds)
        assertEquals(shared(fixture.rename("Late rename")), packet.content)
    }
    @Test fun generatedTransferablePackagesMatchIndependentExpectedContent() {
        val random = Random(22001)
        repeat(100) { n ->
            val a = "Old $n ${random.nextInt()}"; val b = "New $n ${random.nextInt()}"
            val late = edit(root, shared(fixture.text(notes, a)))
            val remote = chain { listOf(it, edit(it, shared(fixture.text(title, b)))) }
            val review = preview(listOf(root, late), remote)
            val packet = SyncStaleRecoveryPackage.verify(SyncStaleRecoveryPackage.prepare(review).encode(), review.observation.target, remote)
            assertEquals(shared(fixture.text(notes, a).text(title, b)), packet.content)
            assertEquals(setOf(late.id), packet.coveredCandidateIds)
        }
    }
    @Test fun packageRetainsHistoricalOriginalsEvenWhenTheResultNoLongerReferencesThem() {
        val image = "a".repeat(64)
        val field = com.valenting.ratinglist.data.local.FieldEntity(syncId(901), fixture.collection.id,
            "Image", "image", "IMAGES", 2, true)
        val value = com.valenting.ratinglist.data.local.FieldValueEntity(fixture.cards.single().id,
            field.id, fixture.collection.id, textValue = image)
        val added = edit(root, shared(fixture.copy(fields = fixture.fields + field, values = fixture.values + value)))
        val removed = edit(added, shared(fixture.rename("Offline rename")))
        val remote = chain()
        val review = preview(listOf(root, added, removed), remote)
        val packet = SyncStaleRecoveryPackage.verify(SyncStaleRecoveryPackage.prepare(review).encode(), review.observation.target, remote)
        assertEquals(setOf(image), packet.requiredImageHashes)
        assertTrue(packet.content.imageHashes.isEmpty())
        assertEquals(setOf(added.id, removed.id), packet.coveredCandidateIds)
    }
    @Test fun packageRejectsForgedResultAndExcessiveDeclaredLengthsBeforeAllocation() {
        val late = edit(root, shared(fixture.rename("Offline")))
        val review = preview(listOf(root, late), chain())
        val bytes = SyncStaleRecoveryPackage.prepare(review).encode()
        val input = java.io.DataInputStream(bytes.inputStream())
        input.readInt(); input.readInt()
        repeat(7) { input.readUTF() }
        val resultOffset = bytes.size - input.available()
        input.readUTF()
        val countOffset = bytes.size - input.available()
        input.readInt(); input.readUTF()
        val lengthOffset = bytes.size - input.available()
        val forged = bytes.copyOf().apply { this[resultOffset + 2] = if (this[resultOffset + 2] == 97.toByte()) 98 else 97 }
        val excessive = bytes.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(countOffset, Int.MAX_VALUE) }
        val hugePayload = bytes.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(lengthOffset, Int.MAX_VALUE) }
        for (bad in listOf(forged, excessive, hugePayload)) assertTrue(runCatching {
            SyncStaleRecoveryPackage.verify(bad, review.observation.target, review.observation.chain)
        }.isFailure)
    }
    @Test fun acceptanceRequiresActualResultAndReconstructsFromExactRetainedRows() {
        val late = edit(root, shared(fixture.text(notes, "Offline")))
        val remote = chain { listOf(it, edit(it, shared(fixture.text(title, "Online")))) }
        val review = preview(listOf(root, late), remote)
        val packet = SyncStaleRecoveryPackage.prepare(review)
        val plan = SyncStaleAcceptancePlan.prepare(review.observation.target, remote, packet.encode())
        assertEquals(SyncCommitKind.RECOVERY, plan.commit.kind)
        assertEquals(packet.content, plan.commit.content)
        assertEquals(setOf(late.id), plan.proof.submittedIds)
        assertEquals(plan.proof, SyncStaleAcceptance.decode(plan.proof.encode()))
        assertTrue(runCatching { remote.completeStale(plan, remote.activeHistory) }.isFailure)
        val completed = remote.completeStale(plan, remote.activeHistory + plan.commit)
        assertEquals(plan.commit, completed.readyHead())
        assertEquals(remote.histories.first(), completed.histories.first())
        assertEquals(setOf(root, late), completed.retainedHistories.first().toSet())
        val manifest = SyncChainManifest.from(completed)
        val restored = SyncChainManifest.decode(manifest.encode())
        assertEquals(manifest, restored)
        assertEquals(plan.commit, restored.replay(completed.retainedHistories, review.observation.target).readyHead())
        assertTrue(runCatching { restored.replay(completed.histories, review.observation.target) }.isFailure)
        assertTrue(runCatching { restored.replay(completed.retainedHistories) }.isFailure)
        assertTrue(runCatching { restored.replay(completed.retainedHistories, review.observation.target.copy(accountId = "other")) }.isFailure)
        assertTrue(runCatching { SyncChainManifest.from(remote).requireExtends(restored) }.isFailure)
        assertTrue(runCatching { remote.completeStale(plan, remote.activeHistory + edit(requireNotNull(remote.readyHead()), packet.content)) }.isFailure)
    }

    @Test fun acceptancePreservesSubsequentReversionAndOrdinaryBranchesWithoutOpeningOldEpoch() {
        val late = edit(root, shared(fixture.text(notes, "Offline")))
        val remote = chain()
        val review = preview(listOf(root, late), remote)
        val plan = SyncStaleAcceptancePlan.prepare(review.observation.target, remote, SyncStaleRecoveryPackage.prepare(review).encode())
        val accepted = remote.completeStale(plan, remote.activeHistory + plan.commit)
        val reverted = edit(plan.commit, root.content)
        val independent = edit(requireNotNull(remote.readyHead()), shared(fixture.text(title, "New title")))
        val diverged = accepted.withActiveHistory(accepted.activeHistory + reverted + independent)
        val merged = SyncHistory.plan(accepted.activeScope, diverged.activeHistory) as SyncPlan.Ready
        assertTrue(merged.newCommit)
        assertEquals(shared(fixture.text(title, "New title")), merged.commit.content)
        val finished = diverged.withActiveHistory(diverged.activeHistory + merged.commit)
        val manifest = SyncChainManifest.decode(SyncChainManifest.from(finished).encode())
        assertEquals(merged.commit, manifest.replay(finished.retainedHistories, plan.target).readyHead())
        assertNotNull(finished.checkpoint(merged.commit.id, finished.activeHistory.map { it.id }.toSet(), false))
        assertTrue(runCatching { finished.completeStale(plan, finished.activeHistory) }.isFailure)
        assertTrue(runCatching { SyncEpochChain.verify(scope, finished.histories.first(), finished.ledgers.indices.map { i ->
            SyncEpochChainStep(listOf(finished.ledgers[i].transition.link), finished.histories[i+1], finished.ledgers[i].proofs)
        }) }.isFailure)
    }

    @Test fun acceptanceRejectsCompetingResultsAndContentEqualDistinctOldIdsRemainDistinct() {
        val remote = chain()
        val a = edit(root, root.content)
        val b = edit(a, root.content)
        val ra = preview(listOf(root, a), remote)
        val rb = preview(listOf(root, a, b), remote)
        val pa = SyncStaleAcceptancePlan.prepare(ra.observation.target, remote, SyncStaleRecoveryPackage.prepare(ra).encode())
        val pb = SyncStaleAcceptancePlan.prepare(rb.observation.target, remote, SyncStaleRecoveryPackage.prepare(rb).encode())
        assertEquals(pa.commit.content, pb.commit.content)
        assertTrue(pa.commit.id != pb.commit.id)
        assertTrue(runCatching { remote.completeStale(pa, remote.activeHistory + pa.commit + pb.commit) }.isFailure)
        val completed = remote.completeStale(pa, remote.activeHistory + pa.commit)
        val (covered, obs) = input(listOf(root, a), completed)
        assertEquals(pa.commit, (covered.prepareChain(obs).plan as SyncPlan.Ready).commit)
        assertEquals(SyncStaleReviewReason.COVERED, covered.prepareStaleRecovery(obs).reason)
        assertTrue(covered.prepareStaleRecovery(obs).uncoveredLocalIds.isEmpty())
        val (newer, latest) = input(listOf(root, a, b), completed)
        assertTrue(runCatching { newer.prepareChain(latest) }.exceptionOrNull() is SyncEpochRecoveryRequired)
        assertEquals(SyncStaleReviewReason.COMPATIBLE_PREVIEW, newer.prepareStaleRecovery(latest).reason)
        assertEquals(setOf(b.id), newer.prepareStaleRecovery(latest).uncoveredLocalIds)
        assertEquals(setOf(a.id), completed.acceptedStale!!.proof.submittedIds)
    }

    @Test fun acceptanceReservesHistoricalOnlyIdentityAndOriginalAfterReopen() {
        val hash = "c".repeat(64)
        val field = com.valenting.ratinglist.data.local.FieldEntity(syncId(901), fixture.collection.id,
            "Image", "image", "IMAGES", 2, true)
        val value = com.valenting.ratinglist.data.local.FieldValueEntity(fixture.cards.single().id,
            field.id, fixture.collection.id, textValue = hash)
        val imageContent = shared(fixture.copy(fields = fixture.fields + field, values = fixture.values + value))
        val added = edit(root, imageContent)
        val removed = edit(added, root.content)
        val remote = chain(); val review = preview(listOf(root, added, removed), remote)
        val plan = SyncStaleAcceptancePlan.prepare(review.observation.target, remote, SyncStaleRecoveryPackage.prepare(review).encode())
        val complete = remote.completeStale(plan, remote.activeHistory + plan.commit)
        assertTrue(hash in complete.requiredImageHashes)
        assertTrue(complete.readyHead()!!.content.imageHashes.isEmpty())
        val reopened = SyncChainManifest.decode(SyncChainManifest.from(complete).encode()).replay(complete.retainedHistories, plan.target)
        assertEquals(setOf(hash), reopened.requiredImageHashes)
        val reused = edit(plan.commit, imageContent)
        assertTrue(runCatching { reopened.withActiveHistory(reopened.activeHistory + reused) }.isFailure)
        val independent = edit(requireNotNull(remote.readyHead()), imageContent)
        assertTrue(runCatching { remote.completeStale(plan, remote.activeHistory + independent + plan.commit) }.isFailure)
    }

    @Test fun trackedAcceptanceProofCannotDisappearAndCanonicalBytesAreChecked() {
        val remote = chain(); val late = edit(root, shared(fixture.rename("Offline")))
        val review = preview(listOf(root, late), remote)
        val plan = SyncStaleAcceptancePlan.prepare(review.observation.target, remote, SyncStaleRecoveryPackage.prepare(review).encode())
        val fence = SyncChainReadFence.begin(scope, syncId(100)).remember(plan.target, listOf(plan.target.staleAcceptanceName(plan.proof.id)))
        assertTrue(runCatching { fence.requireCovered(plan.target, remote, fence.readId) }.isFailure)
        val complete = remote.completeStale(plan, remote.activeHistory + plan.commit)
        assertTrue(runCatching { fence.requireCovered(plan.target, complete, fence.readId) }.isFailure)
        fence.remember(plan.target, listOf(plan.target.copy(scope = plan.commit.scope).commitName(plan.commit.id)))
            .requireCovered(plan.target, complete, fence.readId)
        assertTrue(runCatching { SyncStaleAcceptance.decode(plan.proof.encode() + byteArrayOf(10)) }.isFailure)
        val forged = plan.proof.encode().toString(Charsets.US_ASCII).replace(plan.commit.id, "a".repeat(64))
        val falseProof = SyncStaleAcceptance.decode(forged.toByteArray(Charsets.US_ASCII))
        assertTrue(runCatching { SyncStaleAcceptancePlan.reconstruct(plan.target, remote, falseProof, plan.packet.unpublished) }.isFailure)
        assertTrue(runCatching { SyncStaleAcceptancePlan.reconstruct(plan.target, remote, plan.proof, emptyList()) }.isFailure)
    }

    @Test fun generatedCompletedStaleReceiptsPreserveIndependentAssignmentsAndExactIds() {
        val random = Random(24001)
        repeat(100) { n ->
            val a = "Recovered $n ${random.nextInt()}"; val b = "Current $n ${random.nextInt()}"
            val late = edit(root, shared(fixture.text(notes, a)))
            val remote = chain { listOf(it, edit(it, shared(fixture.text(title, b)))) }
            val review = preview(listOf(root, late), remote)
            val plan = SyncStaleAcceptancePlan.prepare(review.observation.target, remote, SyncStaleRecoveryPackage.prepare(review).encode())
            val complete = remote.completeStale(plan, remote.activeHistory + plan.commit)
            val replay = SyncChainManifest.decode(SyncChainManifest.from(complete).encode()).replay(complete.retainedHistories, plan.target)
            assertEquals(shared(fixture.text(notes, a).text(title, b)), replay.readyHead()!!.content)
            assertEquals(setOf(late.id), replay.acceptedStale!!.proof.submittedIds)
        }
    }


    private fun accept(remote: SyncEpochChain, local: List<SyncCommit>): SyncEpochChain {
        val review = preview(local, remote)
        val packet = SyncStaleRecoveryPackage.prepare(review)
        val plan = SyncStaleAcceptancePlan.prepare(review.observation.target, remote, packet.encode())
        return remote.completeStale(plan, remote.activeHistory + plan.commit)
    }

    @Test fun repeatedStaleRecoveryDoesNotReapplyRevertedOldValue() {
        val late = edit(root, shared(fixture.text(notes, "Previously recovered")))
        val first = accept(chain(), listOf(root, late))
        val reverted = edit(requireNotNull(first.readyHead()), root.content)
        val current = first.withActiveHistory(first.activeHistory + reverted)
        val newer = edit(late, shared(fixture.text(notes, "Previously recovered").rename("New old edit")))
        val review = preview(listOf(root, late, newer), current)
        assertEquals(late, review.acknowledgedSource)
        assertEquals(setOf(newer.id), review.uncoveredLocalIds)
        assertEquals(shared(fixture.rename("New old edit")), review.preview)
        val second = accept(current, listOf(root, late, newer))
        assertEquals(2, second.staleAcceptances.size)
        assertEquals(setOf(newer.id), second.staleAcceptances.last().proof.submittedIds)
        val manifest = SyncChainManifest.from(second)
        assertTrue(manifest.encode().startsWith("RLS-CHAIN-3\n"))
        val replay = SyncChainManifest.decode(manifest.encode()).replay(second.retainedHistories, review.observation.target)
        assertEquals(manifest, SyncChainManifest.from(replay))
        assertEquals(shared(fixture.rename("New old edit")), replay.readyHead()!!.content)
        assertEquals(SyncStaleReviewReason.COVERED, preview(listOf(root, late, newer), replay).reason)
        manifest.requireExtends(SyncChainManifest.from(first))
        assertTrue(runCatching { SyncChainManifest.from(first).requireExtends(manifest) }.isFailure)
        val omitted = replay.retainedHistories.mapIndexed { i, h -> if (i == 0) h.filterNot { it.id == late.id } else h }
        assertTrue(runCatching { manifest.replay(omitted, review.observation.target) }.isFailure)
    }

    @Test fun twoIndependentOldBranchesUseTheirAcknowledgedCombinedState() {
        val a = edit(root, shared(fixture.text(notes, "Recovered notes")))
        val b = edit(root, shared(fixture.text(title, "Recovered title")))
        val first = accept(chain(), listOf(root, a))
        val second = accept(first, listOf(root, b))
        assertEquals(shared(fixture.text(notes, "Recovered notes").text(title, "Recovered title")), second.readyHead()!!.content)
        assertEquals(SyncCommitKind.MERGE, second.acknowledgedSource(0).kind)
        val c = edit(b, shared(fixture.text(title, "Recovered title").rename("More old work")))
        val reverted = edit(second.readyHead()!!, shared(fixture.text(title, "Recovered title")))
        val current = second.withActiveHistory(second.activeHistory + reverted)
        val third = accept(current, listOf(root, b, c))
        assertEquals(shared(fixture.text(title, "Recovered title").rename("More old work")), third.readyHead()!!.content)
        assertEquals(3, third.staleAcceptances.size)
        assertEquals(setOf(c.id), third.acceptedStale!!.proof.submittedIds)
    }

    @Test fun laterAcceptanceRetainsPriorHistoricalOnlyIdentitiesAndImages() {
        val hash = "e".repeat(64)
        val field = com.valenting.ratinglist.data.local.FieldEntity(syncId(902), fixture.collection.id,
            "Image", "image", "IMAGES", 2, true)
        val value = com.valenting.ratinglist.data.local.FieldValueEntity(fixture.cards.single().id,
            field.id, fixture.collection.id, textValue = hash)
        val imageContent = shared(fixture.copy(fields = fixture.fields + field, values = fixture.values + value))
        val added = edit(root, imageContent); val removed = edit(added, root.content)
        val first = accept(chain(), listOf(root, added, removed))
        val later = edit(removed, shared(fixture.rename("Later")))
        val second = accept(first, listOf(root, added, removed, later))
        assertEquals(setOf(hash), second.requiredImageHashes)
        val illegal = edit(second.readyHead()!!, imageContent)
        assertTrue(runCatching { second.withActiveHistory(second.activeHistory + illegal) }.isFailure)
        val unrelated = edit(requireNotNull(first.staleAcceptances.first().base.readyHead()), imageContent)
        assertTrue(runCatching { second.withActiveHistory(second.activeHistory + unrelated) }.isFailure)
    }

    @Test fun repeatedAcceptanceRetainsAllTrackedMarkerRequirements() {
        val a = edit(root, root.content); val b = edit(a, root.content)
        val first = accept(chain(), listOf(root, a))
        val second = accept(first, listOf(root, a, b))
        val target = second.acceptedStale!!.target
        val fence = SyncChainReadFence.begin(scope, syncId(111))
        fun names(plan: SyncStaleAcceptancePlan) = listOf(target.staleAcceptanceName(plan.proof.id),
            target.copy(scope = plan.commit.scope).commitName(plan.commit.id))
        val onlyLast = fence.remember(target, names(second.acceptedStale))
        assertTrue(runCatching { onlyLast.requireCovered(target, second, onlyLast.readId) }.isFailure)
        val all = onlyLast.remember(target, names(first.acceptedStale!!))
        all.requireCovered(target, second, all.readId)
        assertTrue(runCatching { all.requireCovered(target, first, all.readId) }.isFailure)
    }

    @Test fun repeatedCompatibleAcceptancesPreserveGeneratedReversions() {
        val random = Random(26001)
        repeat(100) { n ->
            val note = "Old $n ${random.nextInt()}"; val name = "New $n ${random.nextInt()}"
            val a = edit(root, shared(fixture.text(notes, note)))
            val first = accept(chain(), listOf(root, a))
            val reverted = edit(first.readyHead()!!, root.content)
            val b = edit(a, shared(fixture.text(notes, note).rename(name)))
            val second = accept(first.withActiveHistory(first.activeHistory + reverted), listOf(root, a, b))
            assertEquals(shared(fixture.rename(name)), second.readyHead()!!.content)
            assertEquals(setOf(a.id, b.id), second.staleAcceptances.flatMap { it.proof.submittedIds }.toSet())
        }
    }

    @Test fun subsequentRecoveryCanComeFromDifferentClosedEpoch() {
        val firstOld = edit(root, shared(fixture.text(notes, "First old source")))
        val first = accept(chain(), listOf(root, firstOld))
        val middle = first.histories[1].single()
        val secondOld = edit(middle, shared(fixture.text(title, "Second old source")))
        val target = first.acceptedStale!!.target
        val packet = SyncStaleRecoveryPackage.reconstruct(target, first, middle.scope, secondOld.id, listOf(secondOld))
        val plan = SyncStaleAcceptancePlan.prepare(target, first, packet.encode())
        val second = first.completeStale(plan, first.activeHistory + plan.commit)
        assertEquals(shared(fixture.text(notes, "First old source").text(title, "Second old source")), second.readyHead()!!.content)
        assertEquals(setOf(root, firstOld), second.retainedHistories[0].toSet())
        assertEquals(setOf(middle, secondOld), second.retainedHistories[1].toSet())
        assertEquals(SyncChainManifest.from(second), SyncChainManifest.from(SyncChainManifest.decode(
            SyncChainManifest.from(second).encode()).replay(second.retainedHistories, target)))
    }

    @Test fun repeatedRecoveryLimitRefusesNewProposalWithoutForgettingCoveredIds() {
        var remote = chain()
        val old = mutableListOf(root)
        repeat(SyncEpochChain.MAX_STALE_ACCEPTANCES) {
            old += edit(old.last(), shared(fixture.rename("Old edit $it")))
            remote = accept(remote, old)
        }
        assertEquals(SyncEpochChain.MAX_STALE_ACCEPTANCES, remote.staleAcceptances.size)
        assertEquals(SyncStaleReviewReason.COVERED, preview(old, remote).reason)
        old += edit(old.last(), shared(fixture.rename("One more")))
        val review = preview(old, remote)
        assertEquals(SyncStaleReviewReason.LIMIT, review.reason)
        assertEquals(setOf(old.last().id), review.uncoveredLocalIds)
        assertTrue(runCatching { SyncStaleRecoveryPackage.prepare(review) }.isFailure)
        assertEquals(old.dropLast(1).map { it.id }.toSet(), remote.retainedHistories.first().map { it.id }.toSet())
    }

    private fun advanceClean(chain: SyncEpochChain): SyncEpochChain {
        val head = requireNotNull(chain.readyHead())
        val checkpoint = requireNotNull(chain.checkpoint(head.id, chain.activeHistory.map { it.id }.toSet(), false))
        return chain.advance(step(head, listOf(checkpoint.successorRoot)))
    }

    @Test fun checkpointAfterSuccessiveRecoveriesRetainsReceiptsAndReplaysAcrossEpochs() {
        val a = edit(root, shared(fixture.text(notes, "Previously recovered")))
        val first = accept(chain(), listOf(root, a))
        val b = edit(a, shared(fixture.text(notes, "Previously recovered").rename("Recovered rename")))
        val second = accept(first, listOf(root, a, b))
        val reverted = edit(second.readyHead()!!, shared(fixture.rename("Recovered rename")))
        val current = second.withActiveHistory(second.activeHistory + reverted)
        val advanced = advanceClean(current)
        assertEquals(current.staleAcceptances.map { it.proof }, advanced.staleAcceptances.map { it.proof })
        assertEquals(current.retainedHistories, advanced.retainedHistories.dropLast(1))
        assertEquals(reverted.content, advanced.readyHead()!!.content)
        val manifest = SyncChainManifest.from(advanced)
        assertTrue(manifest.encode().startsWith("RLS-CHAIN-4\n"))
        val restored = SyncChainManifest.decode(manifest.encode()).replay(advanced.retainedHistories, second.acceptedStale!!.target)
        assertEquals(manifest, SyncChainManifest.from(restored))
        assertEquals(advanced.readyHead(), restored.readyHead())
        val c = edit(b, shared(fixture.text(notes, "Previously recovered").text(title, "More old work").rename("Recovered rename")))
        val third = accept(restored, listOf(root, a, b, c))
        assertEquals(shared(fixture.text(title, "More old work").rename("Recovered rename")), third.readyHead()!!.content)
        assertEquals(setOf(c.id), third.acceptedStale!!.proof.submittedIds)
        val later = advanceClean(third)
        val finalManifest = SyncChainManifest.from(later)
        assertEquals(finalManifest, SyncChainManifest.from(SyncChainManifest.decode(finalManifest.encode()).replay(later.retainedHistories, third.acceptedStale!!.target)))
        assertEquals(3, later.staleAcceptances.size)
    }

    @Test fun outgoingCheckpointCannotOmitPriorResultOrSilentlyCoverLateOldBranch() {
        val a = edit(root, shared(fixture.rename("Recovered")))
        val before = chain()
        val accepted = accept(before, listOf(root, a))
        val oldHead = before.readyHead()!!
        assertNull(accepted.checkpointAncestry(oldHead.id))
        assertTrue(runCatching { accepted.advance(step(oldHead, listOf(next(oldHead)))) }.isFailure)
        val head = accepted.readyHead()!!
        assertNull(accepted.checkpoint(head.id, accepted.activeHistory.map { it.id }.toSet() - head.id, false))
        assertNull(accepted.checkpoint(head.id, accepted.activeHistory.map { it.id }.toSet(), true))
        val late = edit(oldHead, shared(fixture.text(notes, "Late branch")))
        val divergent = accepted.withActiveHistory(accepted.activeHistory + late)
        assertTrue(runCatching { divergent.advance(step(head, listOf(next(head)))) }.isFailure)
        assertEquals(accepted.staleAcceptances.map { it.proof }, divergent.staleAcceptances.map { it.proof })
    }

    @Test fun historicalOnlyImageAndRetiredIdentityRemainReservedAfterCheckpoint() {
        val hash = "a".repeat(64)
        val field = com.valenting.ratinglist.data.local.FieldEntity(syncId(952), fixture.collection.id,
            "Historical", "historical", "IMAGES", 2, true)
        val value = com.valenting.ratinglist.data.local.FieldValueEntity(fixture.cards.single().id,
            field.id, fixture.collection.id, textValue = hash)
        val withImage = shared(fixture.copy(fields = fixture.fields + field, values = fixture.values + value))
        val added = edit(root, withImage)
        val removed = edit(added, root.content)
        val accepted = accept(chain(), listOf(root, added, removed))
        val advanced = advanceClean(accepted)
        assertEquals(setOf(hash), advanced.requiredImageHashes)
        val head = advanced.readyHead()!!
        val illegal = edit(head, withImage)
        assertTrue(runCatching { advanced.withActiveHistory(advanced.activeHistory + illegal) }.isFailure)
        val manifest = SyncChainManifest.from(advanced)
        val missing = advanced.retainedHistories.mapIndexed { i, h -> if (i == 0) h.filterNot { it.id == added.id } else h }
        assertTrue(runCatching { manifest.replay(missing, accepted.acceptedStale!!.target) }.isFailure)
        assertEquals(setOf(hash), manifest.replay(advanced.retainedHistories, accepted.acceptedStale!!.target).requiredImageHashes)
    }

    @Test fun importedSurvivingIdentityCanBeEditedAndRecoveredAfterCheckpoint() {
        val added = syncCollection(700, 2)
        val first = edit(root, shared(fixture, added))
        val advanced = advanceClean(accept(chain(), listOf(root, first)))
        val ordinary = edit(advanced.readyHead()!!, shared(fixture, added.rename("Current")))
        val current = advanced.withActiveHistory(advanced.activeHistory + ordinary)
        val late = edit(first, shared(fixture.rename("Old edit"), added))
        val accepted = accept(current, listOf(root, first, late))
        assertEquals(shared(fixture.rename("Old edit"), added.rename("Current")), accepted.readyHead()!!.content)
        assertEquals(SyncChainManifest.from(accepted), SyncChainManifest.from(SyncChainManifest.from(accepted)
            .replay(accepted.retainedHistories, accepted.acceptedStale!!.target)))
    }

    @Test fun generatedCheckpointAndRecoverySequencesPreserveReversions() {
        val random = Random(27001)
        repeat(100) { n ->
            val note = "Old $n ${random.nextInt()}"
            val name = "New $n ${random.nextInt()}"
            val a = edit(root, shared(fixture.text(notes, note)))
            val first = accept(chain(), listOf(root, a))
            val reverted = edit(first.readyHead()!!, root.content)
            val advanced = advanceClean(first.withActiveHistory(first.activeHistory + reverted))
            val b = edit(a, shared(fixture.text(notes, note).rename(name)))
            val second = advanceClean(accept(advanced, listOf(root, a, b)))
            val replay = SyncChainManifest.decode(SyncChainManifest.from(second).encode()).replay(second.retainedHistories, second.acceptedStale!!.target)
            assertEquals(shared(fixture.rename(name)), replay.readyHead()!!.content)
            assertEquals(setOf(a.id, b.id), replay.staleAcceptances.flatMap { it.proof.submittedIds }.toSet())
        }
    }

}
