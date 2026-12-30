package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldValueEntity
import org.junit.Test
import kotlin.random.Random

/** Deterministic generated cases, with an independent scalar-state oracle.
 * These are not a model of Drive or the whole app. Keep the seed reproducible. */
class SyncRandomizedTest {
    private val fixture = syncCollection()
    private val card = fixture.cards.single()
    private val anchor = fixture.fields.first()
    private val slots = List(4) { i -> fixture.fields.last().copy(id = syncId(200L + i),
        name = "Notes $i", nameKey = "notes $i", position = i + 1) }
    private val template = fixture.copy(fields = listOf(anchor) + slots,
        values = fixture.values.filter { it.fieldId == anchor.id })
    private fun snapshot(values: List<String?>): CollectionSnapshot = template.copy(values = template.values +
        slots.zip(values).mapNotNull { (field, text) -> text?.let {
            FieldValueEntity(card.id, field.id, card.collectionId, textValue = it)
        } })
    private fun content(values: List<String?>) = shared(snapshot(values))
    private fun values(content: SyncContent): List<String?> {
        val stored = content.collections.single().values.associateBy { it.fieldId }
        return slots.map { stored[it.id]?.textValue }
    }
    private val samples = listOf(null, "A", "B", "A\nB", "e\u0301", "\u00e9", "same")
    private fun randomValues(r: Random) = List(slots.size) { samples[r.nextInt(samples.size)] }
    private fun checkCase(condition: Boolean, seed: Int, index: Int, detail: String) {
        check(condition) { "seed=$seed case=$index: $detail" }
    }

    @Test fun independentOfflineReplicasMatchScalarOracleIn1000GeneratedCases() {
        val seed = 14001
        val r = Random(seed)
        repeat(1000) { i ->
            val scope = SyncScope(syncId(1), syncId(10_000L + i))
            val base = randomValues(r)
            val root = SyncCommit.create(scope, emptyList(), content(base))
            val branches = List(r.nextInt(2, 6)) {
                base.map { initial -> if (r.nextInt(4) != 0) initial else samples[r.nextInt(samples.size)] }
            }
            val commits = branches.map { SyncCommit.create(scope, listOf(root.id), content(it)) }
            // Independent oracle: each slot has a set of distinct changed
            // assignments, including null as a real clear, not a missing input.
            val edits = base.indices.map { slot -> branches.map { it[slot] }.filter { it != base[slot] }.toSet() }
            val conflicting = base.indices.filter { edits[it].size > 1 }.map { slots[it].id }.toSet()
            val expected = base.indices.map { slot -> if (edits[slot].size == 1) edits[slot].single() else base[slot] }
            val history = listOf(root) + commits
            val a = SyncHistory.plan(scope, history)
            val b = SyncHistory.plan(scope, (history + history.shuffled(r)).shuffled(r), setOf(root.id))
            checkCase(a == b, seed, i, "arrival order or duplicate changed plan")
            if (conflicting.isEmpty()) {
                checkCase(a is SyncPlan.Ready, seed, i, "expected compatible edits, got $a")
                val result = (a as SyncPlan.Ready).commit
                checkCase(values(result.content) == expected, seed, i, "independent assignment lost")
                checkCase(result.content == content(expected), seed, i, "unrelated content changed")
                val replay = SyncHistory.plan(scope, (history + result).shuffled(r))
                checkCase(replay == SyncPlan.Ready(result, false), seed, i, "merge replay not idempotent")
            } else {
                checkCase(a is SyncPlan.Conflicted, seed, i, "incompatible assignment accepted")
                val conflict = a as SyncPlan.Conflicted
                checkCase(conflict.conflicts.mapNotNull { it.fieldId }.toSet() == conflicting,
                    seed, i, "incorrect conflicting slots")
                checkCase(conflict.tips.map { it.id }.toSet() == commits.map { it.id }.toSet(), seed, i, "alternative lost")
            }
        }
    }

