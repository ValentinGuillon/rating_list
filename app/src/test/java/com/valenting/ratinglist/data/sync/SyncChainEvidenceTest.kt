package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncChainEvidenceTest {
    private val source = SyncScope(syncId(1), syncId(2))
    private val fixture = syncCollection()
    private val root = SyncCommit.create(source, emptyList(), shared(fixture))
    private fun edit(c: SyncCommit, name: String) = SyncCommit.create(c.scope, listOf(c.id), shared(fixture.rename(name)))
    private fun chain(vararg commits: SyncCommit) = SyncEpochChain.verify(source, listOf(root) + commits)
    private fun rejected(block: () -> Any?) = assertTrue(runCatching(block).isFailure)

    @Test fun canonicalIndexRoundTripsAndReplaysCompleteHistory() {
        val changed = edit(root, "Later")
        val full = chain(changed)
        val manifest = SyncChainManifest.from(full)
        val restored = SyncChainManifest.decode(manifest.encode())
        assertEquals(manifest, restored)
        assertEquals(listOf("RLS-CHAIN-1", source.profileId, source.epochId, listOf(root.id, changed.id).sorted().joinToString(",")).joinToString("\n"), manifest.encode())
        assertEquals(changed, restored.replay(full.activeHistory.reversed()).readyHead())
        assertEquals(full.activeHistory, restored.replay(full.activeHistory).activeHistory)
    }

    @Test fun observedHistoryMustExtendEveryKnownCommit() {
        val old = chain()
        val changed = edit(root, "Later")
        val newer = chain(changed)
        SyncChainManifest.from(newer).requireExtends(SyncChainManifest.from(old))
        rejected { SyncChainManifest.from(old).requireExtends(SyncChainManifest.from(newer)) }
        rejected { SyncChainManifest.from(chain(edit(root, "Different"))).requireExtends(SyncChainManifest.from(newer)) }
        rejected { old.withActiveHistory(listOf(changed)) }
    }

    @Test fun activeLocalEditsCanExtendButCannotReplaceKnownHistory() {
        val full = chain(edit(root, "Remote")); val m = SyncChainManifest.from(full)
        val extra = edit(requireNotNull(full.readyHead()), "Local")
        assertEquals(extra, m.replay(full.activeHistory + extra).readyHead())
        rejected { m.replay(listOf(root, extra)) }
        val successor = SyncCommit.create(SyncEpochLink.from(extra).successor, emptyList(), extra.content)
        rejected { m.replay(full.activeHistory + successor) }
        rejected { SyncChainManifest.from(SyncEpochChain.verify(successor.scope, listOf(successor))).requireExtends(m) }
    }

    @Test fun compactHandoffLinkRetainsCanonicalEncodingAndExactPredecessor() {
        val changed = edit(root, "Later")
        val link = SyncEpochLink.from(changed)
        assertEquals(link, SyncEpochLink.decode(link.encode()))
        assertEquals(link, SyncEpochLink.from(changed))
        assertNotEquals(link.successor, SyncEpochLink.from(root).successor)
        assertEquals(changed.id, link.predecessorId)
        assertEquals(SyncCommit.create(link.successor, emptyList(), changed.content).id, link.successorRootId)
        rejected { SyncEpochLink.decode(link.encode() + 0.toByte()) }
    }

    @Test fun malformedOrObsoleteManifestIsRejected() {
        val raw = SyncChainManifest.from(chain()).encode()
        for (invalid in listOf("", raw+"\n", raw+"\nold-link", raw.replaceFirst("\n", "\r\n"),
            raw.replaceFirst(root.id, root.id.uppercase()), raw.replaceFirst(root.id, root.id+","+root.id), "x".repeat(SyncChainManifest.MAX_CHARS+1)) +
            (2..4).map { raw.replace("RLS-CHAIN-1", "RLS-CHAIN-$it") }) {
            rejected { SyncChainManifest.decode(invalid) }
        }
    }
}
