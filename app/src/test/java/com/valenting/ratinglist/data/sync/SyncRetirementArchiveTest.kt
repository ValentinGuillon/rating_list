package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.random.Random

class SyncRetirementArchiveTest {
    private val fixture = syncCollection()
    private val scope = SyncScope(syncId(1), syncId(2))
    private val target = SyncRemoteTarget("account-A", "debug", scope)
    private val root = SyncCommit.create(scope, emptyList(), shared(fixture))
    private fun edit(parent: SyncCommit, content: SyncContent) = SyncCommit.create(parent.scope, listOf(parent.id), content)
    private fun next(parent: SyncCommit) = SyncCommit.create(SyncEpochLink.from(parent).successor, emptyList(), parent.content)
    private fun step(parent: SyncCommit, history: List<SyncCommit>, proofs: List<SyncRecoveryProof> = emptyList()) =
        SyncEpochChainStep(listOf(SyncEpochLink.from(parent)), history, proofs)
    private fun initial(history: List<SyncCommit> = listOf(root)) = SyncEpochChain.verify(scope, history, emptyList())
    private fun rejected(block: () -> Any?) = assertTrue(runCatching(block).isFailure)
    private fun roundTrip(chain: SyncEpochChain): SyncRetirementArchive {
        val packet = SyncRetirementArchive.prepare(target, chain)
        val decoded = SyncRetirementArchive.verify(packet.encode(), target, packet.id)
        assertEquals(packet.id, decoded.id)
        assertTrue(packet.encode().contentEquals(decoded.encode()))
        assertEquals(chain.retainedHistories, decoded.chain.retainedHistories)
        assertEquals(SyncChainManifest.from(chain), decoded.manifest)
        assertEquals(chain.readyHead(), decoded.head)
        decoded.requireExact(target, chain)
        return decoded
    }

    @Test fun canonicalArchiveRoundTripsWithoutOriginalLiveHistoryAndReorderingIsStable() {
        val changed = edit(root, shared(fixture.rename("Changed")))
        val n = next(changed); val last = edit(n, shared(fixture.rename("Latest")))
        val a = SyncEpochChain.verify(scope, listOf(root, changed), listOf(step(changed, listOf(n, last))))
        val b = SyncEpochChain.verify(scope, listOf(changed, root, root), listOf(step(changed, listOf(last, n))))
        val packet = roundTrip(a)
        assertEquals(packet.id, SyncRetirementArchive.prepare(target, b).id)
        assertTrue(packet.coversExact(scope, listOf(root, changed), changed.id, false))
        assertTrue(packet.coversExact(scope, listOf(root), root.id, false))
        assertFalse(packet.coversExact(scope, listOf(root, changed), changed.id, true))
        assertFalse(packet.coversExact(scope, listOf(changed), changed.id, false))
        assertFalse(packet.coversExact(scope, listOf(root, root), root.id, false))
        val unseen = edit(changed, changed.content)
        assertFalse(packet.coversExact(scope, listOf(root, changed, unseen), unseen.id, false))
        assertFalse(packet.coversExact(n.scope, listOf(root), root.id, false))
    }

    @Test fun regularAndSupplementalRecoveryProofsSurviveLaterCheckpointAndReversion() {
        val late = edit(root, shared(fixture.text(fixture.fields.last().id, "Late")))
        val n = next(root)
        val partial = SyncEpochChain.verify(scope, listOf(root, late), listOf(step(root, listOf(n))))
        val recovery = partial.ledgers.single().prepare() as SyncRecoveryPreparation.Candidate
        val recovered = partial.withRecovery(recovery)
        val after = next(recovery.commit)
        val base = recovered.advance(step(recovery.commit, listOf(after)))
        val more = edit(late, shared(fixture.text(fixture.fields.last().id, "Late").rename("Another edit")))
        val packet = SyncStaleRecoveryPackage.reconstruct(target, base, scope, more.id, listOf(more))
        val acceptance = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        val accepted = base.completeStale(acceptance, base.activeHistory + acceptance.commit)
        val reverted = edit(acceptance.commit, recovery.commit.content)
        val current = accepted.withActiveHistory(accepted.activeHistory + reverted)
        val final = next(reverted)
        val archived = roundTrip(current.advance(step(reverted, listOf(final))))
        assertEquals(listOf(recovery.proof), archived.manifest.proofs.first())
        assertEquals(listOf(acceptance.proof), archived.manifest.staleAcceptances)
        assertEquals(final, archived.head)
        assertTrue(archived.coversExact(scope, listOf(root, late, more), more.id, false))
        assertTrue(archived.chain.retainedHistories.first().contains(more))
        assertFalse(archived.chain.histories.first().contains(more))
    }

