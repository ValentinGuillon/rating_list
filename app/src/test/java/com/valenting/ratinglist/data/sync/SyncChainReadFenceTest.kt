package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncChainReadFenceTest {
    private val source = SyncScope(syncId(1), syncId(2))
    private val target = SyncRemoteTarget("account", "debug", source)
    private val fixture = syncCollection()
    private val root = SyncCommit.create(source, emptyList(), shared(fixture))
    private val ticket = syncId(3)
    private val fresh = SyncChainReadFence.begin(source, ticket)
    private val later = SyncCommit.create(source, listOf(root.id), shared(fixture.rename("Later")))
    private fun chain(vararg commits: SyncCommit) = SyncEpochChain.verify(source, listOf(root) + commits)
    private fun commitName(c: SyncCommit) = target.copy(scope = c.scope).commitName(c.id)
    private fun marker(id: String, kind: String) = "${target.prefix}${source.profileId}-${source.epochId}-$kind-$id.bin"
    private fun rejected(block: () -> Any?) = assertTrue(runCatching(block).isFailure)

    @Test fun missingCommitRemainsRequiredAcrossRestarts() {
        val before = fresh.remember(target, listOf(commitName(root), commitName(later)))
        val reopened = SyncChainReadFence.decode(before.encode()).restart(syncId(4)).remember(target, listOf(commitName(root)))
        assertEquals(before.required, reopened.required)
        rejected { reopened.requireCovered(target, chain(), syncId(4)) }
        reopened.requireCovered(target, chain(later), syncId(4))
        rejected { reopened.requireCovered(target, chain(later), ticket) }
    }

    @Test fun unsupportedRecoveryNameCannotDisappearFromDurableEvidence() {
        val seen = fresh.remember(target, listOf(commitName(root), marker(root.id, "recovery")))
        val reopened = SyncChainReadFence.decode(seen.encode()).restart(syncId(4)).remember(target, listOf(commitName(root)))
        assertEquals(seen.required, reopened.required)
        rejected { reopened.requireCovered(target, chain(later), syncId(4)) }
    }

    @Test fun competingAndOrphanRecordsCannotBeHiddenBehindAValidPrefix() {
        val other = SyncCommit.create(source, listOf(root.id), shared(fixture.rename("Other")))
        val competing = SyncEpochLink.from(other)
        val initial = fresh.remember(target, listOf(marker(root.id, "checkpoint"), marker(competing.id, "checkpoint")))
        rejected { initial.requireCovered(target, chain(), ticket) }
        val unknown = fresh.remember(target, listOf("${target.prefix}${source.profileId}-unknown"))
        rejected { unknown.requireCovered(target, chain(), ticket) }
    }

    @Test fun duplicateNamesAndUnrelatedProfilesDoNotInventAdditionalEvidence() {
        val same = commitName(root)
        val foreign = target.copy(scope = SyncScope(syncId(8), syncId(9))).commitName(root.id)
        val seen = fresh.remember(target, listOf(same, same, foreign, target.imageName(root.id), "rating-list-v1-debug-backup"))
        assertEquals(1, seen.required.size)
        assertEquals(seen, SyncChainReadFence.decode(seen.encode()))
        seen.requireCovered(target, chain(), ticket)
        rejected { seen.requireCovered(target.copy(scope = SyncEpochLink.from(root).successor), chain(), ticket) }
        rejected { seen.requireCovered(target, chain(), null) }
    }

    @Test fun evidenceOverflowIsStickyAndCanonicalDecoderRejectsDamage() {
        val names = (0..SyncChainReadFence.MAX_RECORDS).asSequence().map { "${target.prefix}${source.profileId}-unknown-$it" }.asIterable()
        val full = fresh.remember(target, names)
        assertEquals(SyncChainReadFence.MAX_RECORDS, full.required.size)
        assertTrue(full.overflow)
        assertTrue(full.encode().length < SyncChainManifest.MAX_CHARS)
        val reopened = SyncChainReadFence.decode(full.encode()).restart(syncId(4)).remember(target, emptyList())
        assertTrue(reopened.overflow)
        rejected { reopened.requireCovered(target, chain(), syncId(4)) }
        val raw = fresh.remember(target, listOf(commitName(root), commitName(later))).encode()
        for (invalid in listOf(raw + "\n", raw.replace("RLS-READ-1", "RLS-READ-2"), raw.replace("\n0\n", "\n2\n"),
            raw.substringBeforeLast('\n') + "\n" + "x".repeat(64), raw.substringBeforeLast('\n') + "\n" + "a".repeat(64) + "," + "a".repeat(64))) {
            rejected { SyncChainReadFence.decode(invalid) }
        }
    }
}
