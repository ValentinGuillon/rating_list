package com.valenting.ratinglist.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupCodec
import com.valenting.ratinglist.data.backup.ProfileContent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.ZipInputStream

internal fun readSyncFixture(name: String): ProfileBackup = InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
    if (!name.endsWith(".zip")) ProfileBackupCodec.read(input) else ZipInputStream(input).use { zip ->
        var entry = zip.nextEntry
        while (entry != null && entry.name != "profile.json") {
            zip.closeEntry()
            entry = zip.nextEntry
        }
        requireNotNull(entry) { "Missing fixture profile.json" }
        ProfileBackupCodec.read(zip)
    }
}

@RunWith(AndroidJUnit4::class)
class SyncFixtureTest {
    @Test fun everyCommittedPortableFixtureProjectsWithoutLosingSharedContent() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            val profile = readSyncFixture(name)
            val shared = SyncContent.capture(profile.collections)
            assertFalse(profile.hasEditedContent)
            assertEquals(requireNotNull(profile.metadata).contentHash, shared.fingerprint)
            assertEquals(ProfileContent.fingerprint(profile.collections), shared.fingerprint)
            assertEquals(profile.imageHashes, shared.imageHashes)
            assertEquals(profile.cardCount, shared.collections.sumOf { it.cards.size })
            assertEquals(profile.collections.sumOf { it.values.size }, shared.collections.sumOf { it.values.size })
            assertEquals(shared, SyncContent.capture(profile.collections.reversed().map {
                it.copy(fields = it.fields.reversed(), cards = it.cards.reversed(), values = it.values.reversed(),
                    choiceOptions = it.choiceOptions.reversed())
            }))
        }
    }

    @Test fun granularMergePreservesAllOriginalDataInEveryCommittedFixture() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyGranularFixture(readSyncFixture(name).collections)
        }
    }

    @Test fun overlappingHistoryPreservesCompleteFixtureAndRejectsForgedMerge() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyCausalFixture(readSyncFixture(name).collections)
        }
    }

    @Test fun allFixturesRoundTripThroughTheSeparateJournalCodec() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            val profile = readSyncFixture(name)
            val content = SyncContent.capture(profile.collections)
            val encoded = SyncContentCodec.encode(content)
            val restored = SyncContentCodec.decode(encoded)
            assertEquals(content, restored)
            assertEquals(requireNotNull(profile.metadata).contentHash, restored.fingerprint)
            assertEquals(profile.imageHashes, restored.imageHashes)
            assertTrue(encoded.contentEquals(SyncContentCodec.encode(restored)))
        }
    }

    @Test fun allFixturesRetainExactContentThroughRowDeltas() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyDeltaFixture(readSyncFixture(name).collections)
        }
    }

    @Test fun allFixturesRoundTripThroughCanonicalRemoteCommitEncoding() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyWireFixture(readSyncFixture(name).collections)
        }
    }

    @Test fun allFixturesRetainCompleteContentDuringInitialEpochRecovery() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyEpochFixture(readSyncFixture(name).collections)
        }
    }

    @Test fun allFixturesRetainExactContentThroughRepeatedVerifiedRecovery() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyRepeatedRecoveryFixture(readSyncFixture(name).collections)
        }
    }

    @Test fun allFixturesRetainExactContentAcrossMultipleEpochs() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyChainedRecoveryFixture(readSyncFixture(name).collections)
        }
    }

}

