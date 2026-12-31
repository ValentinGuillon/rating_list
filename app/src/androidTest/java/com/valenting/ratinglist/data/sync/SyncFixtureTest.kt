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

    @Test fun allFixturesRetainExactContentThroughCurrentGenerationReplay() {
        for (name in listOf("rating-list-test-profile.json", "rating-list-test-profile-images.zip", "rating-list-test-profile-reminders.zip")) {
            verifyCurrentGenerationFixture(readSyncFixture(name).collections)
        }
    }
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

internal fun verifyCurrentGenerationFixture(rows: List<com.valenting.ratinglist.data.local.CollectionSnapshot>) {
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
    val root = SyncCommit.create(scope, emptyList(), base)
    val offline = SyncCommit.create(scope, listOf(root.id), rename(base, 0, " offline"))
    val online = SyncCommit.create(scope, listOf(root.id), rename(base, 1, " online"))
    val first = SyncHistory.plan(scope, listOf(root, offline, online)) as SyncPlan.Ready
    val latest = SyncCommit.create(scope, listOf(first.commit.id), rename(first.commit.content, 2, " latest"))
    val complete = SyncEpochChain.verify(scope, listOf(root, offline, online, first.commit, latest))
    val expected = rename(rename(online.content, 0, " offline"), 2, " latest")
    assertEquals(expected, complete.readyHead()?.content)
    val manifest = SyncChainManifest.decode(SyncChainManifest.from(complete).encode())
    val replay = manifest.replay(complete.activeHistory.reversed())
    assertEquals(complete.activeHistory, replay.activeHistory)
    assertEquals(expected, replay.readyHead()?.content)
    assertEquals(base.imageHashes, replay.requiredImageHashes)
    assertEquals(base.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) },
        expected.collections.map { it.copy(collection = it.collection.copy(name = "", nameKey = "")) })
}
