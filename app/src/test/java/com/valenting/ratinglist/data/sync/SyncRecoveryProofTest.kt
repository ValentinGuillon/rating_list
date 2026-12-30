package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncRecoveryProofTest {
    private val source = SyncScope(syncId(1), syncId(2))
    private val fixture = syncCollection()
    private val title = fixture.fields.first().id
    private val notes = fixture.fields.last().id
    private val root = SyncCommit.create(source, emptyList(), shared(fixture))
    private val link = SyncEpochLink.from(root)
    private val nextRoot = SyncCommit.create(link.successor, emptyList(), root.content)
    private fun old(content: SyncContent, parent: SyncCommit = root) = SyncCommit.create(source, listOf(parent.id), content)
    private fun next(content: SyncContent, parent: SyncCommit = nextRoot) = SyncCommit.create(link.successor, listOf(parent.id), content)
    private fun transition(before: List<SyncCommit>, after: List<SyncCommit>) = SyncEpochTransition.verify(link, before, after)
    private fun ledger(before: List<SyncCommit>, after: List<SyncCommit>, proofs: List<SyncRecoveryProof> = emptyList()) =
        (SyncRecoveryLedger.verify(transition(before, after), proofs) as SyncRecoveryStatus.Complete).ledger
    private fun SyncRecoveryLedger.candidate() = prepare() as SyncRecoveryPreparation.Candidate

    @Test fun strictCanonicalProofAndDeterministicIdentity() {
        val late = old(shared(fixture.rename("Offline")))
        val candidate = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val proof = candidate.proof
        assertEquals(proof, SyncRecoveryProof.decode(proof.encode()))
        assertEquals(proof.id, syncBytesHash(proof.encode()))
        assertEquals(candidate, ledger(listOf(late, root, late), listOf(nextRoot)).candidate())
        assertNull(proof.previousProofId)
        assertEquals(late.id, proof.oldHeadId)
        assertEquals(nextRoot.id, proof.successorBaseId)
        assertEquals(candidate.commit.id, proof.resultId)
        for (invalid in listOf(proof.encode() + byteArrayOf(10), proof.encode().copyOf(10),
            proof.encode().toString(Charsets.US_ASCII).replace("RLS-RECOVERY\n${SyncRecoveryProof.VERSION}", "RLS-RECOVERY\n9").toByteArray(),
            ByteArray(SyncRecoveryProof.MAX_BYTES + 1))) assertTrue(runCatching { SyncRecoveryProof.decode(invalid) }.isFailure)
    }

    @Test fun firstImportPreservesBothEditsAndAcknowledgesOnlyExactOldAncestors() {
        val late = old(shared(fixture.text(notes, "Offline")))
        val online = next(shared(fixture.text(title, "Online")))
        val candidate = ledger(listOf(root, late), listOf(nextRoot, online)).candidate()
        assertEquals(shared(fixture.text(notes, "Offline").text(title, "Online")), candidate.commit.content)
        val later = old(shared(fixture.text(notes, "Offline").rename("Later")), late)
        val complete = ledger(listOf(later, root, late), listOf(candidate.commit, online, nextRoot), listOf(candidate.proof, candidate.proof))
        assertEquals(setOf(root.id, late.id), complete.coveredOldIds)
        assertEquals(setOf(later.id), complete.uncoveredOldIds)
        assertEquals(candidate.commit.id, complete.successorAnchorId)
        assertEquals(listOf(candidate.proof), complete.proofs)
        assertEquals(shared(fixture.text(notes, "Offline").text(title, "Online").rename("Later")), complete.candidate().commit.content)
    }

    @Test fun repeatedRecoveryDoesNotReapplyEarlierOldEditAfterSuccessorReversion() {
        val late = old(shared(fixture.text(notes, "Offline")))
        val first = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val reverted = next(root.content, first.commit)
        val later = old(shared(fixture.text(notes, "Offline").rename("Later")), late)
        val before = listOf(root, late, later)
        val after = listOf(nextRoot, first.commit, reverted)
        val second = ledger(before, after, listOf(first.proof)).candidate()
        assertEquals(first.proof.id, second.proof.previousProofId)
        assertEquals(shared(fixture.rename("Later")), second.commit.content)
        val verified = ledger(before.reversed(), after + second.commit, listOf(second.proof, first.proof))
        assertEquals(before.map { it.id }.toSet(), verified.coveredOldIds)
        assertEquals(listOf(first.proof, second.proof), verified.proofs)
        assertEquals(SyncRecoveryPreparation.NothingToRecover, verified.prepare())
    }

    @Test fun subsequentOldReversionIsNewWorkAndDoesNotUndoSuccessorIndependentEdit() {
        val late = old(shared(fixture.text(notes, "Offline")))
        val first = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val revertedOld = old(root.content, late)
        val online = next(shared(fixture.text(notes, "Offline").text(title, "Online")), first.commit)
        val second = ledger(listOf(root, late, revertedOld), listOf(nextRoot, first.commit, online), listOf(first.proof)).candidate()
        assertEquals(shared(fixture.text(title, "Online")), second.commit.content)
    }

    @Test fun pendingMarkerDoesNotAdvanceCoverageOrReplaceKnownCompletedResult() {
        val late = old(shared(fixture.rename("Late")))
        val t = transition(listOf(root, late), listOf(nextRoot))
        val proposal = ledger(t.oldHistory, t.successorHistory).candidate()
        val pending = SyncRecoveryLedger.verify(t, listOf(proposal.proof)) as SyncRecoveryStatus.Pending
        assertEquals(setOf(root.id), pending.ledger.coveredOldIds)
        assertEquals(setOf(late.id), pending.ledger.uncoveredOldIds)
        assertEquals(proposal, pending.proposal)
        assertTrue(runCatching { SyncRecoveryLedger.verify(t, listOf(proposal.proof), requiredCompletedProofIds = setOf(proposal.proof.id)) }.isFailure)
        assertTrue(runCatching { SyncRecoveryLedger.verify(t, emptyList(), setOf(proposal.proof.id)) }.isFailure)
    }

    @Test fun contentNeutralImportStillAcknowledgesDistinctCausalHistory() {
        val changed = old(shared(fixture.rename("Changed")))
        val reverted = old(root.content, changed)
        val candidate = ledger(listOf(root, changed, reverted), listOf(nextRoot)).candidate()
        assertEquals(nextRoot.content, candidate.commit.content)
        assertNotEquals(nextRoot.id, candidate.commit.id)
        assertEquals(listOf(nextRoot.id), candidate.commit.parents)
        assertEquals(setOf(root.id, changed.id, reverted.id), ledger(listOf(root, changed, reverted),
            listOf(nextRoot, candidate.commit), listOf(candidate.proof)).coveredOldIds)
    }

    @Test fun forgedResultMissingProofPredecessorAndWrongLinkAreRejected() {
        val late = old(shared(fixture.rename("Late")))
        val before = listOf(root, late)
        val candidate = ledger(before, listOf(nextRoot)).candidate()
        val forged = next(shared(fixture.rename("Not the merge")))
        val t = transition(before, listOf(nextRoot, forged))
        for (bad in listOf(candidate.proof.copy(resultId = forged.id), candidate.proof.copy(previousProofId = "a".repeat(64)),
            candidate.proof.copy(linkId = "b".repeat(64)), candidate.proof.copy(oldHeadId = root.id),
            candidate.proof.copy(successorBaseId = "c".repeat(64)))) {
            assertTrue(runCatching { SyncRecoveryLedger.verify(t, listOf(bad)) }.isFailure)
        }
        val later = old(shared(fixture.rename("Again")), late)
        val second = ledger(before + later, listOf(nextRoot, candidate.commit), listOf(candidate.proof)).candidate()
        assertTrue(runCatching { SyncRecoveryLedger.verify(transition(before + later, listOf(nextRoot, candidate.commit, second.commit)), listOf(second.proof)) }.isFailure)
    }

    @Test fun competingProofsDoNotChooseByIdOrArrivalOrder() {
        val late = old(shared(fixture.rename("Late")))
        val later = old(shared(fixture.rename("Later")), late)
        val a = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val b = ledger(listOf(root, late, later), listOf(nextRoot)).candidate()
        val t = transition(listOf(root, late, later), listOf(nextRoot, a.commit, b.commit))
        val status = SyncRecoveryLedger.verify(t, listOf(b.proof, a.proof)) as SyncRecoveryStatus.Competing
        assertEquals(setOf(a.proof, b.proof), status.proofs.toSet())
        assertEquals(status, SyncRecoveryLedger.verify(t, listOf(a.proof, b.proof)))
    }

    @Test fun oldAndSuccessorMustHaveActualMaterializedHeads() {
        val a = old(shared(fixture.rename("A")))
        val b = old(shared(fixture.text(notes, "B")))
        val unresolved = ledger(listOf(root, a, b), listOf(nextRoot)).prepare()
        assertEquals(SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.OLD_NOT_MATERIALIZED), unresolved)
        val nextA = next(shared(fixture.rename("C")))
        val nextB = next(shared(fixture.text(title, "D")))
        assertEquals(SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.SUCCESSOR_NOT_MATERIALIZED),
            ledger(listOf(root, a), listOf(nextRoot, nextA, nextB)).prepare())
        val merged = (SyncHistory.plan(source, listOf(root, a, b)) as SyncPlan.Ready).commit
        assertTrue(ledger(listOf(root, a, b, merged), listOf(nextRoot)).prepare() is SyncRecoveryPreparation.Candidate)
    }

    @Test fun incompatibleScalarAndDeletionRemainUncovered() {
        val late = old(shared(fixture.text(title, "Offline")))
        for (online in listOf(next(shared(fixture.text(title, "Online"))), next(shared()))) {
            val observed = ledger(listOf(root, late), listOf(nextRoot, online))
            val blocked = observed.prepare() as SyncRecoveryPreparation.Blocked
            assertEquals(SyncRecoveryBlock.CONFLICT, blocked.reason)
            assertTrue(blocked.conflicts.isNotEmpty())
            assertEquals(setOf(late.id), observed.uncoveredOldIds)
        }
    }

    @Test fun independentlyCreatedIdentityBlocksEvenIfBothContentAndNamesMatch() {
        val extra = shared(fixture, syncCollection(500, 2))
        val late = old(extra)
        val online = next(extra)
        assertEquals(SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.IDENTITY_COLLISION),
            ledger(listOf(root, late), listOf(nextRoot, online)).prepare())
        val deleted = old(root.content, late)
        assertEquals(SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.IDENTITY_COLLISION),
            ledger(listOf(root, late, deleted), listOf(nextRoot, online)).prepare())
    }

    @Test fun importedNewIdsCanBeEditedButCannotBeIntroducedAgainOnIndependentSuccessorBranch() {
        val extra = syncCollection(500, 2)
        val late = old(shared(fixture, extra))
        val first = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val newer = old(shared(fixture, extra.rename("Later")), late)
        val second = ledger(listOf(root, late, newer), listOf(nextRoot, first.commit), listOf(first.proof)).candidate()
        assertEquals(shared(fixture, extra.rename("Later")), second.commit.content)
        // If a retired old ID never appeared in a result, it still cannot be
        // independently introduced later just because the successor lacks it.
        val removed = old(root.content, late)
        val neutral = ledger(listOf(root, late, removed), listOf(nextRoot)).candidate()
        val resurrected = next(shared(fixture, extra), neutral.commit)
        assertTrue(runCatching { ledger(listOf(root, late, removed), listOf(nextRoot, neutral.commit, resurrected), listOf(neutral.proof)) }.isFailure)
    }

    @Test fun completedImportCanBeVerifiedWhileNewerSuccessorConflictRemainsUnresolved() {
        val late = old(shared(fixture.rename("Late")))
        val first = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val a = next(shared(fixture.rename("Late").text(title, "A")), first.commit)
        val b = next(shared(fixture.rename("Late").text(title, "B")), first.commit)
        val t = transition(listOf(root, late), listOf(nextRoot, first.commit, a, b))
        val verified = (SyncRecoveryLedger.verify(t, listOf(first.proof), requiredCompletedProofIds = setOf(first.proof.id)) as SyncRecoveryStatus.Complete).ledger
        assertTrue(verified.uncoveredOldIds.isEmpty())
        assertTrue(SyncHistory.plan(link.successor, t.successorHistory) is SyncPlan.Conflict)
    }

    @Test fun laterProofCannotSkipPreviousResultOrImportFromUnrelatedSuccessorBranch() {
        val late = old(shared(fixture.rename("Late")))
        val first = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val later = old(shared(fixture.rename("Later")), late)
        val second = ledger(listOf(root, late, later), listOf(nextRoot, first.commit), listOf(first.proof)).candidate()
        val t = transition(listOf(root, late, later), listOf(nextRoot))
        assertTrue(runCatching { SyncRecoveryLedger.verify(t, listOf(first.proof, second.proof)) }.isFailure)
        val unrelated = next(shared(fixture.text(title, "Independent")))
        val branched = transition(listOf(root, late, later), listOf(nextRoot, first.commit, unrelated))
        assertTrue(runCatching { SyncRecoveryLedger.verify(branched, listOf(first.proof,
            second.proof.copy(successorBaseId = unrelated.id))) }.isFailure)
    }

    @Test fun oldConflictResolutionCannotReviveIdentityRetiredByCompletedImport() {
        val deleted = old(shared())
        val first = ledger(listOf(root, deleted), listOf(nextRoot)).candidate()
        val late = old(shared(fixture.text(notes, "Offline edit")))
        val conflict = SyncHistory.plan(source, listOf(root, deleted, late)) as SyncPlan.Conflict
        val resolution = (SyncHistory.resolveReviewedProfile(source, listOf(root, deleted, late),
            conflict.conflictId, late.content) as SyncPlan.Ready).commit
        val reviewed = ledger(listOf(root, deleted, late, resolution), listOf(nextRoot, first.commit), listOf(first.proof))
        assertEquals(SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.RETIRED_ID), reviewed.prepare())
    }

    @Test fun recoveryKindBindsExactInputsEvenForIdenticalResultContent() {
        val late = old(shared(fixture.rename("Late")))
        val reverted = old(root.content, late)
        val extra = old(root.content, reverted)
        val a = ledger(listOf(root, late, reverted), listOf(nextRoot)).candidate()
        val b = ledger(listOf(root, late, reverted, extra), listOf(nextRoot)).candidate()
        assertEquals(a.commit.content, b.commit.content)
        assertEquals(a.commit.parents, b.commit.parents)
        assertEquals(SyncCommitKind.RECOVERY, a.commit.kind)
        assertNotEquals(a.commit.id, b.commit.id)
        assertNotEquals(a.commit.resolutionOf, b.commit.resolutionOf)
        val ordinary = next(a.commit.content)
        assertNotEquals(ordinary.id, a.commit.id)
        val wire = SyncWireCommit.encode(a.commit, mapOf(nextRoot.id to nextRoot))
        assertEquals(a.commit, SyncWireCommit.parse(wire).materialize(a.commit.id, mapOf(nextRoot.id to nextRoot)))
    }

    @Test fun missingProofRejectedEvenWhenRecoveryIsHistoricalAndNoKnownIdsSupplied() {
        val late = old(shared(fixture.rename("Late")))
        val candidate = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val later = next(shared(fixture.rename("Later")), candidate.commit)
        val t = transition(listOf(root, late), listOf(nextRoot, candidate.commit, later))
        assertTrue(runCatching { SyncRecoveryLedger.verify(t, emptyList()) }.isFailure)
        assertTrue(SyncRecoveryLedger.verify(t, listOf(candidate.proof)) is SyncRecoveryStatus.Complete)
        val preview = t.preview(listOf(root, late), late.id) as SyncEpochRecovery.ReviewRequired
        assertEquals(SyncEpochReviewReason.RECOVERY_PROOF_REQUIRED, preview.reason)
        // Second-hop checkpointing cannot forget this dependency.
        assertNull(SyncCheckpoint.prepare(link.successor, t.successorHistory, later.id,
            t.successorHistory.map { it.id }.toSet(), false, syncId(99)))
    }

    @Test fun unknownRecoveryAlongsideValidProofRejectedAndOldVersionFailsClosed() {
        val late = old(shared(fixture.rename("Late")))
        val candidate = ledger(listOf(root, late), listOf(nextRoot)).candidate()
        val forged = SyncCommit.create(link.successor, listOf(candidate.commit.id), candidate.commit.content,
            SyncCommitKind.RECOVERY, "a".repeat(64))
        val t = transition(listOf(root, late), listOf(nextRoot, candidate.commit, forged))
        assertTrue(runCatching { SyncRecoveryLedger.verify(t, listOf(candidate.proof)) }.isFailure)
        val oldBytes = candidate.proof.encode().toString(Charsets.US_ASCII)
            .replace("RLS-RECOVERY\n2", "RLS-RECOVERY\n1").toByteArray(Charsets.US_ASCII)
        assertTrue(runCatching { SyncRecoveryProof.decode(oldBytes) }.isFailure)
        assertTrue(runCatching { SyncCommit.create(link.successor, listOf(nextRoot.id), root.content,
            SyncCommitKind.RECOVERY) }.isFailure)
    }

}