internal fun verifyRepeatedRecoveryFixture(rows: List<com.valenting.ratinglist.data.local.CollectionSnapshot>) {
    val base = SyncContent.capture(rows)
    val selected = base.collections.take(3).map { it.collection }
    require(selected.size == 3)
    fun rename(content: SyncContent, index: Int, name: String) = SyncContent.capture(content.collections.map { row ->
        if (row.collection.id != selected[index].id) row else row.copy(collection = row.collection.copy(name = name,
            nameKey = com.valenting.ratinglist.domain.CollectionRules.nameKey(name)))
    })
    val scope = SyncScope(java.util.UUID(0, 1).toString(), java.util.UUID(0, 2).toString())
    val oldRoot = SyncCommit.create(scope, emptyList(), base)
    val link = SyncEpochLink.from(oldRoot)
    val nextRoot = SyncCommit.create(link.successor, emptyList(), base)
    val late = SyncCommit.create(scope, listOf(oldRoot.id), rename(base, 0, selected[0].name + " offline"))
    val online = SyncCommit.create(link.successor, listOf(nextRoot.id), rename(base, 1, selected[1].name + " online"))
    fun ledger(old: List<SyncCommit>, next: List<SyncCommit>, proofs: List<SyncRecoveryProof>) =
        (SyncRecoveryLedger.verify(SyncEpochTransition.verify(link, old, next), proofs) as SyncRecoveryStatus.Complete).ledger
    val first = ledger(listOf(oldRoot, late), listOf(nextRoot, online), emptyList()).prepare() as SyncRecoveryPreparation.Candidate
    assertEquals(rename(online.content, 0, selected[0].name + " offline"), first.commit.content)
    val revert = SyncCommit.create(link.successor, listOf(first.commit.id), online.content)
    val later = SyncCommit.create(scope, listOf(late.id), rename(late.content, 2, selected[2].name + " later"))
    val before = listOf(oldRoot, late, later)
    val after = listOf(nextRoot, online, first.commit, revert)
    val second = ledger(before, after, listOf(SyncRecoveryProof.decode(first.proof.encode()))).prepare() as SyncRecoveryPreparation.Candidate
    val expected = rename(online.content, 2, selected[2].name + " later")
    assertEquals(expected, second.commit.content)
    assertEquals(base.imageHashes, second.commit.content.imageHashes)
    assertEquals(base.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) },
        second.commit.content.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) })
    val verified = ledger(before.reversed(), after + second.commit, listOf(second.proof, first.proof))
    assertEquals(before.map { it.id }.toSet(), verified.coveredOldIds)
    assertEquals(SyncRecoveryPreparation.NothingToRecover, verified.prepare())
}

internal fun verifyEpochFixture(rows: List<com.valenting.ratinglist.data.local.CollectionSnapshot>) {
    val base = SyncContent.capture(rows)
    val ids = base.collections.take(3).map { it.collection.id }
    require(ids.size == 3)
    fun rename(content: SyncContent, id: String, suffix: String) = SyncContent.capture(content.collections.map { row ->
        if (row.collection.id != id) row else {
            val name = row.collection.name + suffix
            row.copy(collection = row.collection.copy(name = name,
                nameKey = com.valenting.ratinglist.domain.CollectionRules.nameKey(name)))
        }
    })
    val scope = SyncScope(java.util.UUID(0, 1).toString(), java.util.UUID(0, 2).toString())
    val root = SyncCommit.create(scope, emptyList(), base)
    val head = SyncCommit.create(scope, listOf(root.id), rename(base, ids[0], " checkpoint"))
    val offline = SyncCommit.create(scope, listOf(root.id), rename(base, ids[1], " offline"))
    val link = SyncEpochLink.from(head)
    val successorRoot = SyncCommit.create(link.successor, emptyList(), head.content)
    val successorEdit = SyncCommit.create(link.successor, listOf(successorRoot.id),
        rename(head.content, ids[2], " successor"))
    val transition = SyncEpochTransition.verify(SyncEpochLink.decode(link.encode()), listOf(head, root),
        listOf(successorEdit, successorRoot))
    val covered = transition.preview(listOf(root), root.id) as SyncEpochRecovery.Candidate
    assertTrue(covered.replicaWasCovered)
    assertEquals(successorEdit.content, covered.content)
    // Bind the durable handoff proof to the actual fixture content and
    // exact predecessor graph; do not treat a content hash as coverage.
    val stateId = java.util.UUID(0, 3).toString()
    val nextStateId = java.util.UUID(0, 4).toString()
    val enrollment = SyncEnrollmentRow(accountId = "fixture-account", namespace = "debug", profileId = scope.profileId,
        epochId = scope.epochId, replicaId = java.util.UUID(0, 5).toString(), appliedCommitId = root.id,
        appliedStateId = stateId, journalRevision = 0, protocolVersion = SyncCommit.VERSION)
    val local = SyncJournalSnapshot(enrollment, listOf(root), setOf(root.id), SyncPlan.Ready(root, false))
    val target = SyncRemoteTarget(enrollment.accountId, enrollment.namespace, scope)
    val handoff = SyncCoveredHandoff.prepare(local, SyncEpochObservation.Linked(target, transition))
    assertEquals(successorEdit, handoff.applied)
    assertEquals(base.imageHashes, handoff.imageHashes)
    val receiptRow = SyncEpochReceiptRow(accountId = enrollment.accountId, namespace = enrollment.namespace,
        replicaId = enrollment.replicaId, link = link.encode().toString(Charsets.US_ASCII),
        coveredIds = listOf(root.id, head.id).sorted().joinToString(","), sourceAppliedId = root.id,
        sourceStateId = stateId, successorAppliedId = successorEdit.id, successorStateId = nextStateId, handoffRevision = 1)
    val updated = enrollment.copy(epochId = link.successor.epochId, appliedCommitId = successorEdit.id,
        appliedStateId = nextStateId, journalRevision = 1)
    val receipt = SyncEpochReceipt.verify(receiptRow, updated, handoff.oldHistory, handoff.successorHistory)
    assertEquals(setOf(root, head), receipt.oldHistory.toSet())
    val joined = SyncJournalSnapshot(updated, handoff.successorHistory, emptySet(), SyncPlan.Ready(successorEdit, false), epochReceipt = receipt)
    joined.requireCoveredObservation(SyncEpochObservation.Linked(target, transition))
    val lateProof = SyncEpochObservation.Linked(target, SyncEpochTransition.verify(link, listOf(root, head, offline), handoff.successorHistory))
    assertTrue(runCatching { joined.requireCoveredObservation(lateProof) }.exceptionOrNull() is SyncEpochRecoveryRequired)
    assertTrue(runCatching { SyncCoveredHandoff.prepare(local.copy(commits = listOf(root, offline)), SyncEpochObservation.Linked(target, transition)) }.isFailure)
    val recovered = transition.preview(listOf(offline, root), offline.id) as SyncEpochRecovery.Candidate
    assertFalse(recovered.replicaWasCovered)
    assertEquals(setOf(offline.id), recovered.evidence.lateOldIds)
    assertEquals(rename(successorEdit.content, ids[1], " offline"), recovered.content)
    assertEquals(base.imageHashes, recovered.evidence.requiredImageHashes)
    assertEquals(base.imageHashes, recovered.content.imageHashes)
    assertEquals(base.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) },
        recovered.content.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) })
}

