package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncChainEvidenceTest {
    private val source = SyncScope(syncId(1), syncId(2))
    private val fixture = syncCollection()
    private val root = SyncCommit.create(source, emptyList(), shared(fixture))
    private fun next(c: SyncCommit) = SyncCommit.create(SyncEpochLink.from(c).successor, emptyList(), c.content)
    private fun edit(c: SyncCommit, name: String) = SyncCommit.create(c.scope, listOf(c.id), shared(fixture.rename(name)))
    private fun chain(old: List<SyncCommit> = listOf(root), middle: List<SyncCommit> = listOf(next(root)),
        last: List<SyncCommit>? = listOf(next(middle.last())), proofs: List<SyncRecoveryProof> = emptyList()): SyncEpochChain {
        val first = SyncEpochChainStep(listOf(SyncEpochLink.from(root)), middle, proofs)
        return SyncEpochChain.verify(source, old, listOf(first) + (last?.let { listOf(SyncEpochChainStep(listOf(SyncEpochLink.from(middle.last())), it)) }.orEmpty()))
    }
    private fun rejected(block: () -> Any?) = assertTrue(runCatching(block).isFailure)

    @Test fun canonicalIndexRoundTripsAndReplaysCompleteHistories() {
        val full = chain()
        val manifest = SyncChainManifest.from(full)
        val restored = SyncChainManifest.decode(manifest.encode())
        assertEquals(manifest, restored)
        assertEquals(full.readyHead(), restored.replay(full.histories).readyHead())
        assertEquals(full.histories, restored.replay(full.histories).histories)
    }

    @Test fun observedHistoryMustExtendEveryKnownCommitAndLink() {
        val middle = next(root)
        val old = chain(middle = listOf(middle), last = null)
        val edit = edit(middle, "Later")
        val newer = chain(middle = listOf(middle, edit))
        SyncChainManifest.from(newer).requireExtends(SyncChainManifest.from(old))
        rejected { SyncChainManifest.from(old).requireExtends(SyncChainManifest.from(newer)) }
        val competing = chain(middle = listOf(middle, edit(middle, "Different")))
        rejected { SyncChainManifest.from(competing).requireExtends(SyncChainManifest.from(newer)) }
    }

    @Test fun archivedPartitionIsExactButActiveLocalEditsCanExtendIt() {
        val full = chain(); val m = SyncChainManifest.from(full)
        val extra = edit(full.activeHistory.single(), "Local")
        val active = full.activeHistory + extra
        assertEquals(extra, m.replay(full.histories.dropLast(1) + listOf(active)).readyHead())
        rejected { m.replay(full.histories.dropLast(1) + listOf(listOf(extra))) }
        rejected { m.replay(listOf(full.histories.first() + edit(root, "Late")) + full.histories.drop(1)) }
    }

    @Test fun recoveryProofBytesAreReplayedAndCannotDisappear() {
        val old = listOf(root, edit(root, "Recovered")); val middle = next(root)
        val partial = chain(old, listOf(middle), null)
        val candidate = partial.ledgers.last().prepare() as SyncRecoveryPreparation.Candidate
        val full = chain(old, listOf(middle, candidate.commit), proofs = listOf(candidate.proof))
        val m = SyncChainManifest.decode(SyncChainManifest.from(full).encode())
        assertEquals(full.readyHead(), m.replay(full.histories).readyHead())
        assertEquals(listOf(candidate.proof), m.proofs.first())
        val lines = m.encode().split('\n').toMutableList(); lines[5] = ""
        val missing = SyncChainManifest.decode(lines.joinToString("\n"))
        rejected { missing.replay(full.histories) }
        rejected { missing.requireExtends(m) }
    }

    @Test fun malformedOrNoncanonicalManifestIsRejected() {
        val raw = SyncChainManifest.from(chain()).encode()
        for (invalid in listOf("", raw+"\n", raw.replace("RLS-CHAIN-1", "RLS-CHAIN-2"), raw.replaceFirst("\n", "\r\n"),
            raw.replaceFirst(root.id, root.id.uppercase()), raw.replaceFirst(root.id, root.id+","+root.id), "x".repeat(SyncChainManifest.MAX_CHARS+1))) {
            rejected { SyncChainManifest.decode(invalid) }
        }
        val lines = raw.split('\n').toMutableList(); lines[4] += "="
        rejected { SyncChainManifest.decode(lines.joinToString("\n")) }
    }
}