    @Test fun historicalImagesAndRetiredIdentitiesAreClassifiedButNotDeleted() {
        val historical = syncBytesHash(byteArrayOf(1, 2, 3))
        val current = syncBytesHash(byteArrayOf(4, 5, 6))
        val field = fixture.fields.last().copy(type = "IMAGES")
        val snap = fixture.copy(fields = listOf(fixture.fields.first(), field), values = listOf(fixture.values.first(),
            fixture.values.last().copy(textValue = "$historical,$current")))
        val first = SyncCommit.create(scope, emptyList(), shared(snap, syncCollection(500, 2)))
        val second = edit(first, shared(snap.copy(values = listOf(snap.values.first(), snap.values.last().copy(textValue = current)))))
        val n = next(second)
        val archive = roundTrip(SyncEpochChain.verify(scope, listOf(first, second), listOf(step(second, listOf(n)))))
        assertEquals(setOf(historical, current), archive.requiredImageHashes)
        assertEquals(setOf(current), archive.currentImageHashes)
        assertEquals(setOf(historical), archive.historicalOnlyImageHashes)
        assertEquals(syncEntityKeys(shared(syncCollection(500, 2))), archive.retiredIdentities)
    }

    @Test fun dirtyOrUnmaterializedOrUncoveredHistoryCannotBeArchived() {
        val a = edit(root, shared(fixture.rename("One")))
        val b = edit(root, shared(fixture.rename("Two")))
        rejected { SyncRetirementArchive.prepare(target, initial(listOf(root, a, b))) }
        val independent = edit(root, shared(fixture.text(fixture.fields.last().id, "Note")))
        val merged = initial(listOf(root, a, independent))
        assertNull(merged.readyHead())
        rejected { SyncRetirementArchive.prepare(target, merged) }
        val n = next(root)
        val partial = SyncEpochChain.verify(scope, listOf(root, a), listOf(step(root, listOf(n))))
        rejected { SyncRetirementArchive.prepare(target, partial) }
        val ready = roundTrip(initial())
        rejected { ready.requireExact(target, initial(listOf(root, a))) }
    }

    @Test fun damagedBytesAndWrongTargetAreRejectedEvenWithRecomputedHash() {
        val packet = roundTrip(initial()); val bytes = packet.encode()
        for (bad in listOf(target.copy(accountId = "other"), target.copy(namespace = "release"), target.copy(scope = SyncScope(scope.profileId, syncId(8)))))
            rejected { SyncRetirementArchive.verify(bytes, bad, packet.id) }
        val corrupt = bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        rejected { SyncRetirementArchive.verify(corrupt, target, packet.id) }
        rejected { SyncRetirementArchive.verify(corrupt, target, syncBytesHash(corrupt)) }
        for (bad in listOf(bytes.copyOf(bytes.size - 1), bytes + byteArrayOf(0), bytes.copyOf().apply { this[7] = 2 },
            bytes.copyOf().apply { this[72] = if (this[72] == '0'.code.toByte()) '1'.code.toByte() else '0'.code.toByte() },
            bytes.copyOf().apply { ByteBuffer.wrap(this).putInt(136, Int.MAX_VALUE) })) {
            rejected { SyncRetirementArchive.verify(bad, target, syncBytesHash(bad)) }
        }
        val decoded = SyncRetirementArchive.verify(bytes, target, packet.id)
        bytes.fill(0)
        assertEquals(packet.id, syncBytesHash(decoded.encode()))
    }

    @Test fun malformedCommitLengthAndOmittedCommitAreRejectedBeforeAllocation() {
        val a = edit(root, shared(fixture.rename("A")))
        val bytes = SyncRetirementArchive.prepare(target, initial(listOf(root, a))).encode()
        val offset = 140 + ByteBuffer.wrap(bytes).getInt(136)
        val badCount = bytes.copyOf().apply { ByteBuffer.wrap(this).putInt(offset, 1) }
        val badLength = bytes.copyOf().apply { ByteBuffer.wrap(this).putInt(offset + 4 + 64, Int.MAX_VALUE) }
        for (bad in listOf(badCount, badLength)) rejected { SyncRetirementArchive.verify(bad, target, syncBytesHash(bad)) }
        // Both actual wire records are unchanged, but their order is not.
        val start = offset + 4
        val endFirst = start + 68 + ByteBuffer.wrap(bytes).getInt(start + 64)
        val swapped = bytes.copyOfRange(0, start) + bytes.copyOfRange(endFirst, bytes.size) + bytes.copyOfRange(start, endFirst)
        rejected { SyncRetirementArchive.verify(swapped, target, syncBytesHash(swapped)) }
    }

    @Test fun generatedLinearAndCheckpointHistoriesReconstructExactRecords() {
        val random = Random(10730)
        repeat(50) { sample ->
            var parent = root
            var history = listOf(root)
            var chain = initial()
            repeat(random.nextInt(1, 5)) { epoch ->
                repeat(random.nextInt(1, 6)) { revision ->
                    parent = edit(parent, shared(fixture.rename("Sample $sample $epoch $revision ${random.nextInt(100)}")))
                    history += parent
                }
                chain = chain.withActiveHistory(history)
                if (epoch % 2 == 0) {
                    val successor = next(parent)
                    chain = chain.advance(step(parent, listOf(successor)))
                    parent = successor; history = listOf(successor)
                }
            }
            assertEquals(parent, roundTrip(chain).head)
        }
    }
}