internal fun verifyDeltaFixture(rows: List<com.valenting.ratinglist.data.local.CollectionSnapshot>) {
    val base = SyncContent.capture(rows)
    val first = base.collections.first()
    val changed = first.collection.name + " edited"
    val target = SyncContent.capture(base.collections.map { s ->
        if (s.collection.id == first.collection.id) s.copy(collection = s.collection.copy(name = changed,
            nameKey = com.valenting.ratinglist.domain.CollectionRules.nameKey(changed))) else s
    })
    val full = SyncContentCodec.encode(target)
    val delta = SyncContentCodec.encodeDelta(base, target)
    val decoded = SyncContentCodec.decodeDelta(delta, base)
    assertTrue(delta.size < full.size / 10)
    assertEquals(target, decoded)
    assertEquals(target.fingerprint, decoded.fingerprint)
    assertEquals(base.imageHashes, decoded.imageHashes)
    assertTrue(full.contentEquals(SyncContentCodec.encode(decoded)))
    assertEquals(base, SyncContentCodec.decodeDelta(SyncContentCodec.encodeDelta(decoded, base), decoded))
}

internal fun verifyWireFixture(rows: List<com.valenting.ratinglist.data.local.CollectionSnapshot>) {
    val base = SyncContent.capture(rows)
    val scope = SyncScope(java.util.UUID(0, 1).toString(), java.util.UUID(0, 2).toString())
    val root = SyncCommit.create(scope, emptyList(), base)
    val rootBytes = SyncWireCommit.encode(root, emptyMap())
    val decodedRoot = SyncWireCommit.parse(rootBytes).materialize(root.id, emptyMap())
    assertEquals(root, decodedRoot)
    val target = SyncContent.capture(base.collections.map { row ->
        val name = row.collection.name + " edited"
        row.copy(collection = row.collection.copy(name = name, nameKey = com.valenting.ratinglist.domain.CollectionRules.nameKey(name)))
    })
    val edit = SyncCommit.create(scope, listOf(root.id), target)
    val history = mapOf(root.id to decodedRoot)
    val wire = SyncWireCommit.encode(edit, history)
    val decoded = SyncWireCommit.parse(wire).materialize(edit.id, history)
    assertEquals(edit, decoded)
    assertEquals(base.imageHashes, decoded.content.imageHashes)
    assertTrue(wire.size < rootBytes.size / 10)
    assertEquals(edit, (SyncHistory.plan(scope, listOf(decoded, decodedRoot)) as SyncPlan.Ready).commit)
}