    @Test fun causalReversionsAndIndependentLaterEditsMatchOracleIn500Cases() {
        val seed = 14002
        val r = Random(seed)
        repeat(500) { i ->
            val scope = SyncScope(syncId(1), syncId(20_000L + i))
            val base = randomValues(r)
            val indices = base.indices.shuffled(r)
            val a = indices[0]; val b = indices[1]; val c = indices[2]
            fun update(v: List<String?>, index: Int, text: String?) = v.mapIndexed { n, old -> if (n == index) text else old }
            fun different(old: String?) = samples.filter { it != old }.random(r)
            val root = SyncCommit.create(scope, emptyList(), content(base))
            val leftValues = update(base, a, different(base[a]))
            val rightValues = update(base, b, different(base[b]))
            val left = SyncCommit.create(scope, listOf(root.id), content(leftValues))
            val right = SyncCommit.create(scope, listOf(root.id), content(rightValues))
            val first = SyncHistory.plan(scope, listOf(root, left, right)) as SyncPlan.Ready
            val joined = update(leftValues, b, rightValues[b])
            checkCase(first.commit.content == content(joined), seed, i, "initial merge incorrect")
            val reverted = SyncCommit.create(scope, listOf(first.commit.id), content(update(joined, a, base[a])))
            val laterValue = different(rightValues[c])
            val offline = SyncCommit.create(scope, listOf(right.id), content(update(rightValues, c, laterValue)))
            val history = listOf(root, left, right, first.commit, reverted, offline)
            val result = SyncHistory.plan(scope, (history + listOf(left, offline)).shuffled(r))
            checkCase(result is SyncPlan.Ready, seed, i, "reversion plus independent edit blocked: $result")
            val merged = (result as SyncPlan.Ready).commit
            val expected = update(update(joined, a, base[a]), c, laterValue)
            checkCase(merged.content == content(expected), seed, i, "earlier value resurrected or later edit lost")
            checkCase(SyncHistory.plan(scope, (history + merged).shuffled(r)) == SyncPlan.Ready(merged, false),
                seed, i, "replay changed merged result")
        }
    }

    @Test fun repeatedOfflineRecoveryMatchesIndependentAssignmentsIn500Cases() {
        val seed = 14003
        val r = Random(seed)
        repeat(500) { i ->
            val scope = SyncScope(syncId(1), syncId(30_000L + i))
            val base = randomValues(r)
            val order = base.indices.shuffled(r)
            val a = order[0]; val b = order[1]; val c = order[2]
            fun update(v: List<String?>, index: Int, text: String?) = v.mapIndexed { n, old -> if (n == index) text else old }
            fun different(old: String?) = samples.filter { it != old }.random(r)
            val root = SyncCommit.create(scope, emptyList(), content(base))
            val link = SyncEpochLink.from(root)
            val nextRoot = SyncCommit.create(link.successor, emptyList(), root.content)
            val oldValues = update(base, a, different(base[a]))
            val onlineValues = update(base, b, different(base[b]))
            val old = SyncCommit.create(scope, listOf(root.id), content(oldValues))
            val online = SyncCommit.create(link.successor, listOf(nextRoot.id), content(onlineValues))
            fun ledger(before: List<SyncCommit>, after: List<SyncCommit>, proofs: List<SyncRecoveryProof>) =
                (SyncRecoveryLedger.verify(SyncEpochTransition.verify(link, before.shuffled(r), after.shuffled(r)),
                    proofs.shuffled(r)) as SyncRecoveryStatus.Complete).ledger
            val first = ledger(listOf(root, old), listOf(nextRoot, online), emptyList()).prepare() as SyncRecoveryPreparation.Candidate
            val joined = update(oldValues, b, onlineValues[b])
            checkCase(first.commit.content == content(joined), seed, i, "first recovery lost assignment")
            val reverted = SyncCommit.create(link.successor, listOf(first.commit.id), content(update(joined, a, base[a])))
            val newValue = different(oldValues[c])
            val later = SyncCommit.create(scope, listOf(old.id), content(update(oldValues, c, newValue)))
            val before = listOf(root, old, later)
            val after = listOf(nextRoot, online, first.commit, reverted)
            val second = ledger(before, after, listOf(first.proof)).prepare() as SyncRecoveryPreparation.Candidate
            val expected = update(update(joined, a, base[a]), c, newValue)
            checkCase(second.commit.content == content(expected), seed, i, "recovered previous assignment twice")
            val final = ledger(before, after + second.commit, listOf(first.proof, second.proof, first.proof))
            checkCase(final.uncoveredOldIds.isEmpty() && final.prepare() == SyncRecoveryPreparation.NothingToRecover,
                seed, i, "duplicate proof or history not covered")
            checkCase(runCatching { ledger(before, after + second.commit, listOf(first.proof)) }.isFailure,
                seed, i, "missing latest proof accepted")
        }
    }
}
