package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class SyncEpochChainTest {
    private val source = SyncScope(syncId(1), syncId(2))
    private val fixture = syncCollection()
    private val title = fixture.fields.first().id
    private val notes = fixture.fields.last().id
    private val base = shared(fixture)
    private val root = SyncCommit.create(source, emptyList(), base)
    private fun edit(parent: SyncCommit, content: SyncContent) = SyncCommit.create(parent.scope, listOf(parent.id), content)
    private fun rootOf(link: SyncEpochLink, predecessor: SyncCommit) = SyncCommit.create(link.successor, emptyList(), predecessor.content)
    private fun step(predecessor: SyncCommit, next: Collection<SyncCommit>, proofs: Collection<SyncRecoveryProof> = emptyList()) =
        SyncEpochChainStep(listOf(SyncEpochLink.from(predecessor)), next, proofs)
    private fun verify(old: Collection<SyncCommit>, vararg steps: SyncEpochChainStep, known: SyncEpochChain? = null) =
        SyncEpochChain.verify(source, old, steps.toList(), known)
    private fun candidate(chain: SyncEpochChain) = chain.ledgers.last().prepare() as SyncRecoveryPreparation.Candidate
    private fun rejected(action: () -> Any?) = assertTrue(runCatching(action).exceptionOrNull() is IllegalArgumentException)

    private data class Recovered(val old: List<SyncCommit>, val middle: List<SyncCommit>, val first: SyncEpochChainStep,
        val result: SyncCommit, val proof: SyncRecoveryProof)
    private fun recovered(): Recovered {
        val offline = edit(root, shared(fixture.text(notes, "Offline")))
        val link = SyncEpochLink.from(root)
        val middleRoot = rootOf(link, root)
        val before = listOf(root, offline)
        val first = candidate(verify(before, step(root, listOf(middleRoot))))
        val after = listOf(middleRoot, first.commit)
        return Recovered(before, after, step(root, after, listOf(first.proof)), first.commit, first.proof)
    }

    @Test fun recoveredSourceCanCheckpointOnlyWithCompleteEarlierProof() {
        val a = recovered()
        val first = verify(a.old, a.first)
        val expectedLink = SyncEpochLink.from(a.result)
        assertEquals(a.result, first.readyHead())
        assertNull(SyncCheckpoint.prepare(a.result.scope, a.middle, a.result.id,
            a.middle.map { it.id }.toSet(), false, expectedLink.successor.epochId))
        val checkpoint = requireNotNull(first.checkpoint(a.result.id, a.middle.map { it.id }.toSet(), false))
        assertEquals(expectedLink.successorRootId, checkpoint.successorRoot.id)
        val second = step(a.result, listOf(checkpoint.successorRoot))
        val chain = verify(a.old, a.first, second, known = first)
        assertEquals(checkpoint.successorRoot, chain.readyHead())
        assertEquals(2, chain.ledgers.size)
        assertEquals(a.result.content, chain.readyHead()?.content)
        rejected { SyncEpochTransition.verify(expectedLink, a.middle, listOf(checkpoint.successorRoot)) }
        rejected { verify(a.old, a.first.copy(proofs = emptyList()), second) }
        rejected { SyncEpochChain.verify(a.result.scope, a.middle, listOf(second)) }
    }

    @Test fun secondRecoveryPreservesEarlierReversionAndIndependentEdits() {
        val a = recovered()
        val reverted = edit(a.result, base)
        val secondLink = SyncEpochLink.from(reverted)
        val newestRoot = rootOf(secondLink, reverted)
        val late = edit(reverted, shared(fixture.rename("Late")))
        val online = edit(newestRoot, shared(fixture.text(title, "Online")))
        val first = a.first.copy(successorHistory = a.middle + reverted + late)
        val before = verify(a.old, first, step(reverted, listOf(newestRoot, online)))
        assertNull(before.readyHead())
        val second = candidate(before)
        assertEquals(shared(fixture.rename("Late").text(title, "Online")), second.commit.content)
        val after = verify(a.old, first, step(reverted, listOf(newestRoot, online, second.commit), listOf(second.proof)), known = before)
        assertEquals(second.commit, after.readyHead())
        assertEquals(SyncRecoveryPreparation.NothingToRecover, after.ledgers.last().prepare())
        assertTrue(after.ledgers.all { it.uncoveredOldIds.isEmpty() })
        assertNotNull(after.checkpoint(second.commit.id, after.activeHistory.map { it.id }.toSet(), false))
    }

    @Test fun oldLateWriteCannotDisappearBehindAlreadyPublishedLaterCheckpoint() {
        val a = recovered()
        val link = SyncEpochLink.from(a.result)
        val second = step(a.result, listOf(rootOf(link, a.result)))
        val complete = verify(a.old, a.first, second)
        val newOld = edit(a.old.last(), shared(fixture.text(notes, "Offline").rename("More")))
        val first = verify(a.old + newOld, a.first)
        assertNull(first.readyHead())
        assertNull(first.checkpoint(a.result.id, a.middle.map { it.id }.toSet(), false))
        rejected { verify(a.old + newOld, a.first, second, known = complete) }
    }

    @Test fun outgoingCheckpointMustIncludeEveryEarlierRecoveryResult() {
        val a = recovered()
        val middleRoot = a.middle.first()
        val invalidLink = SyncEpochLink.from(middleRoot)
        rejected { verify(a.old, a.first, step(middleRoot, listOf(rootOf(invalidLink, middleRoot)))) }
    }

    @Test fun retiredIdentityStaysReservedAcrossLaterEpochs() {
        val extra = syncCollection(500, 2)
        val withExtra = SyncCommit.create(source, emptyList(), shared(fixture, extra))
        val deleted = edit(withExtra, base)
        val firstRoot = rootOf(SyncEpochLink.from(deleted), deleted)
        val nextRoot = rootOf(SyncEpochLink.from(firstRoot), firstRoot)
        val resurrection = edit(nextRoot, shared(fixture, extra))
        val first = step(deleted, listOf(firstRoot))
        assertNotNull(verify(listOf(withExtra, deleted), first, step(firstRoot, listOf(nextRoot))).readyHead())
        // Standalone second-edge verification has no earlier retirement evidence.
        assertNotNull(SyncEpochTransition.verify(SyncEpochLink.from(firstRoot), listOf(firstRoot), listOf(nextRoot, resurrection)))
        rejected { verify(listOf(withExtra, deleted), first, step(firstRoot, listOf(nextRoot, resurrection))) }
    }

    @Test fun oldEntityCreatedAndDeletedBeforeImportRemainsReserved() {
        val extra = syncCollection(500, 2)
        val created = edit(root, shared(fixture, extra))
        val deleted = edit(created, base)
        val middleRoot = rootOf(SyncEpochLink.from(root), root)
        val before = listOf(root, created, deleted)
        val first = candidate(verify(before, step(root, listOf(middleRoot))))
        assertEquals(base, first.commit.content)
        val firstStep = step(root, listOf(middleRoot, first.commit), listOf(first.proof))
        val nextRoot = rootOf(SyncEpochLink.from(first.commit), first.commit)
        val resurrection = edit(nextRoot, shared(fixture, extra))
        rejected { verify(before, firstStep, step(first.commit, listOf(nextRoot, resurrection))) }
    }

    @Test fun knownPrefixCannotLoseCommitsProofsOrLinks() {
        val a = recovered()
        val root3 = rootOf(SyncEpochLink.from(a.result), a.result)
        val later = edit(root3, shared(fixture.rename("New")))
        val second = step(a.result, listOf(root3, later))
        val known = verify(a.old, a.first, second)
        rejected { verify(a.old, a.first, known = known) }
        rejected { verify(a.old, a.first, second.copy(successorHistory = listOf(root3)), known = known) }
        rejected { verify(listOf(root), step(root, listOf(a.middle.first())), known = known) }
        rejected { verify(a.old, a.first.copy(proofs = emptyList()), second, known = known) }
        val newest = edit(later, shared(fixture.rename("Newest")))
        val refreshed = verify(a.old.reversed() + root, a.first.copy(links = a.first.links + a.first.links,
            successorHistory = a.middle.reversed(), proofs = listOf(a.proof, a.proof)),
            second.copy(successorHistory = listOf(newest, later, root3, newest)), known = known)
        assertEquals(newest, refreshed.readyHead())
    }

    @Test fun pendingCompetingOrDisconnectedEvidenceCannotAuthorizeLaterCheckpoint() {
        val a = recovered()
        rejected { verify(a.old, a.first.copy(successorHistory = listOf(a.middle.first()))) }
        val competing = a.first.copy(links = a.first.links + SyncEpochLink.from(a.old.last()))
        rejected { verify(a.old, competing) }
        val different = SyncEpochLink.from(SyncCommit.create(SyncScope(syncId(9), syncId(8)), emptyList(), base))
        rejected { verify(a.old, a.first.copy(links = listOf(different))) }
        val first = verify(a.old, a.first)
        val wrongProof = a.proof.copy(oldHeadId = root.id)
        rejected { verify(a.old, a.first.copy(proofs = listOf(wrongProof))) }
        assertNull(first.checkpoint(a.result.id, emptySet(), false))
        assertNull(first.checkpoint(a.result.id, a.middle.map { it.id }.toSet(), true))
        assertNull(first.checkpoint(a.middle.first().id, a.middle.map { it.id }.toSet(), false))
    }

    @Test fun chainLimitAndCheckpointEligibilityAreBounded() {
        var predecessor = root
        val steps = mutableListOf<SyncEpochChainStep>()
        repeat(SyncEpochChain.MAX_LINKS) {
            val nextRoot = rootOf(SyncEpochLink.from(predecessor), predecessor)
            steps += step(predecessor, listOf(nextRoot))
            predecessor = nextRoot
        }
        val chain = verify(listOf(root), *steps.toTypedArray())
        assertEquals(predecessor, chain.readyHead())
        assertNull(chain.checkpoint(predecessor.id, setOf(predecessor.id), false))
        val extra = step(predecessor, listOf(rootOf(SyncEpochLink.from(predecessor), predecessor)))
        rejected { SyncEpochChain.verify(source, listOf(root), steps + extra) }
    }

    @Test fun chainBoundEvidenceCannotEnterOneHopLocalReceiptPaths() {
        val middle = rootOf(SyncEpochLink.from(root), root)
        val latest = rootOf(SyncEpochLink.from(middle), middle)
        val chain = verify(listOf(root), step(root, listOf(middle)), step(middle, listOf(latest)))
        val ledger = chain.ledgers.last()
        val link = ledger.transition.link
        val enrollment = SyncEnrollmentRow(accountId = "account", namespace = "debug", profileId = middle.scope.profileId,
            epochId = middle.scope.epochId, replicaId = syncId(8), appliedCommitId = middle.id,
            appliedStateId = syncId(9), journalRevision = 0, protocolVersion = SyncCommit.VERSION)
        val local = SyncJournalSnapshot(enrollment, listOf(middle), emptySet(), SyncPlan.Ready(middle, false))
        val target = SyncRemoteTarget(enrollment.accountId, enrollment.namespace, middle.scope)
        val linked = SyncEpochObservation.Linked(target, ledger.transition)
        val recovery = SyncRemoteRecoveryObservation(target, SyncRecoveryStatus.Complete(ledger))
        fun blocked(action: () -> Any?) = assertTrue(runCatching(action).exceptionOrNull() is SyncEpochRecoveryRequired)
        blocked { SyncCoveredHandoff.prepare(local, linked) }
        blocked { local.requireCoveredObservation(linked) }
        blocked { local.handoffObservationRow(link, recovery) }
        // The genuinely standalone old API is unchanged. The caller must
        // choose an independently enrolled origin, not strip chain evidence.
        val standalone = SyncEpochTransition.verify(link, listOf(middle), listOf(latest))
        assertEquals(latest, SyncCoveredHandoff.prepare(local, SyncEpochObservation.Linked(target, standalone)).applied)
    }

    @Test fun generatedTwoHopRecoveriesMatchIndependentAssignments() {
        val random = Random(15001)
        repeat(200) { n ->
            val offlineNotes = "Offline $n ${random.nextInt()}"
            val onlineTitle = "Online $n ${random.nextInt()}"
            val newestName = "New $n ${random.nextInt()}"
            val before = listOf(root, edit(root, shared(fixture.text(notes, offlineNotes))))
            val middleRoot = rootOf(SyncEpochLink.from(root), root)
            val first = candidate(verify(before, step(root, listOf(middleRoot))))
            // Deliberately revert earlier recovered Notes before next hop.
            val reverted = edit(first.commit, base)
            val late = edit(reverted, shared(fixture.text(title, onlineTitle)))
            val firstStep = step(root, (listOf(middleRoot, first.commit, reverted, late)).shuffled(random), listOf(first.proof))
            val latestRoot = rootOf(SyncEpochLink.from(reverted), reverted)
            val newest = edit(latestRoot, shared(fixture.rename(newestName)))
            val second = candidate(verify(before.shuffled(random), firstStep, step(reverted, listOf(latestRoot, newest))))
            val final = verify(before, firstStep, step(reverted, listOf(latestRoot, newest, second.commit).shuffled(random), listOf(second.proof)))
            assertEquals(shared(fixture.rename(newestName).text(title, onlineTitle)), final.readyHead()?.content)
            assertTrue(final.ledgers.all { it.uncoveredOldIds.isEmpty() })
        }
    }
}