internal fun verifyChainedRecoveryFixture(rows: List<com.valenting.ratinglist.data.local.CollectionSnapshot>) {
    val base = SyncContent.capture(rows)
    val selected = base.collections.take(3).map { it.collection }
    require(selected.size == 3)
    fun rename(content: SyncContent, index: Int, suffix: String): SyncContent = SyncContent.capture(content.collections.map { row ->
        if (row.collection.id != selected[index].id) row else {
            val name = selected[index].name + suffix
            row.copy(collection = row.collection.copy(name = name,
                nameKey = com.valenting.ratinglist.domain.CollectionRules.nameKey(name)))
        }
    })
    val scope = SyncScope(java.util.UUID(0, 1).toString(), java.util.UUID(0, 2).toString())
    val oldRoot = SyncCommit.create(scope, emptyList(), base)
    val offline = SyncCommit.create(scope, listOf(oldRoot.id), rename(base, 0, " offline"))
    val firstLink = SyncEpochLink.from(oldRoot)
    val middleRoot = SyncCommit.create(firstLink.successor, emptyList(), base)
    val old = listOf(oldRoot, offline)
    val firstStep = SyncEpochChainStep(listOf(firstLink), listOf(middleRoot))
    val initial = SyncEpochChain.verify(scope, old, listOf(firstStep))
    val first = initial.ledgers.last().prepare() as SyncRecoveryPreparation.Candidate
    val reverted = SyncCommit.create(firstLink.successor, listOf(first.commit.id), base)
    val late = SyncCommit.create(firstLink.successor, listOf(reverted.id), rename(base, 1, " later offline"))
    val middle = firstStep.copy(successorHistory = listOf(middleRoot, first.commit, reverted, late), proofs = listOf(first.proof))
    val secondLink = SyncEpochLink.from(reverted)
    val latestRoot = SyncCommit.create(secondLink.successor, emptyList(), base)
    val online = SyncCommit.create(secondLink.successor, listOf(latestRoot.id), rename(base, 2, " latest"))
    val secondStep = SyncEpochChainStep(listOf(secondLink), listOf(latestRoot, online))
    val before = SyncEpochChain.verify(scope, old, listOf(middle, secondStep), known = initial)
    assertNull(before.readyHead())
    val second = before.ledgers.last().prepare() as SyncRecoveryPreparation.Candidate
    val expected = rename(online.content, 1, " later offline")
    val complete = SyncEpochChain.verify(scope, old.reversed(), listOf(middle,
        secondStep.copy(successorHistory = listOf(second.commit, online, latestRoot), proofs = listOf(second.proof))), known = before)
    assertEquals(expected, complete.readyHead()?.content)
    val manifest = SyncChainManifest.decode(SyncChainManifest.from(complete).encode())
    val replay = manifest.replay(complete.histories)
    assertEquals(complete.histories, replay.histories)
    assertEquals(expected, replay.readyHead()?.content)
    assertEquals(base.imageHashes, replay.requiredImageHashes)
    assertEquals(base.imageHashes, complete.requiredImageHashes)
    assertEquals(base.imageHashes, expected.imageHashes)
    assertEquals(base.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) },
        expected.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) })
    assertTrue(complete.ledgers.all { it.uncoveredOldIds.isEmpty() })
    assertNotNull(complete.checkpoint(second.commit.id, complete.activeHistory.map { it.id }.toSet(), false))
    assertTrue(runCatching { SyncEpochChain.verify(scope, old, listOf(middle.copy(proofs = emptyList()),
        secondStep.copy(successorHistory = listOf(latestRoot, online, second.commit), proofs = listOf(second.proof)))) }.isFailure)
}
